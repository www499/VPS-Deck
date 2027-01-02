package dev.vpsdeck.core

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.*

/**
 * Sole transport owner. The Android adapter supplies the *current* default-network identity. An
 * attempt owns its socket before the first blocking operation. Invalidation revokes pending
 * handshakes as well as established sessions. There is no "connect without proxy" branch.
 */
class ProxyGate(private val network: () -> Long?) {
    private val active = mutableSetOf<Attempt>()
    private var epoch = 0L
    private val listeners = mutableSetOf<() -> Unit>()
    private val systemTrust by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509ExtendedTrustManager>().single()
    }

    // Bind the loopback listener to one generation, including idle time between requests.
    internal inner class Registration(private val revoke: () -> Unit) : Closeable {
        private val networkId = synchronized(active) {
            listeners += revoke
            network()
        }

        fun acquire(): Attempt = synchronized(active) {
            if (revoke !in listeners || networkId == null) throw ConnectionFailure.Network()
            begin().also {
                if (it.networkId != networkId) {
                    it.close()
                    throw ConnectionFailure.Network()
                }
            }
        }

        override fun close() {
            synchronized(active) { listeners.remove(revoke) }
        }
    }

    fun begin(): Attempt =
        synchronized(active) {
            val id = network() ?: throw ConnectionFailure.Network()
            Attempt(id, epoch).also { active += it }
        }

    fun invalidate() {
        val old =
            synchronized(active) {
                epoch++
                (active.toList() to listeners.toList()).also {
                    active.clear()
                    listeners.clear()
                }
            }
        old.first.forEach { it.close() }
        old.second.forEach { it() }
    }

    fun count(): Int = synchronized(active) { active.size }

    inner class Attempt internal constructor(internal val networkId: Long, private val revision: Long) :
        Closeable {
        private val used = AtomicBoolean()
        @Volatile private var socket: Socket? = null
        @Volatile
        var cancelled = false
            private set

        fun check() {
            if (
                cancelled ||
                    synchronized(active) { revision != epoch || network() != networkId || this !in active }
            ) {
                close()
                throw ConnectionFailure.Network()
            }
        }

        internal fun tunnel(server: Server, route: Route?, timeoutMs: Int): Socket {
            try {
                server.validate()
            } catch (e: IllegalArgumentException) {
                close()
                throw ConnectionFailure.Blocked(e.message ?: "配置不完整")
            }
            return tunnelEndpoint(server.host, server.port, route, timeoutMs, server.routeId)
        }

        internal fun tunnelEndpoint(
            host: String,
            port: Int,
            route: Route?,
            timeoutMs: Int,
            expectedRouteId: String? = null,
        ): Socket {
            if (!used.compareAndSet(false, true)) throw ConnectionFailure.Blocked("连接授权不可重复使用")
            try {
                if (route == null || (expectedRouteId != null && route.id != expectedRouteId))
                    throw ConnectionFailure.Blocked("尚未关联有效代理")
                route.validate()
                require(port in 1..65535 && timeoutMs > 0) { "端口或超时无效" }
                val target = Address.target(host)
                val proxy = Address.proxy(route)
                if (
                    port == route.port &&
                        target.literal != null &&
                        InetAddress.getByAddress(target.literal) == proxy
                )
                    throw ConnectionFailure.Blocked("代理端点不能与目标相同")
                check()
                val s = Socket(java.net.Proxy.NO_PROXY)
                synchronized(active) {
                    if (cancelled || revision != epoch) {
                        s.close()
                        throw ConnectionFailure.Network()
                    }
                    socket = s
                }
                val timedOut = AtomicBoolean()
                val deadline =
                    deadlines.schedule(
                        {
                            timedOut.set(true)
                            runCatching { s.close() }
                        },
                        timeoutMs.toLong(),
                        TimeUnit.MILLISECONDS,
                    )
                try {
                    check()
                    s.connect(InetSocketAddress(proxy, route.port), timeoutMs)
                    s.soTimeout = timeoutMs
                    s.tcpNoDelay = true
                    check()
                    when (route.mode) {
                        Mode.SOCKS5 -> socks(s, target, port, route)
                        Mode.CONNECT -> http(s, target, port, route)
                        Mode.VPN -> throw ConnectionFailure.Blocked(Route.VPN_REASON)
                    }
                    check()
                    if (s.isClosed) throw SocketTimeoutException()
                    return s
                } catch (e: IOException) {
                    if (timedOut.get()) throw SocketTimeoutException()
                    throw e
                } finally {
                    deadline.cancel(false)
                }
            } catch (e: Exception) {
                val stopped = cancelled
                close()
                throw when {
                    stopped -> ConnectionFailure.Network()
                    e is ConnectionFailure -> e
                    e is IllegalArgumentException -> ConnectionFailure.Blocked(e.message ?: "配置不完整")
                    e is SocketTimeoutException -> ConnectionFailure.Proxy("代理连接超时")
                    e is ConnectException -> ConnectionFailure.Proxy("代理端口拒绝连接")
                    else -> ConnectionFailure.Proxy("代理未响应或隧道被关闭")
                }
            }
        }

        internal fun tunnelTls(
            host: String,
            port: Int,
            route: Route?,
            timeoutMs: Int,
            pinnedCertSha256: String,
            expectedRouteId: String? = null,
        ): Socket {
            val raw = tunnelEndpoint(host, port, route, timeoutMs, expectedRouteId)
            val deadline = deadlines.schedule(
                { runCatching { raw.close() } }, timeoutMs.toLong(), TimeUnit.MILLISECONDS,
            )
            var verifier: PanelTrust? = null
            try {
                check()
                val target = Address.target(host)
                val peer = target.ascii.trimEnd('.')
                val trust = PanelTrust(pinnedCertSha256) { systemTrust }
                verifier = trust
                val context = SSLContext.getInstance("TLS")
                context.init(null, arrayOf(trust), null)
                // Layer TLS on the already-connected socket. Keep raw registered for hard cancellation.
                val tls = context.socketFactory.createSocket(raw, peer, port, true) as SSLSocket
                tls.enabledProtocols =
                    tls.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
                tls.sslParameters = tls.sslParameters.apply {
                    applicationProtocols = arrayOf("http/1.1")
                    if (target.literal == null) serverNames = listOf(SNIHostName(peer))
                    if (pinnedCertSha256.isEmpty()) endpointIdentificationAlgorithm = "HTTPS"
                }
                tls.soTimeout = timeoutMs
                tls.startHandshake()
                check()
                if (!trust.verified || raw.isClosed) throw CertificateException()
                return tls
            } catch (e: Exception) {
                val stopped = cancelled
                close()
                if (stopped || e is ConnectionFailure.Network) throw ConnectionFailure.Network()
                throw verifier?.issue ?: ConnectionFailure.Tls("面板 TLS 握手失败（如面板为 HTTP 请切换协议）")
            } finally {
                deadline.cancel(false)
            }
        }

        override fun close() {
            val owned =
                synchronized(active) {
                    cancelled = true
                    active.remove(this)
                    socket.also { socket = null }
                }
            runCatching { owned?.close() }
        }
    }

    companion object {
        internal val deadlines =
            ScheduledThreadPoolExecutor(1) { r ->
                    Thread(r, "deck-deadlines").apply { isDaemon = true }
                }
                .apply { removeOnCancelPolicy = true }

        private fun demand(ok: Boolean, reason: String = "代理响应无效") {
            if (!ok) throw ConnectionFailure.Proxy(reason)
        }

        private fun socks(s: Socket, target: Address.Target, port: Int, r: Route) {
            val out = DataOutputStream(s.getOutputStream())
            val input = DataInputStream(s.getInputStream())
            val auth = r.user.isNotEmpty()
            val method = if (auth) 2 else 0
            out.write(byteArrayOf(5, 1, method.toByte()))
            out.flush()
            demand(input.readUnsignedByte() == 5 && input.readUnsignedByte() == method, "代理认证方式不匹配")
            fun field(bytes: ByteArray) {
                demand(bytes.size in 1..255)
                out.writeByte(bytes.size)
                out.write(bytes)
            }
            if (auth) {
                out.writeByte(1)
                field(r.user.toByteArray())
                val password = r.password.toByteArray()
                try {
                    field(password)
                } finally {
                    password.fill(0)
                }
                out.flush()
                demand(
                    input.readUnsignedByte() == 1 && input.readUnsignedByte() == 0,
                    "SOCKS5 认证失败",
                )
            }
            out.write(byteArrayOf(5, 1, 0))
            val literal = target.literal
            if (literal == null) {
                out.writeByte(3)
                field(target.ascii.toByteArray(Charsets.US_ASCII))
            } else {
                out.writeByte(if (literal.size == 4) 1 else 4)
                out.write(literal)
            }
            out.writeShort(port)
            out.flush()
            demand(input.readUnsignedByte() == 5)
            demand(input.readUnsignedByte() == 0, "代理无法建立目标隧道")
            demand(input.readUnsignedByte() == 0)
            val length =
                when (input.readUnsignedByte()) {
                    1 -> 4
                    4 -> 16
                    3 -> input.readUnsignedByte().also { demand(it != 0) }
                    else -> throw IOException()
                }
            input.readFully(ByteArray(length + 2))
        }

        private fun http(s: Socket, target: Address.Target, port: Int, r: Route) {
            val endpoint = target.authority + ":" + port
            val out = s.getOutputStream()
            out.write("CONNECT $endpoint HTTP/1.1\r\nHost: $endpoint\r\n".toByteArray())
            if (r.user.isNotEmpty()) {
                val credentials = (r.user + ":" + r.password).toByteArray()
                val blob = Base64.getEncoder().encode(credentials)
                credentials.fill(0)
                try {
                    out.write("Proxy-Authorization: Basic ".toByteArray())
                    out.write(blob)
                    out.write("\r\n".toByteArray())
                } finally {
                    blob.fill(0)
                }
            }
            out.write("\r\n".toByteArray())
            out.flush()
            // Read exactly the headers, never consume the SSH identification following them.
            val input = s.getInputStream()
            val header = StringBuilder()
            while (!header.endsWith("\r\n\r\n")) {
                val ch = input.read()
                demand(ch in 1..255 && header.length < 16384)
                header.append(ch.toChar())
            }
            val status = header.toString().substringBefore("\r\n")
            demand(
                Regex("HTTP/1\\.[01] 200(?: [^\\r\\n]*)?").matches(status),
                if (status.contains(" 407")) "HTTP 代理认证失败" else "CONNECT 隧道被拒绝",
            )
        }
    }
}

