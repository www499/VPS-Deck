package dev.vpsdeck

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import dev.vpsdeck.core.*
import dev.vpsdeck.store.*
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities

@Config(sdk = [29, 36], qualifiers = "zh-rCN-w412dp-h892dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class DeckLiveTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val root = compose.activity.window.decorView
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also {
                root.draw(Canvas(it))
            }
        }
        val dir = File(System.getProperty("deck.shots")!!)
        dir.mkdirs()
        File(dir, "$name-${Build.VERSION.SDK_INT}.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test
    fun verifiedConnectionAndFiles() {
        val dir = File(requireNotNull(System.getProperty("deck.lab")))
        fun value(name: String) = File(dir, name).readText()
        val app = compose.activity.application as DeckApp
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val network = requireNotNull(cm.activeNetwork)
        val callback =
            shadowOf(cm).networkCallbacks.single {
                it.javaClass.name.startsWith("dev.vpsdeck.DeckApp")
            }
        val wifi = ShadowNetworkCapabilities.newInstance()
        shadowOf(wifi).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(cm).setNetworkCapabilities(network, wifi)
        callback.onAvailable(network)
        callback.onCapabilitiesChanged(network, wifi)
        val db = Room.inMemoryDatabaseBuilder(app, VaultDb::class.java).build()
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val session = VaultSession(db.dao(), ByteArray(0), raw)
        val entry =
            Route(
                name = "本机测试代理",
                port = value("port").toInt(),
                user = "deck",
                password = value("auth"),
            )
        val s =
            Server(
                name = "隔离测试环境",
                host = "deck.invalid",
                port = 2222,
                user = "deck",
                routeId = entry.id,
                auth = Auth.KEY,
                secret = value("ed"),
                passphrase = value("phrase"),
            )
        val vm = ViewModelProvider(compose.activity)[DeckVm::class.java]
        fun awaitState(timeout: Long, ok: () -> Boolean) {
            val until = System.nanoTime() + timeout * 1000000
            do {
                shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(80))
                compose.waitForIdle()
                if (ok()) return
                Thread.sleep(25)
            } while (System.nanoTime() < until)
            fail(
                "busy=" +
                    vm.busy +
                    " phase=" +
                    vm.selected?.status?.value?.phase +
                    " locked=" +
                    (vm.catalog == null) +
                    " page=" +
                    vm.page +
                    " metrics=" +
                    vm.metrics.size
            )
        }
        try {
            runBlocking(Dispatchers.IO) {
                session.save(Catalog())
                assertEquals(Catalog(), session.load(requireNotNull(db.dao().current()).data))
            }
            app.gate.begin().use { it.check() }
            // Configure the encrypted document session only in the test process; biometric hardware
            // is not emulated.
            compose.runOnIdle {
                DeckVm::class
                    .java
                    .getDeclaredField("session")
                    .apply { isAccessible = true }
                    .set(vm, session)
                val state =
                    DeckVm::class.java.getDeclaredField("catalog\$delegate").apply {
                        isAccessible = true
                    }
                @Suppress("UNCHECKED_CAST")
                (state.get(vm) as MutableState<Catalog?>).value = Catalog()
                vm.saveRoute(entry)
            }
            awaitState(15000) { vm.catalog?.routes?.size == 1 }
            val second =
                s.copy(id = java.util.UUID.randomUUID().toString(), name = "第二个测试条目", auto = true)
            compose.runOnIdle { vm.saveServer(second) }
            awaitState(15000) { vm.catalog?.servers?.size == 1 }
            compose.runOnIdle { vm.saveServer(s.copy(auto = true)) }
            awaitState(15000) { vm.catalog?.servers?.size == 2 }
            assertEquals(s.id, vm.catalog!!.servers.single { it.auto }.id)
            compose.runOnIdle { vm.deleteRoute(entry) }
            assertEquals(1, vm.catalog!!.routes.size)
            val updated = vm.catalog!!.servers.first { it.id == second.id }.copy(notes = "编辑后")
            compose.runOnIdle { vm.saveServer(updated) }
            awaitState(10000) { updated in vm.catalog!!.servers }
            compose.runOnIdle { vm.favorite(updated) }
            awaitState(10000) { vm.catalog!!.servers.any { it.favorite } }
            compose.runOnIdle {
                vm.deleteServer(vm.catalog!!.servers.single { it.id == second.id })
            }
            awaitState(10000) {
                vm.catalog!!.servers.size == 1 && vm.catalog!!.servers.single().id == s.id
            }
            compose.onNodeWithText(s.name).performClick()
            awaitState(20000) { vm.selected?.trust?.value != null }
            assertEquals(value("pin"), vm.selected!!.trust.value!!.observed)
            compose.onNodeWithText("已核对，信任并重连").performClick()
            awaitState(25000) { vm.selected?.connection?.value != null }
            val link = requireNotNull(vm.selected?.connection?.value)
            assertTrue(link.connected)
            assertEquals(value("pin"), vm.catalog!!.servers.first().fingerprint)
            runBlocking(Dispatchers.IO) {
                val sealed = requireNotNull(db.dao().current())
                assertFalse(String(sealed.data).contains("deck.invalid"))
                assertEquals(value("pin"), session.load(sealed.data).servers.first().fingerprint)
                link.files {
                    val path = Paths.child(home, "回归测试-" + Build.VERSION.SDK_INT + ".txt")
                    val text = "隔离环境".toByteArray()
                    upload(path, text.inputStream(), text.size.toLong())
                }
            }
            compose.onNodeWithText("文件").performClick()
            val name = "回归测试-" + Build.VERSION.SDK_INT + ".txt"
            awaitState(10000) {
                compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
            }
            capture("files")
            compose.onNodeWithContentDescription("搜索当前目录").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("回归测试")
            compose.onNodeWithText("含子目录").performClick()
            compose.onNodeWithText("搜索").performClick()
            awaitState(10000) {
                compose.onAllNodesWithText("退出搜索").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(name).assertExists()
            compose.onNodeWithText("退出搜索").performClick()
            compose.onNodeWithText(name).performClick()
            awaitState(10000) {
                compose.onAllNodesWithText("保存前备份").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("隔离环境").assertExists()
            compose.onNode(hasSetTextAction()).performTextInput("编辑")
            awaitState(5000) { vm.fileNavigationBlock != null }
            compose.onNodeWithText("监控").performClick()
            compose.runOnIdle { assertEquals(Page.FILES, vm.page) }
            compose.onNodeWithContentDescription("返回目录").performClick()
            compose.onNodeWithText("放弃").performClick()
            awaitState(5000) { vm.fileNavigationBlock == null }
            compose.onNodeWithText("监控").performClick()
            awaitState(15000) { (vm.metrics[s.id]?.size ?: 0) >= 2 }
            compose.onNodeWithText("CPU").assertExists()
            capture("metrics")
            compose.onNodeWithText("服务器").performClick()
            compose.onNodeWithText("SSH 已连接").assertIsDisplayed()
            capture("connected")
            compose.runOnIdle {
                vm.background()
                vm.resume()
            }
            assertTrue(link.connected)
            compose.onNodeWithContentDescription("服务器操作").performClick()
            compose.onNodeWithText("测试 SSH 连接").performClick()
            awaitState(20000) { vm.tests[s.id]?.phase == Phase.CLOSED && vm.testing == null }
            assertTrue(link.connected)
            val cell = ShadowNetworkCapabilities.newInstance()
            shadowOf(cell).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            shadowOf(cm).setNetworkCapabilities(network, cell)
            callback.onCapabilitiesChanged(network, cell)
            assertFalse(link.connected)
            awaitState(25000) {
                vm.selected?.connection?.value?.let { it !== link && it.connected } == true
            }
            val fresh = vm.selected!!.connection.value!!
            val stale = "stale".toByteArray()
            assertFalse(vm.selected!!.sendFrom(link, stale))
            assertTrue(stale.all { it == 0.toByte() })
            assertTrue(fresh.connected)
            compose.onNodeWithContentDescription("立即锁定").performClick()
            awaitState(5000) { !fresh.connected }
            assertTrue(raw.all { it == 0.toByte() })
            assertEquals(0, app.gate.count())
        } finally {
            compose.runOnIdle { vm.lock() }
            session.close()
            db.close()
        }
    }
}
