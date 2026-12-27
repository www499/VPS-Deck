package dev.vpsdeck.core

import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicLong

private fun waitFor(limit: Long = 10000, condition: () -> Boolean) {
    val end = System.nanoTime() + limit * 1000000
    while (!condition()) {
        check(System.nanoTime() < end) { "Timed out" }
        Thread.sleep(35)
    }
}

private inline fun <reified T : ConnectionFailure> rejected(name: String, op: () -> Unit) {
    try {
        op()
        error("$name unexpectedly succeeded")
    } catch (e: ConnectionFailure) {
        check(e is T) { "$name got " + e.javaClass.simpleName }
        println("PASS blocked $name")
    }
}

internal fun Pty.expect(text: String, limit: Long = 12000) {
    val data = ArrayList<Byte>()
    waitFor(limit) {
        val n = input.available()
        if (n > 0) {
            val bytes = ByteArray(n.coerceAtMost(32768))
            val read = input.read(bytes)
            for (i in 0 until read) data.add(bytes[i])
        }
        String(data.toByteArray(), Charsets.UTF_8).contains(text)
    }
}

fun main(args: Array<String>) {
    val base = File(args.first())
    val duration = args.last().toInt()
    val ports = Properties().apply { File(base, "ports").reader().use { load(it) } }
    fun file(n: String) = File(base, n).readText()
    fun route(kind: String, pass: String = file("auth")): Route {
        val auth = kind.startsWith("http") || kind in listOf("auth", "downgrade")
        return Route(
            "route",
            "test",
            if (kind.startsWith("http") || kind == "slow") Mode.CONNECT else Mode.SOCKS5,
            if (kind == "v6") "::1" else "127.0.0.1",
            ports.getProperty(kind).toInt(),
            if (auth) "deck" else "",
            if (auth) pass else "",
        )
    }
    val server =
        Server(
            name = "lab",
            host = "deck.invalid",
            port = 2222,
            user = "deck",
            routeId = "route",
            auth = Auth.KEY,
            secret = file("ed"),
            passphrase = file("phrase"),
            fingerprint = file("pin"),
        )
    val password = server.copy(auth = Auth.PASSWORD, secret = file("pw"), passphrase = "")
    val rsa = server.copy(secret = file("rsa"), passphrase = "")
    val network = AtomicLong(10)
    val gate = ProxyGate { network.get().takeIf { it > 0 } }

    fun connect(s: Server = server, r: Route? = route("socks"), timeout: Int = 6000) =
        Ssh.connect(gate.begin(), s, r, timeout)
    rejected<ConnectionFailure.Blocked>("missing route") { connect(r = null) }
    rejected<ConnectionFailure.Blocked>("VPN without provable policy") {
        connect(r = route("socks").copy(mode = Mode.VPN))
    }
    rejected<ConnectionFailure.Blocked>("proxy equals target") {
        connect(password.copy(host = "127.0.0.1"), route("socks").copy(port = 2222))
    }
    for (kind in
        listOf(
            "closed",
            "timeout",
            "slow",
            "badversion",
            "downgrade",
            "unreachable",
            "http-deny",
            "http-redirect",
        )) {
        rejected<ConnectionFailure.Proxy>(kind) {
            connect(
                password.copy(host = if (kind == "closed") "127.0.0.1" else "::1"),
                route(kind),
                700,
            )
        }
    }
    rejected<ConnectionFailure.Proxy>("SOCKS5 wrong password") {
        connect(r = route("auth", "invalid"))
    }
    check(gate.count() == 0)
    try {
        connect(password.copy(fingerprint = ""))
        error("Unknown key accepted")
    } catch (e: ConnectionFailure.Trust) {
        check(!e.changed && e.observed == file("pin"))
        println("PASS unknown key rejected; matches ssh-keygen -lf")
    }
    rejected<ConnectionFailure.Login>("incorrect login") {
        connect(password.copy(secret = "invalid"))
    }
    connect(server, route("auth")).use { link ->
        remoteChecks(link)
        interactiveChecks(link)
        link.shell().use { pty ->
            pty.send("printf 'lang=%s term=%s\\n' '中文' \"\$TERM\"\r".toByteArray())
            pty.expect("lang=中文 term=xterm-256color")
            pty.resize(111, 37)
            pty.send("stty size\r".toByteArray())
            pty.expect("37 111")
            println(
                "PASS encrypted Ed25519 + SOCKS5 auth + remote DNS + interactive UTF-8 PTY + resize"
            )
        }
    }
    if (connect(password).use { it.execute("command -v tmux").code == 0 }) {
        connect(password).use { link ->
            link.shell(tmux = true).use { pty ->
                pty.expect("vpsdeck")
                pty.send("DECK_RESUME=attached; printf 'tmux-%s\\n' ready\r".toByteArray())
                pty.expect("tmux-ready")
                pty.send("\u0002d".toByteArray())
                pty.expect("detached")
            }
        }
        connect(password).use { link ->
            link.shell(tmux = true).use { pty ->
                pty.expect("vpsdeck")
                pty.send("printf 'resumed-%s\\n' \"\$DECK_RESUME\"\r".toByteArray())
                pty.expect("resumed-attached")
                pty.send("exit\r".toByteArray())
            }
        }
        println("PASS real tmux detach and restore on new SSH connection")
    } else println("SKIP tmux unavailable")
    connect(password.copy(host = "127.0.0.1"), route("http")).use { check(it.connected) }
    println("PASS password + HTTP CONNECT Basic + IPv4")
    connect(rsa.copy(host = "::1"), route("v6")).use { check(it.connected) }
    connect(password.copy(host = "::1"), route("http")).use { check(it.connected) }
    println("PASS RSA + IPv6 proxy + IPv6 SSH destination + HTTP IPv6 authority")
    val stale = gate.begin()
    network.incrementAndGet()
    rejected<ConnectionFailure.Network>("stale network") {
        Ssh.connect(stale, server, route("socks"))
    }
    network.set(0)
    rejected<ConnectionFailure.Network>("absent network") { connect() }
    network.set(12)
    fun signal(kind: String) {
        val request = File(base, kind)
        request.createNewFile()
        waitFor { !request.exists() }
    }
    val tab = Terminal(gate, password, route("socks"), retryMs = 200)
    val another = Terminal(gate, rsa, route("auth"), retryMs = 200)
    try {
        tab.start()
        another.start()
        waitFor { tab.connection.value != null && another.connection.value != null }
        check(gate.count() == 2)
        val before = tab.connection.value!!
        val child =
            Terminal(gate, password, null, parent = before, caption = "test") { owner, w, h ->
                owner.shell(cols = w, rows = h)
            }
        child.start()
        waitFor { child.connection.value === before }
        check(gate.count() == 2)
        check(child.send("printf 'shared%s\\n' link\r"))
        waitFor { "sharedlink" in String(child.transcript.read(0).bytes) }
        child.close()
        check(before.connected && gate.count() == 2)
        println("PASS secondary PTY channel reuses SSH without disconnecting parent")
        check(tab.send("printf 'one%s\\n' ABC\r"))
        check(another.send("printf 'two%s\\n' DEF\r"))
        fun history(tab: Terminal) =
            String(tab.transcript.read(maxOf(0L, tab.transcript.offset.value - 8192)).bytes)
        waitFor { "oneABC" in history(tab) && "twoDEF" in history(another) }
        check("twoDEF" !in history(tab) && "oneABC" !in history(another))
        println("PASS two simultaneous isolated terminals")
        another.close()
        val denied = File(base, "deny")
        check(denied.createNewFile())
        signal("cut")
        waitFor { File(base, "refused").exists() && tab.status.value.phase == Phase.RETRY }
        check(!before.connected && tab.connection.value == null && gate.count() == 0)
        check(!tab.send("must-not-replay"))
        check(denied.delete())
        println(
            "PASS initial automatic retry hit an unavailable proxy, no bypass and no queued input"
        )
        waitFor(16000) { tab.connection.value?.let { it !== before } == true }
        check(!before.connected)
        val reconnected = tab.connection.value!!
        println("PASS severed proxy, fresh tunnel on automatic reconnect")
        network.incrementAndGet()
        gate.invalidate()
        check(!reconnected.connected)
        waitFor(16000) { tab.connection.value?.let { it !== reconnected } == true }
        println("PASS simulated network switch revoked live connection; policy reapplied")
        check(tab.send("printf 'resume%s\\n' OK\r"))
        waitFor { "resumeOK" in history(tab) }
        check("must-not-replay" !in history(tab))
        println("PASS detached transcript replay (JVM only)")
        val start = System.nanoTime()
        var maxRss = 0
        var maxFds = 0
        var count = 0
        while (System.nanoTime() - start < duration * 1000000000L) {
            check(tab.send("printf 'tick%s\\n' $count\r"))
            waitFor { "tick$count" in history(tab) }
            count++
            maxFds = maxOf(maxFds, File("/proc/self/fd").list()!!.size)
            maxRss =
                maxOf(
                    maxRss,
                    File("/proc/self/status")
                        .readLines()
                        .first { it.startsWith("VmRSS:") }
                        .filter(Char::isDigit)
                        .toInt(),
                )
            if (count % 60 == 0)
                println("JVM sample: $count echoes, peak RSS $maxRss KiB, max $maxFds FDs")
            if (count % 15 == 0) Thread.sleep(16500) else Thread.sleep(750)
        }
        check(tab.connection.value != null && gate.count() == 1)
        println(
            "PASS JVM soak >=${duration}s, $count echoes, peak sampled RSS $maxRss KiB, max $maxFds FDs"
        )
    } finally {
        tab.close()
        another.close()
    }
    waitFor { gate.count() == 0 }
    signal("rotate")
    try {
        connect(password)
        error("Rotated key accepted")
    } catch (e: ConnectionFailure.Trust) {
        check(e.changed && e.observed == file("otherpin"))
        println("PASS actual OpenSSH host key rotation blocked")
    }
    check(gate.count() == 0)
}
