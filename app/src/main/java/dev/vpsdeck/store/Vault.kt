package dev.vpsdeck.store

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import dev.vpsdeck.core.*
import java.io.Closeable
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "sealed_catalog")
class EncryptedCatalog(@PrimaryKey val id: Int, val wrapped: ByteArray, val data: ByteArray)

@Dao
interface VaultDao {
    @Query("SELECT * FROM sealed_catalog WHERE id = 1") fun current(): EncryptedCatalog?

    @Insert(onConflict = OnConflictStrategy.REPLACE) fun save(value: EncryptedCatalog)

    @Query("DELETE FROM sealed_catalog") fun erase()
}

@Database(entities = [EncryptedCatalog::class], version = 1)
abstract class VaultDb : RoomDatabase() {
    abstract fun dao(): VaultDao
}

data class Shortcut(val title: String, val command: String) {
    override fun toString() = "Shortcut"
}

data class Catalog(
    val servers: List<Server> = emptyList(),
    val routes: List<Route> = emptyList(),
    val shortcuts: List<Shortcut> = emptyList(),
) {
    fun encode(): ByteArray =
        JSONObject()
            .apply {
                put("version", 1)
                put(
                    "servers",
                    JSONArray(
                        servers.map { s ->
                            JSONObject().apply {
                                put("id", s.id)
                                put("name", s.name)
                                put("host", s.host)
                                put("port", s.port)
                                put("user", s.user)
                                put("route", s.routeId)
                                put("auth", s.auth.name)
                                put("secret", s.secret)
                                put("phrase", s.passphrase)
                                put("pin", s.fingerprint)
                                put("group", s.group)
                                put("notes", s.notes)
                                put("dir", s.directory)
                                put("fav", s.favorite)
                                put("auto", s.auto)
                                put("tmux", s.tmux)
                                put("retry", s.reconnect)
                                put("panel", s.panelEnabled)
                                put("panelTls", s.panelHttps)
                                put("panelHost", s.panelHost)
                                put("panelPort", s.panelPort)
                                put("panelPath", s.panelPath)
                                put("panelPin", s.panelCertPin)
                            }
                        }
                    ),
                )
                put(
                    "routes",
                    JSONArray(
                        routes.map { r ->
                            JSONObject().apply {
                                put("id", r.id)
                                put("name", r.name)
                                put("mode", r.mode.name)
                                put("ip", r.address)
                                put("port", r.port)
                                put("user", r.user)
                                put("password", r.password)
                            }
                        }
                    ),
                )
                put(
                    "shortcuts",
                    JSONArray(shortcuts.map { JSONArray().put(it.title).put(it.command) }),
                )
            }
            .toString()
            .toByteArray()

    companion object {
        fun decode(plain: ByteArray): Catalog {
            val data = JSONObject(String(plain, Charsets.UTF_8))
            require(data.getInt("version") == 1)
            val servers = data.getJSONArray("servers")
            val routes = data.getJSONArray("routes")
            val commands = data.getJSONArray("shortcuts")
            return Catalog(
                List(servers.length()) {
                    with(servers.getJSONObject(it)) {
                        Server(
                            getString("id"),
                            getString("name"),
                            getString("host"),
                            getInt("port"),
                            getString("user"),
                            getString("route"),
                            Auth.valueOf(getString("auth")),
                            getString("secret"),
                            getString("phrase"),
                            getString("pin"),
                            getString("group"),
                            getString("notes"),
                            getString("dir"),
                            getBoolean("fav"),
                            getBoolean("auto"),
                            getBoolean("tmux"),
                            getBoolean("retry"),
                            panelEnabled = optBoolean("panel", false),
                            panelHttps = optBoolean("panelTls", false),
                            panelHost = optString("panelHost", ""),
                            panelPort = optInt("panelPort", 2095),
                            panelPath = optString("panelPath", "/app/"),
                            panelCertPin = optString("panelPin", ""),
                        )
                    }
                },
                List(routes.length()) {
                    with(routes.getJSONObject(it)) {
                        Route(
                            getString("id"),
                            getString("name"),
                            Mode.valueOf(getString("mode")),
                            getString("ip"),
                            getInt("port"),
                            getString("user"),
                            getString("password"),
                        )
                    }
                },
                List(commands.length()) {
                    with(commands.getJSONArray(it)) { Shortcut(getString(0), getString(1)) }
                },
            )
        }
    }
}

private const val ALIAS = "deck.master.v1"
private const val WRAP = "dev.vpsdeck:key:v1"
private const val DATA = "dev.vpsdeck:catalog:v1"

/** The unwrapped 256-bit catalog key exists only while the app is unlocked. */
class VaultSession
internal constructor(
    private val dao: VaultDao,
    private val wrapped: ByteArray,
    private val raw: ByteArray,
) : Closeable {
    private var closed = false

    @Synchronized
    private fun key(): SecretKey {
        check(!closed)
        return SecretKeySpec(raw, "AES")
    }

    fun load(blob: ByteArray): Catalog {
        val data = Aead.open(key(), blob, DATA)
        return try {
            Catalog.decode(data)
        } finally {
            data.fill(0)
        }
    }

    fun save(catalog: Catalog) {
        val bytes = catalog.encode()
        try {
            dao.save(EncryptedCatalog(1, wrapped, Aead.seal(key(), bytes, DATA)))
        } finally {
            bytes.fill(0)
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        raw.fill(0)
    }
}

class Vault(context: Context) {
    private val db = Room.databaseBuilder(context, VaultDb::class.java, "vault.db").build()

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun master(create: Boolean): SecretKey {
        val found = store().getKey(ALIAS, null) as SecretKey?
        if (found != null) return found
        check(create)
        val spec =
            KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= 30) {
            spec.setUserAuthenticationParameters(
                60,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION") spec.setUserAuthenticationValidityDurationSeconds(60)
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec.build())
            generateKey()
        }
    }

    @Synchronized
    fun unlock(): Pair<VaultSession, Catalog> {
        val dao = db.dao()
        val existing = dao.current()
        val master = master(existing == null)
        val raw =
            existing?.let { Aead.open(master, it.wrapped, WRAP) }
                ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
        try {
            val wrapped = existing?.wrapped ?: Aead.seal(master, raw, WRAP)
            val session = VaultSession(dao, wrapped, raw)
            val data =
                existing?.let { session.load(it.data) } ?: Catalog().also { session.save(it) }
            return session to data
        } catch (e: Exception) {
            raw.fill(0)
            throw e
        }
    }

    @Synchronized
    fun erase() {
        store().deleteEntry(ALIAS)
        db.dao().erase()
    }
}
