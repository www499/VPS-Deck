package dev.vpsdeck

import dev.vpsdeck.core.*
import dev.vpsdeck.store.*
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class VaultTest {
    @Test
    fun roundTrip() {
        val route =
            Route(name = "测试入口", user = "temp", password = java.util.UUID.randomUUID().toString())
        val server =
            Server(
                name = "临时",
                host = "::1",
                routeId = route.id,
                user = "temp",
                secret = java.util.UUID.randomUUID().toString(),
                directory = "/home/test",
                notes = "中文 🔐",
                favorite = true,
                auto = true,
                tmux = true,
            )
        val data = Catalog(listOf(server), listOf(route), listOf(Shortcut("时间", "date")))
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val blob = Aead.seal(key, data.encode(), "catalog")
        assertFalse(String(blob).contains(route.password))
        assertFalse(String(blob).contains(server.secret))
        assertEquals(data, Catalog.decode(Aead.open(key, blob, "catalog")))
        assertThrows(AEADBadTagException::class.java) {
            Aead.open(KeyGenerator.getInstance("AES").generateKey(), blob, "catalog")
        }
    }

    @Test
    fun lockedSessionRejectsWrites() {
        val fake =
            object : VaultDao {
                override fun current(): EncryptedCatalog? = null

                override fun save(value: EncryptedCatalog) {
                    error("locked write")
                }

                override fun erase() {}
            }
        val raw = KeyGenerator.getInstance("AES").generateKey().encoded
        val session = VaultSession(fake, ByteArray(0), raw)
        session.close()
        assertTrue(raw.all { it == 0.toByte() })
        assertThrows(IllegalStateException::class.java) { session.save(Catalog()) }
    }
}
