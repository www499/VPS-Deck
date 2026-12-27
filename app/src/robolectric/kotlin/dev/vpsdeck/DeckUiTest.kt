package dev.vpsdeck

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import dev.vpsdeck.core.*
import dev.vpsdeck.store.Catalog
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [29, 36], qualifiers = "zh-rCN-w412dp-h892dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class DeckUiTest {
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

    /**
     * Inject non-secret presentation state only in the test JVM. No test hook exists in the app.
     */
    private fun fixture(value: Catalog): DeckVm {
        val vm = ViewModelProvider(compose.activity)[DeckVm::class.java]
        compose.runOnIdle {
            val field =
                DeckVm::class.java.getDeclaredField("catalog\$delegate").apply {
                    isAccessible = true
                }
            @Suppress("UNCHECKED_CAST")
            (field.get(vm) as MutableState<Catalog?>).value = value
        }
        return vm
    }

    @Test
    fun launchAndEdit() {
        assertTrue(
            compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        )
        compose.onNodeWithText("验证身份并解锁").assertIsDisplayed()
        capture("lock")
        fixture(Catalog())
        compose.onNodeWithText("先配置代理").assertIsDisplayed()
        capture("setup")
        compose.onNodeWithText("配置 SOCKS5 或 HTTP 代理").performClick()
        compose.onNodeWithText("HTTP CONNECT").performClick()
        compose.onNodeWithText("代理 IP").assertExists()
        capture("proxy")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("终端").performClick()
        compose.onNodeWithText("尚无会话").assertExists()
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("开源组件和许可证").performScrollTo().performClick()
        compose.onNodeWithText("xterm.js").performClick()
        compose.onNodeWithText("返回").performClick()
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithContentDescription("立即锁定").performClick()
        compose.onNodeWithText("验证身份并解锁").assertExists()
    }

    @Test
    fun listAndLock() {
        val route = Route()
        val s =
            Server(
                name = "测试主机",
                host = "server.invalid",
                routeId = route.id,
                user = "tester",
                favorite = true,
                group = "测试",
            )
        val vm = fixture(Catalog(listOf(s), listOf(route)))
        compose.onNodeWithText("测试主机").assertIsDisplayed()
        capture("servers")
        compose.onNodeWithContentDescription("服务器操作").performClick()
        compose.onNodeWithText("编辑配置").performClick()
        compose.onNodeWithText("显示名称").assertExists()
        capture("edit")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("文件").performClick()
        compose.onNodeWithText("需要已连接的 SSH 会话").assertExists()
        compose.onNodeWithText("监控").performClick()
        compose.onNodeWithText("需要已连接的 SSH 会话").assertExists()
        compose.runOnIdle {
            vm.background()
            vm.resume()
            assertNotNull(vm.catalog)
            vm.lock()
            assertNull(vm.catalog)
            assertTrue(vm.tabs.isEmpty())
        }
        compose.onNodeWithText("验证身份并解锁").assertExists()
    }

    @Test
    fun chineseCompositionAndKeys() {
        compose.runOnIdle {
            val app = compose.activity
            val input = mutableListOf<String>()
            val tab = Terminal(ProxyGate { null }, Server(), null)
            val terminal = dev.vpsdeck.terminal.TerminalView(app, tab)
            terminal.onInput = { input += it }
            val pastes = mutableListOf<String>()
            terminal.onPasteRequest = { pastes += it }
            val editor = android.view.inputmethod.EditorInfo()
            val ime = terminal.onCreateInputConnection(editor)
            ime.setComposingText("zhong", 1)
            ime.setComposingText("zhongwen", 1)
            assertTrue(input.isEmpty())
            ime.commitText("中文", 1)
            ime.setComposingText("🌏", 1)
            ime.deleteSurroundingTextInCodePoints(1, 0)
            ime.commitText("first\nsecond", 1)
            assertEquals(listOf("first\nsecond"), pastes)
            ime.finishComposingText()
            ime.deleteSurroundingText(1, 0)
            ime.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
            ime.sendKeyEvent(
                android.view.KeyEvent(
                    0,
                    0,
                    android.view.KeyEvent.ACTION_DOWN,
                    android.view.KeyEvent.KEYCODE_C,
                    0,
                    android.view.KeyEvent.META_CTRL_ON,
                )
            )
            assertEquals(listOf("中文", "\u007f", "\r", "\u0003"), input)
            assertTrue(terminal.settings.blockNetworkLoads)
            assertFalse(terminal.settings.allowFileAccess)
            assertFalse(terminal.settings.allowContentAccess)
            terminal.release()
            tab.close()
        }
    }

    @Test
    fun expiryOnResume() {
        val vm = fixture(Catalog())
        compose.runOnIdle {
            vm.background()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(301))
            vm.resume()
            assertNull(vm.catalog)
        }
        compose.onNodeWithText("验证身份并解锁").assertIsDisplayed()
    }

    @Test
    fun networkRevocationAndVpnTransport() {
        val app = compose.activity.application as DeckApp
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(cm)
        val callback =
            shadow.networkCallbacks.single { it.javaClass.name.startsWith("dev.vpsdeck.DeckApp") }
        val active = requireNotNull(cm.activeNetwork)
        val vpn = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        org.robolectric.Shadows.shadowOf(vpn)
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN)
        shadow.setNetworkCapabilities(active, vpn)
        callback.onAvailable(active)
        callback.onCapabilitiesChanged(active, vpn)
        assertThrows(IllegalArgumentException::class.java) { Route(mode = Mode.VPN).validate() }
        val before = app.gate.begin()
        callback.onBlockedStatusChanged(active, true)
        assertTrue(before.cancelled)
        assertThrows(ConnectionFailure.Network::class.java) { app.gate.begin() }
        callback.onBlockedStatusChanged(active, false)
        val pending = app.gate.begin()
        callback.onLost(active)
        assertTrue(pending.cancelled)
        assertThrows(ConnectionFailure.Network::class.java) { app.gate.begin() }
        assertEquals(0, app.gate.count())
    }
}
