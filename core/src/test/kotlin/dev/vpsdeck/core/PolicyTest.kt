package dev.vpsdeck.core

import org.junit.Assert.*
import org.junit.Test

class PolicyTest {
    @Test
    fun nameIsNotResolved() {
        assertEquals("deck.invalid", Address.target("deck.invalid").ascii)
        assertEquals("xn--fsqu00a.test", Address.target("例子.test").ascii)
        assertNull(Address.target("node.example").literal)
    }

    @Test
    fun literals() {
        assertEquals(4, Address.literal("192.0.2.4")!!.size)
        assertEquals(16, Address.literal("2001:db8::a")!!.size)
        assertEquals("[::1]", Address.target("::1").authority)
        listOf("1.2.3.256", "01.0.0.1", "1:2", "a::2::3", "::1%eth0", "example.test").forEach {
            assertNull(Address.literal(it))
        }
    }

    @Test
    fun rejectInjection() {
        listOf("x\r\nHost: a", "x@proxy", "a/b", "host:22", "localhost\t", "a..com", "2001:db8:::1")
            .forEach {
                assertThrows(IllegalArgumentException::class.java) { Address.target(it) }
            }
    }

    @Test
    fun closedDefaults() {
        listOf(
                Route(mode = Mode.VPN),
                Route(address = "proxy.test"),
                Route(port = 0),
                Route(port = 65536),
                Route(user = "only-user"),
                Route(password = "only-pass"),
                Route(address = "0.0.0.0"),
                Route(mode = Mode.CONNECT, user = "a:b", password = "test"),
            )
            .forEach { assertThrows(IllegalArgumentException::class.java) { it.validate() } }
    }

    @Test
    fun blockAmbiguousEndpoints() {
        for (v in
            listOf(
                "[[::1]]",
                "[127.0.0.1]",
                "[name.test]",
                "127。0。0。1",
                "１２７.０.０.１",
                "localhost.",
            )) {
            assertThrows(IllegalArgumentException::class.java) { Address.target(v) }
        }
        assertEquals("[2001:db8::99]", Address.target("[2001:db8::99]").authority)
        assertThrows(IllegalArgumentException::class.java) {
            Route(address = "[localhost]").validate()
        }
        assertThrows(IllegalArgumentException::class.java) { Route(address = "ff02::1").validate() }
    }

    @Test
    fun boundedCredentials() {
        Route(user = "x", password = "测".repeat(85)).validate()
        assertThrows(IllegalArgumentException::class.java) {
            Route(user = "x", password = "测".repeat(86)).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            Route(user = "a".repeat(256), password = "x").validate()
        }
    }

    @Test
    fun shellQuoting() {
        assertEquals("'a'\"'\"'b'", shellQuote("a'b"))
        assertThrows(IllegalArgumentException::class.java) { shellQuote("\u0000") }
    }

    @Test
    fun redaction() {
        assertFalse(Server(secret = "token", passphrase = "token").toString().contains("token"))
        assertFalse(Route(password = "token").toString().contains("token"))
    }

    @Test
    fun panelConfiguration() {
        val server = Server(
            name = "demo", host = "2001:db8::7", routeId = "route", user = "u",
            secret = "x", panelEnabled = true,
        )
        server.validate()
        assertEquals("http://[2001:db8::7]:2095/app/", server.panelDisplayUrl())
        assertEquals("/app/", server.copy(panelPath = "").normalizedPanelPath())
        assertEquals("/ui/", server.copy(panelPath = " ui/ ").normalizedPanelPath())
        val tls = server.copy(
            panelHttps = true, panelHost = "panel.invalid", panelPort = 443,
            panelCertPin = "SHA256:" + "a".repeat(43),
        )
        tls.validate()
        assertEquals("https://panel.invalid/app/", tls.panelDisplayUrl())
        assertEquals("Server(${server.id})", tls.toString())
        for (path in listOf("", "ui", "//elsewhere", "/\\host", "/x?", "/#", "/a b", "/\r\n", "/".padEnd(257, 'a'))) {
            assertThrows(IllegalArgumentException::class.java) { tls.copy(panelPath = path).validate() }
        }
        for (invalid in listOf(
            tls.copy(panelHost = "a\r\nx"), tls.copy(panelPort = 0), tls.copy(panelPort = 65536),
            tls.copy(panelCertPin = "SHA256:short"),
        )) assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
    }

    @Test
    fun panelRouteCannotBeSubstituted() {
        val gate = ProxyGate { 1L }
        val route = Route()
        assertThrows(ConnectionFailure.Blocked::class.java) {
            gate.begin().tunnelEndpoint("demo.invalid", 80, route, 500, "other")
        }
        assertThrows(ConnectionFailure.Blocked::class.java) {
            gate.begin().tunnelEndpoint("localhost", route.port, route, 500)
        }
        assertEquals(0, gate.count())
    }

    @Test
    fun boundedReplay() {
        val log = Transcript(5)
        log.append("abcdefgh".toByteArray())
        assertEquals("defgh", String(log.read(0).bytes))
        log.append("ij".toByteArray())
        assertEquals("fghij", String(log.read(0).bytes))
        assertTrue(log.read(2).gap)
        assertEquals("ij", String(log.read(8).bytes))
        log.erase()
        assertTrue(log.read(0).bytes.isEmpty())
    }
}
