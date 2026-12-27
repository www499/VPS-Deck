package dev.vpsdeck.core

import com.jcraft.jsch.ChannelExec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

internal class Capture(private val limit: Int) : OutputStream() {
    private val bytes = ByteArrayOutputStream()
    var truncated = false
        private set

    @Synchronized
    override fun write(b: Int) {
        if (bytes.size() < limit) bytes.write(b) else truncated = true
    }

    @Synchronized
    override fun write(b: ByteArray, off: Int, len: Int) {
        val count = minOf(limit - bytes.size(), len)
        bytes.write(b, off, count)
        if (count < len) truncated = true
    }

    @Synchronized fun text() = bytes.toString("UTF-8")
}

internal class Output(val code: Int, val text: String, val errors: String, val truncated: Boolean)

/** Bounded non-PTY channels for explicit read-only probes and separately confirmed controls. */
internal fun Link.execute(
    command: String,
    timeoutMs: Int = 12000,
    limit: Int = 256 * 1024,
): Output {
    verify()
    val channel = session.openChannel("exec") as ChannelExec
    val stdout = Capture(limit)
    val stderr = Capture(16384)
    val due = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
    try {
        channel.setCommand(command)
        channel.setOutputStream(stdout)
        channel.setErrStream(stderr)
        channel.connect(minOf(8000, timeoutMs))
        while (!channel.isClosed) {
            verify()
            if (System.nanoTime() >= due) throw IOException("Operation timeout")
            Thread.sleep(40)
        }
        verify()
        return Output(
            channel.exitStatus,
            stdout.text(),
            stderr.text(),
            stdout.truncated || stderr.truncated,
        )
    } finally {
        channel.disconnect()
    }
}
