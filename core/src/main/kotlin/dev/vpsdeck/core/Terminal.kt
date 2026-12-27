package dev.vpsdeck.core

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Byte offsets survive a WebView being detached. Avoid decoding across split UTF-8 or ESC
 * sequences.
 */
class Transcript(private val capacity: Int = 512 * 1024) {
    private val buffer = ByteArray(capacity)
    private val written = MutableStateFlow(0L)
    private var floor = 0L
    val offset: StateFlow<Long> = written.asStateFlow()
    @Volatile var renderedUntil: Long = 0L

    data class Part(val bytes: ByteArray, val next: Long, val gap: Boolean)

    @Synchronized
    fun append(bytes: ByteArray, length: Int = bytes.size) {
        require(length in 0..bytes.size)
        val end = written.value + length
        val count = minOf(capacity, length)
        val start = ((end - count) % capacity).toInt()
        val first = minOf(capacity - start, count)
        bytes.copyInto(buffer, start, length - count, length - count + first)
        bytes.copyInto(buffer, 0, length - count + first, length)
        floor = maxOf(floor, end - capacity)
        written.value = end
    }

    @Synchronized
    fun read(position: Long, max: Int = 32768): Part {
        val start = position.coerceIn(floor, written.value)
        val count = minOf(max.toLong(), written.value - start).toInt()
        val bytes = ByteArray(count)
        val idx = (start % capacity).toInt()
        val first = minOf(capacity - idx, count)
        buffer.copyInto(bytes, 0, idx, idx + first)
        buffer.copyInto(bytes, first, 0, count - first)
        return Part(bytes, start + count, start != position)
    }

    @Synchronized
    fun erase() {
        buffer.fill(0)
        floor = written.value
    }
}

/**
 * One live PTY. Input is bound to a single channel generation and is never replayed on reconnect.
 */
