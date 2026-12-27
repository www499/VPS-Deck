package dev.vpsdeck.core

import java.util.concurrent.atomic.AtomicLong
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class SessionTest {
    @Test
    fun authEncryption() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val msg = "测试数据".toByteArray()
        val blob = Aead.seal(key, msg, "data")
        assertFalse(blob.contentEquals(Aead.seal(key, msg, "data")))
        assertArrayEquals(msg, Aead.open(key, blob, "data"))
        assertThrows(AEADBadTagException::class.java) { Aead.open(key, blob, "other") }
        blob[15] = (blob[15].toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { Aead.open(key, blob, "data") }
    }

    @Test
    fun lifecycleRevocation() {
        val network = AtomicLong(4)
        val gate = ProxyGate { network.get() }
        val pending = gate.begin()
        val other = gate.begin()
        network.incrementAndGet()
        assertThrows(ConnectionFailure.Network::class.java) { pending.check() }
        gate.invalidate()
        assertThrows(ConnectionFailure.Network::class.java) { other.check() }
        gate.begin().use { it.check() }
        assertEquals(0, gate.count())
    }

    @Test
    fun softKeyboard() {
        assertEquals("\u0003", Keys.modify("c", true, false))
        assertEquals("\u001bx", Keys.modify("x", false, true))
        assertEquals("\u001b[1;5A", Keys.modify("\u001b[A", true, false))
        assertEquals("中文", Keys.modify("中文", false, false))
        assertEquals("\u0000", Keys.modify(" ", true, false))
    }

    @Test
    fun transcriptStress() {
        val t = Transcript(4096)
        val bytes = ByteArray(777) { (it % 127).toByte() }
        repeat(10000) { t.append(bytes) }
        val last = t.read(0)
        assertEquals(4096, last.bytes.size)
        assertTrue(last.gap)
        assertEquals(7770000L, last.next)
        assertArrayEquals(bytes, last.bytes.takeLast(bytes.size).toByteArray())
    }
}
