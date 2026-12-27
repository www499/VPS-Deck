package dev.vpsdeck.core

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private class PinnedKeys(private val expected: String) : HostKeyRepository {
    var observed: String = ""
        private set

    override fun check(host: String, key: ByteArray): Int {
        observed =
            "SHA256:" +
                Base64.getEncoder()
                    .withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(key))
        return when {
            expected.isEmpty() -> HostKeyRepository.NOT_INCLUDED
            observed == expected -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) = error("Read-only")

    override fun remove(host: String?, type: String?) = error("Read-only")

    override fun remove(host: String?, type: String?, key: ByteArray?) = error("Read-only")

    override fun getKnownHostsRepositoryID() = "Deck"

    override fun getHostKey(): Array<HostKey> = emptyArray()

    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

// Deliberately withhold the destination from JSch. Each repository holds one user's
// verified pin for one server. No shared known_hosts database or hostname lookup is used.
private const val CHANNEL_LABEL = "tunnel.invalid"
private const val CHANNEL_PORT = 22

/** JSch receives a connected tunnel, never a dialer. Even a library retry is denied. */
private class TunnelOnly(private val tunnel: Socket, private val attempt: ProxyGate.Attempt) :
    SocketFactory {
    private val consumed = AtomicBoolean()

    override fun createSocket(host: String, port: Int): Socket {
        attempt.check()
        if (
            host != CHANNEL_LABEL ||
                port != CHANNEL_PORT ||
                !consumed.compareAndSet(false, true) ||
                !tunnel.isConnected ||
                tunnel.isClosed
        )
            throw IOException()
        return tunnel
    }

    override fun getInputStream(socket: Socket): InputStream = tunnel.getInputStream()

    override fun getOutputStream(socket: Socket): OutputStream = tunnel.getOutputStream()
}

object Ssh {
    // Use the same lightweight crypto implementations on Android 10 and on the test JVM.
    init {
        JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
    }

    fun connect(
        attempt: ProxyGate.Attempt,
        server: Server,
        route: Route?,
        timeoutMs: Int = 12000,
        report: (ConnectionState) -> Unit = {},
    ): Link {
        val jsch = JSch()
        val pins = PinnedKeys(server.fingerprint)
        var session: Session? = null
        var success = false
        try {
            report(ConnectionState(Phase.DIAL))
            val started = System.nanoTime()
            val socket = attempt.tunnel(server, route, timeoutMs)
            val elapsed = (System.nanoTime() - started) / 1_000_000
            report(ConnectionState(Phase.TUNNEL, "正在核验 SSH 主机", elapsed))
            val deadline =
                ProxyGate.deadlines.schedule(
                    { runCatching { socket.close() } },
                    timeoutMs.toLong() * 2,
                    TimeUnit.MILLISECONDS,
                )
            try {
                jsch.hostKeyRepository = pins
                if (server.auth == Auth.KEY) {
                    val key = server.secret.toByteArray()
                    val phrase = server.passphrase.takeIf { it.isNotEmpty() }?.toByteArray()
                    try {
                        jsch.addIdentity("deck-key", key, null, phrase)
                    } catch (_: Exception) {
                        throw ConnectionFailure.Key()
                    } finally {
                        key.fill(0)
                        phrase?.fill(0)
                    }
                }
                session = jsch.getSession(server.user, CHANNEL_LABEL, CHANNEL_PORT)
                session.setSocketFactory(TunnelOnly(socket, attempt))
                session.setConfig("StrictHostKeyChecking", "yes")
                session.setConfig(
                    "server_host_key",
                    "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256",
                )
                session.setConfig(
                    "kex",
                    "curve25519-sha256,curve25519-sha256@libssh.org,ecdh-sha2-nistp256,diffie-hellman-group14-sha256",
                )
                for (dir in listOf("s2c", "c2s")) {
                    session.setConfig(
                        "mac.$dir",
                        "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha2-256,hmac-sha2-512",
                    )
                }
                session.setConfig("enable_auth_none", "no")
                session.setConfig("MaxAuthTries", "1")
                session.setConfig(
                    "PreferredAuthentications",
                    if (server.auth == Auth.KEY) "publickey" else "password",
                )
                if (server.auth == Auth.PASSWORD) {
                    val password = server.secret.toByteArray()
                    try {
                        session.setPassword(password)
                    } finally {
                        password.fill(0)
                    }
                }
                session.serverAliveInterval = 15000
                session.serverAliveCountMax = 3
                session.setDaemonThread(true)
                attempt.check()
                session.connect(timeoutMs)
                attempt.check()
                if (pins.observed.isEmpty() || pins.observed != server.fingerprint)
                    throw ConnectionFailure.Blocked("主机校验失败")
                report(ConnectionState(Phase.ONLINE, latency = elapsed))
                val link = Link(session, attempt, elapsed)
                success = true
                return link
            } finally {
                deadline.cancel(false)
            }
        } catch (e: ConnectionFailure) {
            throw e
        } catch (e: Exception) {
            throw when {
                attempt.cancelled -> ConnectionFailure.Network()
                pins.observed.isNotEmpty() && pins.observed != server.fingerprint ->
                    ConnectionFailure.Trust(pins.observed, server.fingerprint.isNotEmpty())
                e.message?.contains("auth", true) == true -> ConnectionFailure.Login()
                else -> ConnectionFailure.Transport()
            }
        } finally {
            if (!success) {
                attempt.close()
                runCatching { session?.disconnect() }
            }
            runCatching { jsch.removeAllIdentity() }
        }
    }
}

class Link
internal constructor(
    internal val session: Session,
    internal val attempt: ProxyGate.Attempt,
    val latency: Long,
) : Closeable {
    val connected
        get() = !attempt.cancelled && session.isConnected

    internal fun verify() {
        attempt.check()
        if (!connected) throw ConnectionFailure.Transport()
    }

    fun shell(directory: String = "", tmux: Boolean = false, cols: Int = 80, rows: Int = 24): Pty {
        require(
            directory.isBlank() ||
                (directory.startsWith('/') && directory.none { it.isISOControl() })
        )
        val prefix = if (directory.isBlank()) "" else "cd " + shellQuote(directory) + " && "
        val command =
            when {
                tmux -> prefix + "exec tmux new-session -A -s vpsdeck"
                prefix.isNotEmpty() -> prefix + "exec \"\$SHELL\" -il"
                else -> null
            }
        return pty(command, cols, rows)
    }

    internal fun pty(command: String?, cols: Int, rows: Int): Pty {
        verify()
        val channel: Channel
        val resize: (Int, Int) -> Unit
        if (command == null) {
            val shell = session.openChannel("shell") as ChannelShell
            shell.setPty(true)
            shell.setPtyType("xterm-256color", cols, rows, 0, 0)
            resize = { w, h -> shell.setPtySize(w, h, 0, 0) }
            channel = shell
        } else {
            val exec = session.openChannel("exec") as ChannelExec
            exec.setPty(true)
            exec.setPtyType("xterm-256color", cols, rows, 0, 0)
            exec.setCommand(command)
            resize = { w, h -> exec.setPtySize(w, h, 0, 0) }
            channel = exec
        }
        try {
            val input = channel.inputStream
            val output = channel.outputStream
            channel.connect(10000)
            verify()
            return Pty(this, channel, input, output, resize)
        } catch (e: Exception) {
            channel.disconnect()
            throw ConnectionFailure.Transport()
        }
    }

    override fun close() {
        attempt.close()
        runCatching { session.disconnect() }
    }
}

class Pty
internal constructor(
    private val link: Link,
    private val channel: Channel,
    val input: InputStream,
    private val output: OutputStream,
    private val window: (Int, Int) -> Unit,
) : Closeable {
    val connected: Boolean
        get() = link.connected && !channel.isClosed

    @Synchronized
    fun send(bytes: ByteArray) {
        link.verify()
        output.write(bytes)
        output.flush()
    }

    @Synchronized
    fun resize(cols: Int, rows: Int) {
        link.verify()
        window(cols.coerceIn(2, 512), rows.coerceIn(1, 256))
    }

    override fun close() {
        runCatching { channel.disconnect() }
    }
}
