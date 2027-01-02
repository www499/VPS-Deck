package dev.vpsdeck.core

import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.*

/** One loopback origin, one immutable target, one network generation. */
class PanelBridge(
    private val gate: ProxyGate,
    private val server: Server,
    private val route: Route,
    private val onTrustIssue: (ConnectionFailure.Trust) -> Unit = {},
    private val onError: (ConnectionFailure) -> Unit = {},
) : Closeable {
    private val workers = ThreadPoolExecutor(
        12, 16, 30, TimeUnit.SECONDS, LinkedBlockingQueue(256),
        ThreadFactory { Thread(it, "panel-http").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }
    private val clients = mutableSetOf<Socket>()
    private val attempts = mutableSetOf<ProxyGate.Attempt>()
    private var listener: ServerSocket? = null
    private lateinit var generation: ProxyGate.Registration
    @Volatile private var closed = false
    private val token = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
    val port: Int get() = listener?.localPort ?: -1
    private val local get() = "http://127.0.0.1:$port"
    private val authority by lazy { server.panelAuthority() }
    private val origin by lazy { (if (server.panelHttps) "https://" else "http://") + authority }
    private val csp get() =
        "Content-Security-Policy: default-src 'none'; base-uri 'self'; form-action 'self'; " +
            "frame-ancestors 'none'; object-src 'none'; frame-src 'none'; " +
            "script-src 'self' 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' blob:; " +
            "style-src 'self' 'unsafe-inline' blob:; img-src 'self' data: blob:; " +
            "font-src 'self' data: blob:; connect-src 'self' ws://127.0.0.1:$port data: blob:; " +
            "worker-src 'self' blob:\r\n"

    @Synchronized
    fun start(): String {
        check(!closed && listener == null)
        server.validatePanel()
        require(server.routeId.isNotBlank() && server.routeId == route.id) { "尚未关联有效代理" }
        route.validate()
        generation = gate.Registration {
            // Queue the network cause before closing loopback can trigger a WebView load error.
            try {
                onError(ConnectionFailure.Network())
            } finally {
                close()
            }
        }
        try {
            val socket = ServerSocket(0, 64, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            listener = socket
            Thread({ accept(socket) }, "panel-loopback").apply { isDaemon = true }.start()
            return "$local/_deck/$token/enter"
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun accept(socket: ServerSocket) {
        try {
            while (!closed) {
                val client = socket.accept()
                synchronized(this) {
                    if (closed) client.close()
                    else {
                        clients += client
                        try {
                            workers.execute {
                                try {
                                    client.use { serve(it) }
                                } catch (_: IOException) {
                                    // The renderer may cancel a request at any time.
                                } finally {
                                    synchronized(this) { clients -= client }
                                }
                            }
                        } catch (_: RejectedExecutionException) {
                            clients -= client
                            client.close()
                        }
                    }
                }
            }
        } catch (_: IOException) {
            if (!closed) {
                close()
                onError(ConnectionFailure.Device("本机回环监听已关闭"))
            }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (::generation.isInitialized) generation.close()
        runCatching { listener?.close() }
        attempts.forEach { it.close() }
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        attempts.clear()
        workers.shutdownNow()
    }

    private fun matches(value: String) =
        MessageDigest.isEqual(token.toByteArray(), value.toByteArray())

    private fun serve(client: Socket) {
        client.soTimeout = 15000
        val input = client.getInputStream().buffered()
        val output = client.getOutputStream()
        var committed = false
        var authorized = false
        var attempt: ProxyGate.Attempt? = null
        try {
            val parts = input.line().split(' ')
            val headers = input.headers()
            val path = parts.getOrNull(1).orEmpty()
            val origins = headers.values("Origin")
            if (headers.values("Host") != listOf("127.0.0.1:$port") ||
                origins.size > 1 || origins.any { it != local && it != "null" } ||
                !path.startsWith('/') || path.startsWith("//") || '\\' in path ||
                path.any { it.code !in 33..126 } || '#' in path
            ) return output.deny()
            if (path.startsWith("/_deck/")) {
                val candidate = path.removePrefix("/_deck/").removeSuffix("/enter")
                if (parts.first() != "GET" || !path.endsWith("/enter") || !matches(candidate))
                    return output.deny()
                val location = URI(server.normalizedPanelPath()).toASCIIString()
                output.send("HTTP/1.1 302 Found\r\n" +
                    "Set-Cookie: $COOKIE=$token; Path=/; HttpOnly; SameSite=Lax\r\n" +
                    "Location: $location\r\nReferrer-Policy: no-referrer\r\n" + csp +
                    "Cache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                return
            }
            val cookies = headers.values("Cookie").flatMap { it.split(';') }.map { it.trim() }
            val (tickets, upstream) = cookies.partition {
                it.substringBefore('=').trim().equals(COOKIE, true)
            }
            if (tickets.size != 1 || !tickets.single().startsWith("$COOKIE=") ||
                !matches(tickets.single().substringAfter('='))
            ) return output.deny()
            val method = parts.first()
            if (parts.size != 3 || parts.last() != "HTTP/1.1" || method !in METHODS)
                return output.deny()
            val body = headers.framing()
            if ((body.length ?: 0) > LIMIT) return output.error("413 Content Too Large", "请求过大")
            val upgrade = method == "GET" && headers.websocket()
            if (upgrade && (body.chunked || (body.length ?: 0) != 0L)) return output.deny()
            if (headers.values("Expect").isNotEmpty()) {
                if (headers.values("Expect").singleOrNull()?.equals("100-continue", true) != true)
                    return output.deny()
                output.send("HTTP/1.1 100 Continue\r\n\r\n")
            }
            authorized = true
            val ticket = synchronized(this) {
                if (closed) return
                generation.acquire().also { attempts += it }
            }
            attempt = ticket
            val host = server.effectivePanelHost()
            val remote = if (server.panelHttps)
                ticket.tunnelTls(host, server.panelPort, route, 12000, server.panelCertPin, server.routeId)
            else ticket.tunnelEndpoint(host, server.panelPort, route, 12000, server.routeId)
            ticket.check()
            remote.soTimeout = 60000
            val sink = remote.getOutputStream().buffered()
            sink.send("$method $path HTTP/1.1\r\nHost: $authority\r\n")
            val hop = headers.hopHeaders()
            for ((key, value) in headers) {
                when (key.lowercase()) {
                    in hop, "host", "expect", "cookie", "forwarded" -> continue
                    "origin" -> sink.send("Origin: $origin\r\n")
                    "referer" -> when {
                        value == local -> sink.send("Referer: $origin/\r\n")
                        value.startsWith("$local/") && !value.startsWith("$local/_deck/") ->
                            sink.send("Referer: $origin${value.removePrefix(local)}\r\n")
                    }
                    else -> if (!key.startsWith("X-Forwarded-", true))
                        sink.send("$key: $value\r\n")
                }
            }
            if (upstream.isNotEmpty()) sink.send("Cookie: ${upstream.joinToString("; ")}\r\n")
            sink.finishHeaders(body, upgrade)
            input.transferBody(sink, body, LIMIT)
            sink.flush()

            val source = remote.getInputStream().buffered()
            var status: String
            var code: Int
            var response: Headers
            do {
                status = source.line()
                require(STATUS.matches(status))
                code = status.substring(9, 12).toInt()
                response = source.headers()
            } while (code in 100..199 && code != 101)
            val switched = code == 101
            require(!switched || (upgrade && response.websocket()))
            val framing = if (switched || code == 204) Framing() else response.framing()
            val head = responseHead(status, response, framing, switched, path)
            ticket.check()
            committed = true
            output.write(head)
            when {
                switched -> relay(client, input, output, remote, source, ticket)
                method != "HEAD" && code != 204 && code != 304 ->
                    source.transferBody(output, framing, null)
            }
        } catch (e: Exception) {
            if (closed || committed) return
            if (!authorized) return output.deny()
            if (e is TooLarge) return output.error("413 Content Too Large", "请求过大")
            val failure = e as? ConnectionFailure ?: ConnectionFailure.Proxy("面板未响应或响应无效")
            val message = if (failure is ConnectionFailure.Trust) "面板证书未通过核验"
                else failure.message.orEmpty()
            try {
                output.error("502 Bad Gateway", message)
            } finally {
                if (failure is ConnectionFailure.Trust) onTrustIssue(failure) else onError(failure)
            }
        } finally {
            attempt?.let {
                it.close()
                synchronized(this) { attempts -= it }
            }
        }
    }

    private fun responseHead(
        status: String, headers: Headers, body: Framing, switched: Boolean, path: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.send("$status\r\n")
        val hop = headers.hopHeaders()
        for ((key, value) in headers) {
            when (key.lowercase()) {
                in hop, in BLOCKED_RESPONSE_HEADERS -> continue
                "location" -> out.send("Location: ${location(value, path)}\r\n")
                "set-cookie" -> rewriteCookie(value)?.let { out.send("Set-Cookie: $it\r\n") }
                else -> out.send("$key: $value\r\n")
            }
        }
        if (!switched) {
            out.send("Cache-Control: no-store\r\nX-DNS-Prefetch-Control: off\r\n" +
                "Referrer-Policy: same-origin\r\nX-Content-Type-Options: nosniff\r\n" + csp)
        }
        out.finishHeaders(body, switched)
        return out.toByteArray()
    }

    // WebView interception only sees the first URL of a redirect chain.
    private fun location(value: String, path: String): String {
        require('\\' !in value && !value.startsWith("///"))
        val uri = URI(value)
        // URI.resolve drops the last path segment for query-only references.
        if (value.startsWith('?')) return local + path.substringBefore('?') + value
        if (value.startsWith('#') || value.isEmpty()) return local + path + value
        val resolved = URI(origin + path).resolve(uri)
        val defaultPort = if (server.panelHttps) 443 else 80
        require(resolved.scheme.equals(URI(origin).scheme, true) &&
            resolved.host.equals(URI(origin).host, true) && resolved.rawUserInfo == null &&
            (if (resolved.port < 0) defaultPort else resolved.port) == server.panelPort)
        return local + resolved.rawPath.ifEmpty { "/" } +
            (resolved.rawQuery?.let { "?$it" } ?: "") + (resolved.rawFragment?.let { "#$it" } ?: "")
    }

    private fun OutputStream.deny() = error("403 Forbidden", "")

    private fun OutputStream.error(status: String, message: String) {
        val data = message.toByteArray()
        send("HTTP/1.1 $status\r\n$LOCAL_ERROR_HEADER: 1\r\nContent-Type: text/plain; charset=utf-8\r\n" + csp +
            "Cache-Control: no-store\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n")
        write(data)
    }

    private fun relay(
        client: Socket, input: InputStream, output: OutputStream, remote: Socket,
        source: InputStream, ticket: ProxyGate.Attempt,
    ) {
        client.soTimeout = 0
        remote.soTimeout = 0
        // At most one extra pump per occupied worker. Closing either side unblocks its peer.
        Thread({
            try {
                input.copyTo(remote.getOutputStream())
            } catch (_: IOException) {
                // Closed by the other direction or network revocation.
            } finally {
                ticket.close()
            }
        }, "panel-ws").apply { isDaemon = true }.start()
        source.copyTo(output)
    }
}

// Only bridge-generated errors carry this header. A remote 502 must remain distinguishable.
const val LOCAL_ERROR_HEADER = "X-VpsDeck-Local-Error"
private const val LIMIT = 16L * 1024 * 1024
private const val COOKIE = "__vpsdeck_bridge"
private val METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
private val STATUS = Regex("HTTP/1\\.[01] [1-5][0-9]{2}( .*)?")
private val FIELD = Regex("[!#$%&'*+.^_\\x60|~0-9A-Za-z-]+")
private val HOP = setOf(
    "connection", "keep-alive", "transfer-encoding", "content-length", "upgrade",
    "trailer", "te", "proxy-authorization", "proxy-authenticate", "proxy-connection",
)
// Keep origin-wide settings, speculative requests and bridge-owned policies off loopback.
private val BLOCKED_RESPONSE_HEADERS = setOf(
    LOCAL_ERROR_HEADER.lowercase(),
    "strict-transport-security", "alt-svc", "link", "refresh", "speculation-rules",
    "content-security-policy", "content-security-policy-report-only", "report-to", "nel",
    "reporting-endpoints", "clear-site-data", "x-frame-options", "permissions-policy",
    "cache-control", "x-dns-prefetch-control", "referrer-policy", "x-content-type-options",
    "access-control-allow-origin", "access-control-allow-credentials", "service-worker-allowed",
    "cross-origin-opener-policy", "cross-origin-embedder-policy", "cross-origin-resource-policy",
)
private typealias Headers = List<Pair<String, String>>
private data class Framing(val length: Long? = null, val chunked: Boolean = false)
private class TooLarge : IOException()

private fun rewriteCookie(value: String): String? {
    val parts = value.split(';').map { it.trim() }
    val name = parts.first().substringBefore('=').trim()
    if (name.equals(COOKIE, true) || !FIELD.matches(name)) return null
    val attributes = parts.drop(1).mapNotNull {
        when (it.substringBefore('=').trim().lowercase()) {
            "secure", "domain" -> null
            "samesite" -> if (it.substringAfter('=').trim().equals("none", true)) "SameSite=Lax" else it
            else -> it
        }
    }
    return (listOf(parts.first()) + attributes).joinToString("; ")
}

private fun InputStream.line(): String {
    val result = StringBuilder()
    while (result.length <= 16384) {
        val ch = read()
        if (ch == -1) throw EOFException()
        if (ch == 13) {
            require(read() == 10)
            return result.toString()
        }
        require(ch == 9 || (ch >= 32 && ch != 127))
        result.append(ch.toChar())
    }
    throw IOException()
}

private fun InputStream.headers(): Headers {
    val result = mutableListOf<Pair<String, String>>()
    var size = 0
    while (true) {
        val line = line()
        if (line.isEmpty()) return result
        size += line.length
        val key = line.substringBefore(':')
        require(size <= 65536 && result.size < 128 && ':' in line && FIELD.matches(key))
        result += key to line.substringAfter(':').trim(' ', '\t')
    }
}

private fun Headers.values(name: String) = filter { it.first.equals(name, true) }.map { it.second }

private fun Headers.connection() =
    values("Connection").flatMap { it.split(',') }.map { it.trim().lowercase() }

private fun Headers.websocket() =
    "upgrade" in connection() && values("Upgrade").singleOrNull().equals("websocket", true)

private fun Headers.hopHeaders() = HOP + connection()

private fun Headers.framing(): Framing {
    val sizes = values("Content-Length")
    val encodings = values("Transfer-Encoding")
    require(sizes.size + encodings.size <= 1)
    if (encodings.isNotEmpty()) {
        require(encodings.single().equals("chunked", true))
        return Framing(chunked = true)
    }
    return Framing(sizes.singleOrNull()?.let {
        require(it.all { digit -> digit in '0'..'9' })
        it.toLong()
    })
}

private fun OutputStream.send(value: String) = write(value.toByteArray(Charsets.ISO_8859_1))

private fun OutputStream.finishHeaders(body: Framing, upgrade: Boolean) {
    body.length?.let { send("Content-Length: $it\r\n") }
    if (body.chunked) send("Transfer-Encoding: chunked\r\n")
    if (upgrade) send("Connection: Upgrade\r\nUpgrade: websocket\r\n\r\n")
    else send("Connection: close\r\n\r\n")
}

private fun InputStream.transferBody(out: OutputStream, body: Framing, limit: Long?) {
    val buffer = ByteArray(16384)
    fun copyBytes(size: Long) {
        var left = size
        while (left > 0) {
            val n = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw EOFException()
            out.write(buffer, 0, n)
            left -= n
        }
    }
    if (!body.chunked) {
        if (body.length != null) copyBytes(body.length)
        else if (limit == null) copyTo(out)
        return
    }
    var remaining = limit ?: Long.MAX_VALUE
    while (true) {
        val hex = line().substringBefore(';')
        require(hex.all { it in "0123456789abcdefABCDEF" })
        val count = hex.toLong(16)
        if (count > remaining) throw TooLarge()
        if (count == 0L) {
            headers() // Never forward uninspected trailers.
            out.send("0\r\n\r\n")
            return
        }
        remaining -= count
        out.send("${count.toString(16)}\r\n")
        copyBytes(count)
        require(line().isEmpty())
        out.send("\r\n")
    }
}
