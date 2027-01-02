package dev.vpsdeck.core

import java.io.*
import java.net.*
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.*
import javax.net.ssl.*
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PanelBridgeTest {
    @get:Rule val temp = TemporaryFolder()
    private val loop = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val gate = ProxyGate { 1L }

    private fun Socket.send(text: String) = getOutputStream().write(text.toByteArray())
    private fun InputStream.head(): String {
        val value = StringBuilder()
        while (!value.endsWith("\r\n\r\n")) {
            val b = read()
            check(b >= 0 && value.length < 65536)
            value.append(b.toChar())
        }
        return value.toString()
    }

    // The proxy maps only panel.invalid:2095 to the separate fixture listener. Neither
    // the listener's port nor its IP is present in the bridge's destination configuration.
    private inner class Lab(
        mode: Mode, tls: SSLContext? = null, hostName: String = "panel.invalid",
    ) : Closeable {
        private val proxy = ServerSocket(0, 32, loop)
        private val origin = tls?.serverSocketFactory?.createServerSocket(0, 8, loop)
            ?: ServerSocket(0, 32, loop)
        val route = Route(mode = mode, port = proxy.localPort)
        val server = Server(
            host = "ssh.invalid", panelHost = hostName, panelEnabled = true,
            panelHttps = tls != null, routeId = route.id,
        )
        val targets = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<String>()
        val errors = LinkedBlockingQueue<Throwable>()
        val assetsStarted = CountDownLatch(12)
        val releaseAssets = CountDownLatch(1)
        private fun listen(socket: ServerSocket, action: (Socket) -> Unit) {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: SocketException) { break }
                    thread(isDaemon = true) {
                        try {
                            client.soTimeout = 5000
                            client.use(action)
                        } catch (_: SSLHandshakeException) {
                            // Expected when the client rejects a certificate.
                        } catch (_: SocketException) {
                            // The client may cancel either half of a relay.
                        } catch (e: Throwable) {
                            errors.add(e)
                        }
                    }
                }
            }
        }
        init {
            if (origin is SSLServerSocket) {
                origin.sslParameters = origin.sslParameters.apply {
                    applicationProtocols = arrayOf("h2", "http/1.1")
                }
            }
            listen(proxy) { client ->
                val data = DataInputStream(client.getInputStream())
                val target = if (mode == Mode.CONNECT) {
                    val command = data.head().substringBefore("\r\n")
                    assertEquals("CONNECT panel.invalid:2095 HTTP/1.1", command)
                    client.send("HTTP/1.1 200 OK\r\n\r\n")
                    command.split(' ')[1]
                } else {
                    assertArrayEquals(byteArrayOf(5, 1, 0), data.readNBytes(3))
                    client.getOutputStream().write(byteArrayOf(5, 0))
                    assertArrayEquals(byteArrayOf(5, 1, 0, 3), data.readNBytes(4))
                    val host = String(data.readNBytes(data.readUnsignedByte()))
                    val port = data.readUnsignedShort()
                    client.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 1))
                    "$host:$port"
                }
                targets += target
                assertEquals("$hostName:2095", target)
                Socket(loop, origin.localPort).use { dest ->
                    thread(isDaemon = true) {
                        runCatching { data.copyTo(dest.getOutputStream()) }
                        runCatching { dest.shutdownOutput() }
                    }
                    dest.getInputStream().copyTo(client.getOutputStream())
                }
            }
            listen(origin) { peer ->
                val input = peer.getInputStream()
                val head = input.head()
                if (peer is SSLSocket) assertEquals("http/1.1", peer.applicationProtocol)
                val path = head.split(' ')[1]
                val body = when {
                    "Transfer-Encoding: chunked" in head -> input.head()
                    "Content-Length: " in head -> String(input.readNBytes(
                        head.substringAfter("Content-Length: ").substringBefore("\r\n").toInt()
                    ))
                    else -> ""
                }
                requests += head + body
                if (path.startsWith("/assets/")) {
                    assetsStarted.countDown()
                    check(releaseAssets.await(10, TimeUnit.SECONDS))
                }
                when (path) {
                    "/spa" -> peer.send("HTTP/1.1 200 OK\r\n" +
                        "X-CSRF-Token: test-token\r\nConnection: X-Hop\r\nX-Hop: discard\r\n" +
                        "Content-Security-Policy: script-src 'none'\r\n" +
                        "content-security-policy: default-src *\r\n" +
                        "Content-Security-Policy-Report-Only: discard\r\n" +
                        "Report-To: discard\r\nNEL: discard\r\nReporting-Endpoints: discard\r\n" +
                        "Clear-Site-Data: discard\r\nPermissions-Policy: discard\r\n" +
                        "X-Frame-Options: discard\r\nLink: discard\r\nRefresh: discard\r\n" +
                        "Cache-Control: discard\r\nContent-Length: 2\r\n\r\nok")
                    "/missing" -> peer.send("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n")
                    "/bad-gateway" -> peer.send("HTTP/1.1 502 Bad Gateway\r\n" +
                        "x-vpsdeck-local-error: 1\r\nContent-Length: 0\r\n\r\n")
                    "/app/auth/start" -> peer.send("HTTP/1.1 302 Found\r\nLocation: ../home?a=%2F#top\r\n\r\n")
                    "/app/home?a=1" -> peer.send("HTTP/1.1 302 Found\r\nLocation: ?b=2#tab\r\n\r\n")
                    "/app/home?b=2" -> peer.send("HTTP/1.1 302 Found\r\nLocation: #tab\r\n\r\n")
                    "/same" -> peer.send("HTTP/1.1 302 Found\r\nLocation: //PANEL.invalid:2095/?a#b\r\n\r\n")
                    "/wrong-port" -> peer.send("HTTP/1.1 302 Found\r\nLocation: //panel.invalid:443/\r\n\r\n")
                    "/login" -> peer.send("HTTP/1.1 302 Found\r\n" +
                        "Location: http://panel.invalid:2095/app/?a=1\r\n" +
                        "Set-Cookie: uid=123; Domain=panel.invalid; Secure; HttpOnly; SameSite=None\r\n" +
                        "Set-Cookie: __vpsdeck_bridge=fake\r\nStrict-Transport-Security: max-age=1\r\n" +
                        "Alt-Svc: h3=\":443\"\r\nContent-Length: 0\r\n\r\n")
                    "/external" -> peer.send("HTTP/1.1 302 Found\r\nLocation: //outside.invalid/path\r\n\r\n")
                    "/chunks" -> peer.send("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n" +
                        "2;foo=bar\r\nok\r\n1\r\n!\r\n0\r\nX-Trailer: discard\r\n\r\n")
                    "/ws" -> {
                        peer.send("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n" +
                            "Connection: Upgrade\r\nSec-WebSocket-Accept: sample\r\n\r\n")
                        peer.getOutputStream().write(input.readNBytes(4))
                        input.read()
                    }
                    "/eof" -> peer.send("HTTP/1.1 200 OK\r\n\r\nend")
                    "/empty" -> peer.send("HTTP/1.1 204 No Content\r\n\r\n")
                    "/cached" -> peer.send("HTTP/1.1 304 Not Modified\r\nContent-Length: 2\r\n\r\n")
                    else -> peer.send("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok")
                }
            }
        }
        override fun close() {
            proxy.close()
            origin.close()
            errors.peek()?.let { throw it }
        }
    }

    private fun PanelBridge.request(
        path: String, cookie: String = "", method: String = "GET", extra: String = "", body: String = "",
    ) = Socket(loop, port).use { client ->
        client.soTimeout = 5000
        client.send("$method $path HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n" +
            (if (cookie.isEmpty()) "" else "Cookie: $cookie\r\n") + "$extra\r\n$body")
        String(client.getInputStream().readBytes())
    }

    private fun PanelBridge.enter(): String {
        val entry = URI(start())
        assertEquals("127.0.0.1", entry.host)
        assertEquals(port, entry.port)
        val response = request(entry.path)
        assertTrue(response.startsWith("HTTP/1.1 302"))
        assertTrue(response.contains("Location: /app/\r\n"))
        assertTrue(response.contains("Path=/; HttpOnly; SameSite=Lax"))
        val cookie = response.substringAfter("Set-Cookie: ").substringBefore(';')
        assertEquals("__vpsdeck_bridge=" + entry.path.split('/')[2], cookie)
        return cookie
    }

    @Test
    fun authorizedHttpOverBothRoutes() {
        for (mode in listOf(Mode.SOCKS5, Mode.CONNECT)) Lab(mode).use { lab ->
            PanelBridge(gate, lab.server, lab.route).use { bridge ->
                val cookie = bridge.enter()
                val local = "http://127.0.0.1:${bridge.port}"
                fun denied(response: String) = assertTrue(response.startsWith("HTTP/1.1 403"))
                denied(bridge.request("/app/"))
                denied(bridge.request("/_deck/wrong/enter"))
                denied(bridge.request("/app/", cookie + "x"))
                denied(bridge.request("/app/", "$cookie; $cookie"))
                denied(bridge.request("/app/", cookie, extra = "Origin: https://other.invalid\r\n"))
                denied(bridge.request("/", cookie, "CONNECT"))
                denied(bridge.request("/", cookie, extra = "Content-Length: 0\r\nTransfer-Encoding: chunked\r\n"))
                assertTrue(bridge.request("/", cookie, extra = "Content-Length: 16777217\r\n")
                    .startsWith("HTTP/1.1 413"))
                assertTrue(lab.targets.isEmpty())

                val response = bridge.request("/login", cookie, "POST",
                    "Origin: $local\r\nReferer: $local/app/\r\nContent-Type: application/json\r\n" +
                        "Content-Length: 7\r\nProxy-Authorization: Basic secret\r\n", "{\"a\":1}")
                assertTrue(response.contains("Location: $local/app/?a=1\r\n"))
                assertTrue(response.contains("Set-Cookie: uid=123; HttpOnly; SameSite=Lax\r\n"))
                listOf("Domain=", "Secure", "Strict-Transport", "__vpsdeck_bridge", "Alt-Svc")
                    .forEach { assertFalse(response.contains(it)) }
                val login = lab.requests.single()
                assertTrue(login.contains("Host: panel.invalid:2095\r\n"))
                assertTrue(login.contains("Origin: http://panel.invalid:2095\r\n"))
                assertTrue(login.contains("Referer: http://panel.invalid:2095/app/\r\n"))
                assertTrue(login.endsWith("{\"a\":1}"))
                assertFalse(login.contains("Proxy-Authorization"))
                val chunks = bridge.request("/chunks", "$cookie; uid=123", "PATCH",
                    "Transfer-Encoding: chunked\r\n", "3\r\nabc\r\n0\r\n\r\n")
                assertTrue(chunks.endsWith("2\r\nok\r\n1\r\n!\r\n0\r\n\r\n"))
                assertTrue(lab.requests.last().contains("Cookie: uid=123\r\n"))
                assertTrue(lab.requests.last().endsWith("3\r\nabc\r\n0\r\n\r\n"))
                assertTrue(bridge.request("/app/", cookie).endsWith("\r\n\r\nok"))
                assertTrue(bridge.request("/app/", cookie, "HEAD").endsWith("\r\n\r\n"))
                assertTrue(bridge.request("/eof", cookie, "PUT").endsWith("\r\n\r\nend"))
                assertTrue(bridge.request("/empty", cookie, "DELETE").startsWith("HTTP/1.1 204"))
                assertTrue(bridge.request("/cached", cookie, "OPTIONS").startsWith("HTTP/1.1 304"))
                assertTrue(bridge.request("/external", cookie).startsWith("HTTP/1.1 502"))
                assertEquals(8, lab.targets.size)
                assertEquals(lab.targets.size, lab.requests.size)
                assertTrue(lab.requests.none { it.contains(cookie) })
            }
            assertEquals(0, gate.count())
        }
    }

    @Test
    fun spaHeadersAndEmptyErrorArePreserved() {
        Lab(Mode.SOCKS5).use { lab ->
            PanelBridge(gate, lab.server, lab.route).use { bridge ->
                val cookie = bridge.enter()
                val response = bridge.request("/spa", cookie, extra = "Origin: null\r\n")
                assertTrue(response.startsWith("HTTP/1.1 200"))
                assertTrue(lab.requests.single().contains("Origin: http://panel.invalid:2095\r\n"))
                assertTrue(response.contains("X-CSRF-Token: test-token\r\n"))
                assertFalse(response.contains("discard"))
                val csp = response.lines().single { it.startsWith("Content-Security-Policy:", true) }
                assertTrue(csp.contains("default-src 'none'"))
                assertTrue(csp.contains("script-src 'self' 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' blob:"))
                assertTrue(csp.contains("style-src 'self' 'unsafe-inline' blob:"))
                assertTrue(csp.contains("img-src 'self' data: blob:"))
                assertTrue(csp.contains("font-src 'self' data: blob:"))
                assertTrue(csp.contains("connect-src 'self' ws://127.0.0.1:${bridge.port} data: blob:;"))
                assertTrue(csp.contains("worker-src 'self' blob:"))
                assertFalse(csp.contains("*"))
                val missing = bridge.request("/missing", cookie)
                assertTrue(missing.startsWith("HTTP/1.1 404 Not Found\r\n"))
                assertTrue(missing.contains("Content-Length: 0\r\n"))
                assertTrue(missing.endsWith("\r\n\r\n"))
                val gateway = bridge.request("/bad-gateway", cookie)
                assertTrue(gateway.startsWith("HTTP/1.1 502"))
                assertFalse(gateway.contains(LOCAL_ERROR_HEADER, ignoreCase = true))
            }
        }
    }

    @Test
    fun redirectsStayOnBridgeAndPreservePathQueryAndFragment() {
        Lab(Mode.CONNECT).use { lab ->
            PanelBridge(gate, lab.server, lab.route).use { bridge ->
                val cookie = bridge.enter()
                for ((path, expected) in mapOf(
                    "/app/auth/start" to "/app/home?a=%2F#top",
                    "/app/home?a=1" to "/app/home?b=2#tab",
                    "/app/home?b=2" to "/app/home?b=2#tab",
                    "/same" to "/?a#b",
                )) {
                    val response = bridge.request(path, cookie)
                    assertTrue(response.contains("Location: http://127.0.0.1:${bridge.port}$expected\r\n"))
                }
                assertTrue(bridge.request("/wrong-port", cookie).startsWith("HTTP/1.1 502"))
            }
        }
    }

    @Test
    fun burstOfAssetsQueuesWhileWorkersAreBusy() {
        Lab(Mode.SOCKS5).use { lab ->
            PanelBridge(gate, lab.server, lab.route).use { bridge ->
                val cookie = bridge.enter()
                val clients = mutableListOf<Socket>()
                try {
                    repeat(36) { index ->
                        val client = Socket(loop, bridge.port)
                        clients += client
                        client.soTimeout = 5000
                        client.send("GET /assets/$index.js HTTP/1.1\r\nHost: 127.0.0.1:${bridge.port}\r\n" +
                            "Cookie: $cookie\r\n\r\n")
                    }
                    assertTrue(lab.assetsStarted.await(5, TimeUnit.SECONDS))
                    lab.releaseAssets.countDown()
                    for (client in clients) {
                        assertTrue(String(client.getInputStream().readBytes()).endsWith("\r\n\r\nok"))
                    }
                    assertEquals(clients.size, lab.requests.distinct().size)
                } finally {
                    lab.releaseAssets.countDown()
                    clients.forEach { it.close() }
                }
            }
        }
        assertEquals(0, gate.count())
    }

    @Test
    fun upgradeRevokedAndListenerCannotReopen() {
        Lab(Mode.SOCKS5).use { lab ->
            PanelBridge(gate, lab.server, lab.route).use { bridge ->
                val cookie = bridge.enter()
                val port = bridge.port
                Socket(loop, port).use { client ->
                    client.soTimeout = 5000
                    client.send("GET /ws HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nCookie: $cookie\r\n" +
                        "Connection: Upgrade\r\nUpgrade: websocket\r\n\r\nping")
                    val input = client.getInputStream()
                    val head = input.head()
                    assertTrue(head.startsWith("HTTP/1.1 101"))
                    assertFalse(head.contains("Content-Security-Policy", true))
                    assertEquals("ping", String(input.readNBytes(4)))
                    assertEquals(1, gate.count())
                    gate.invalidate()
                    assertEquals(-1, input.read())
                    assertThrows(IOException::class.java) { Socket(loop, port).close() }
                    assertEquals(0, gate.count())
                }
            }
        }
    }

    @Test
    fun missingProxyAndOfflineNeverReachOrigin() {
        Lab(Mode.CONNECT).use { lab ->
            val unavailable = ServerSocket(0, 1, loop).use { lab.route.copy(port = it.localPort) }
            for (g in listOf(gate, ProxyGate { null })) {
                val errors = LinkedBlockingQueue<ConnectionFailure>()
                PanelBridge(g, lab.server, unavailable, onError = { errors.add(it) }).use { bridge ->
                    val cookie = bridge.enter()
                    val response = bridge.request("/app/", cookie)
                    assertTrue(response.startsWith("HTTP/1.1 502"))
                    assertFalse(response.contains(cookie))
                    val failure = errors.poll(2, TimeUnit.SECONDS)
                    if (g === gate) assertTrue(failure is ConnectionFailure.Proxy)
                    else assertTrue(failure is ConnectionFailure.Network)
                    assertTrue(lab.requests.isEmpty())
                    assertEquals(0, g.count())
                }
            }
        }
    }

    @Test
    fun plainHttpAfterConnectIsTlsFailure() {
        ServerSocket(0, 1, loop).use { proxy ->
            val route = Route(mode = Mode.CONNECT, port = proxy.localPort)
            val server = Server(host = "panel.invalid", panelEnabled = true,
                panelHttps = true, routeId = route.id)
            val errors = LinkedBlockingQueue<ConnectionFailure>()
            val peer = CompletableFuture.runAsync {
                proxy.accept().use { client ->
                    client.soTimeout = 5000
                    val input = client.getInputStream()
                    assertTrue(input.head().startsWith("CONNECT panel.invalid:2095 "))
                    client.send("HTTP/1.1 200 OK\r\n\r\n")
                    assertEquals(22, input.read()) // TLS handshake record
                    client.send("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n")
                }
            }
            PanelBridge(gate, server, route, onError = { errors.add(it) }).use { bridge ->
                val response = bridge.request("/app/", bridge.enter())
                peer.get(5, TimeUnit.SECONDS)
                assertTrue(response.startsWith("HTTP/1.1 502"))
                assertTrue(response.contains("$LOCAL_ERROR_HEADER: 1"))
                assertTrue(errors.poll(2, TimeUnit.SECONDS) is ConnectionFailure.Tls)
                assertEquals(0, gate.count())
            }
        }
    }

    private fun certificate(alias: String): Pair<SSLContext, String> {
        val store = File(temp.root, "$alias.p12")
        val tool = File(System.getProperty("java.home"), "bin/keytool")
        val password = "test-only"
        val process = ProcessBuilder(
            tool.path, "-genkeypair", "-alias", alias, "-keystore", store.path, "-storetype",
            "PKCS12", "-storepass", password, "-keyalg", "EC", "-groupname", "secp256r1",
            "-dname", "CN=panel.invalid", "-ext", "SAN=dns:panel.invalid", "-validity", "2",
        ).redirectErrorStream(true).start()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        assertEquals(process.inputStream.bufferedReader().readText(), 0, process.exitValue())
        val keys = KeyStore.getInstance("PKCS12")
        store.inputStream().use { keys.load(it, password.toCharArray()) }
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(keys, password.toCharArray())
        val context = SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) }
        val hash = MessageDigest.getInstance("SHA-256").digest(keys.getCertificate(alias).encoded)
        return context to "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(hash)
    }

    @Test
    fun trustedCertificateStillRequiresTheCorrectHostname() {
        val (context, observed) = certificate("trusted")
        val properties = mapOf(
            "javax.net.ssl.trustStore" to File(temp.root, "trusted.p12").path,
            "javax.net.ssl.trustStorePassword" to "test-only",
            "javax.net.ssl.trustStoreType" to "PKCS12",
        )
        val previous = properties.keys.associateWith(System::getProperty)
        try {
            properties.forEach { (key, value) -> System.setProperty(key, value) }
            for (name in listOf("panel.invalid", "wrong.invalid")) {
                Lab(Mode.SOCKS5, context, name).use { lab ->
                    val events = LinkedBlockingQueue<ConnectionFailure.Trust>()
                    PanelBridge(gate, lab.server, lab.route, { events.add(it) }).use { bridge ->
                        val response = bridge.request("/app/", bridge.enter())
                        if (name == "panel.invalid") {
                            assertTrue(response.endsWith("\r\n\r\nok"))
                            assertEquals(1, lab.requests.size)
                        } else {
                            assertTrue(response.startsWith("HTTP/1.1 502"))
                            val issue = requireNotNull(events.poll(2, TimeUnit.SECONDS))
                            assertEquals(observed, issue.observed)
                            assertFalse(issue.changed)
                            assertTrue(lab.requests.isEmpty())
                        }
                    }
                }
            }
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            }
        }
    }

    @Test
    fun selfSignedBeforeTrustPinnedAndRotated() {
        val (first, pin) = certificate("first")
        val (next, rotated) = certificate("next")
        fun checkTls(context: SSLContext, expected: String, observed: String?) {
            Lab(Mode.CONNECT, context).use { lab ->
                val events = LinkedBlockingQueue<ConnectionFailure.Trust>()
                val server = lab.server.copy(panelCertPin = expected)
                PanelBridge(gate, server, lab.route, { events.add(it) }).use { bridge ->
                    val response = bridge.request("/app/", bridge.enter())
                    if (observed != null) {
                        assertTrue(response.startsWith("HTTP/1.1 502"))
                        val issue = requireNotNull(events.poll(2, TimeUnit.SECONDS))
                        assertEquals(observed, issue.observed)
                        assertEquals(expected.isNotEmpty(), issue.changed)
                        assertTrue(lab.requests.isEmpty())
                    } else {
                        assertTrue(response.endsWith("\r\n\r\nok"))
                        assertTrue(events.isEmpty())
                        assertEquals(1, lab.requests.size)
                    }
                    assertEquals(1, lab.targets.size)
                }
            }
        }
        checkTls(first, "", pin)
        checkTls(first, pin, null)
        checkTls(next, pin, rotated)
        assertEquals(0, gate.count())
    }
}