/** A pin replaces system trust for this endpoint only. Never retry a failed handshake unverified. */
private class PanelTrust(
    private val pin: String,
    private val system: () -> X509ExtendedTrustManager,
) : X509ExtendedTrustManager() {
    var issue: ConnectionFailure.Trust? = null
        private set
    var verified = false
        private set

    private fun verify(chain: Array<X509Certificate>, systemCheck: (X509ExtendedTrustManager) -> Unit) {
        val leaf = chain.firstOrNull() ?: throw CertificateException()
        val observed = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(leaf.encoded))
        if (pin.isNotEmpty()) {
            if (pin != observed) {
                issue = ConnectionFailure.Trust(observed, true)
                throw CertificateException()
            }
        } else {
            try {
                systemCheck(system())
            } catch (e: CertificateException) {
                issue = ConnectionFailure.Trust(observed, false)
                throw e
            }
        }
        verified = true
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        verify(chain) { it.checkServerTrusted(chain, authType, socket) }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        verify(chain) { it.checkServerTrusted(chain, authType, engine) }

    // A provider without peer context cannot establish HTTPS hostname identity.
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        verify(chain) { throw CertificateException() }

    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String): Unit =
        throw CertificateException()

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) =
        checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) =
        checkClientTrusted(chain, authType)
}