class Terminal(
    private val gate: ProxyGate,
    private val server: Server,
    private val route: Route?,
    private val timeoutMs: Int = 12000,
    private val retryMs: Long = 1500,
    val parent: Link? = null,
    val caption: String? = null,
    private val openPty: (Link, Int, Int) -> Pty = { link, w, h ->
        link.shell(server.directory, server.tmux, w, h)
    },
) : Closeable {
    val serverId = server.id
    val id = java.util.UUID.randomUUID().toString()
    val transcript = Transcript()
    private val state = MutableStateFlow(ConnectionState())
    val status = state.asStateFlow()
    private val challenge = MutableStateFlow<ConnectionFailure.Trust?>(null)
    val trust = challenge.asStateFlow()
    private val live = MutableStateFlow<Link?>(null)
    val connection = live.asStateFlow()
    private val closed = AtomicBoolean()
    private val started = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var activePty: Pty? = null
    @Volatile private var pending: ProxyGate.Attempt? = null
    @Volatile private var dimensions = 80 to 24

    private sealed interface Event {
        class Input(val bytes: ByteArray) : Event

        class Size(val w: Int, val h: Int) : Event
    }

    @Volatile private var queue: Channel<Event>? = null

    fun start() {
        if (started.compareAndSet(false, true)) scope.launch { loop() }
    }

    fun send(text: String): Boolean = sendBytes(text.toByteArray())

    fun sendBytes(bytes: ByteArray): Boolean = sendFrom(live.value, bytes)

    /** A delayed IME/WebView callback must never reach a replacement shell. */
    fun sendFrom(origin: Link?, bytes: ByteArray): Boolean {
        val channel = queue
        if (
            origin == null ||
                origin !== live.value ||
                closed.get() ||
                !origin.connected ||
                channel == null ||
                bytes.size > 262144 ||
                !channel.trySend(Event.Input(bytes)).isSuccess
        ) {
            bytes.fill(0)
            return false
        }
        return true
    }

    fun resize(cols: Int, rows: Int) {
        val size = cols.coerceIn(2, 512) to rows.coerceIn(1, 256)
        dimensions = size
        queue?.trySend(Event.Size(size.first, size.second))
    }

    private suspend fun loop() {
        var previous = false
        var failures = 0
        while (currentCoroutineContext().isActive && !closed.get()) {
            var retry = false
            var link: Link? = null
            var pty: Pty? = null
            try {
                if (parent == null) {
                    val ticket = gate.begin()
                    pending = ticket
                    if (closed.get()) {
                        ticket.close()
                        return
                    }
                    link =
                        Ssh.connect(ticket, server, route, timeoutMs) {
                            if (!closed.get() && it.phase != Phase.ONLINE) state.value = it
                        }
                } else {
                    link = parent
                    state.value = ConnectionState(Phase.TUNNEL, "正在打开容器终端")
                }
                link.verify()
                val (w, h) = dimensions
                pty = openPty(link, w, h)
                activePty = pty
                if (closed.get()) return
                link.verify()
                if (previous) transcript.append("\u001bc".toByteArray())
                previous = true
                failures = 0
                val events =
                    Channel<Event>(
                        128,
                        onUndeliveredElement = { if (it is Event.Input) it.bytes.fill(0) },
                    )
                queue = events
                live.value = link
                state.value = ConnectionState(Phase.ONLINE, latency = link.latency)
                resize(dimensions.first, dimensions.second)
                val writing = scope.launch {
                    try {
                        for (event in events) {
                            when (event) {
                                is Event.Input ->
                                    try {
                                        pty.send(event.bytes)
                                    } finally {
                                        event.bytes.fill(0)
                                    }
                                is Event.Size -> pty.resize(event.w, event.h)
                            }
                        }
                    } catch (_: Exception) {
                        if (parent == null) link.attempt.close() else pty.close()
                    }
                }
                val buf = ByteArray(16384)
                try {
                    while (!closed.get()) {
                        val n = pty.input.read(buf)
                        if (n < 0) break
                        if (n > 0 && !closed.get()) transcript.append(buf, n)
                    }
                } finally {
                    buf.fill(0)
                    queue = null
                    events.cancel()
                    writing.cancel()
                }
                // Normal logout from a live SSH connection should not start a new shell.
                retry = !link.connected
                state.value = ConnectionState(Phase.OFFLINE, if (retry) "连接中断" else "终端已退出")
            } catch (e: ConnectionFailure.Trust) {
                state.value = ConnectionState(Phase.BLOCKED, e.message.orEmpty())
                challenge.value = e
            } catch (e: ConnectionFailure) {
                val phase =
                    when (e) {
                        is ConnectionFailure.Network,
                        is ConnectionFailure.Transport -> Phase.OFFLINE
                        is ConnectionFailure.Proxy -> Phase.PROXY_ERROR
                        else -> Phase.BLOCKED
                    }
                state.value = ConnectionState(phase, e.message.orEmpty())
                retry =
                    phase == Phase.OFFLINE ||
                        (phase == Phase.PROXY_ERROR && !e.message.orEmpty().contains("认证"))
            } catch (_: Exception) {
                state.value = ConnectionState(Phase.OFFLINE, "会话中断")
                retry = true
            } finally {
                live.value = null
                pending?.close()
                pty?.close()
                activePty = null
                if (parent == null) link?.close()
                pending = null
                if (closed.get()) transcript.erase()
            }
            if (
                parent != null ||
                    closed.get() ||
                    !retry ||
                    !server.reconnect ||
                    !previous ||
                    ++failures > 6
            )
                break
            val wait = minOf(30000L, retryMs * (1 shl (failures - 1)))
            state.value = ConnectionState(Phase.RETRY, state.value.note + " · 第 $failures 次重试")
            delay(wait)
        }
    }

    override fun close() {
        closed.set(true)
        queue?.cancel()
        pending?.close()
        if (parent != null)
            activePty?.let { channel ->
                java.util.concurrent.ForkJoinPool.commonPool().execute { channel.close() }
            }
        live.value = null
        scope.cancel()
        transcript.erase()
        state.value = ConnectionState()
        challenge.value = null
    }
}
