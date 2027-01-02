package dev.vpsdeck

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import dev.vpsdeck.core.*
import dev.vpsdeck.store.Catalog
import dev.vpsdeck.store.EncryptedCatalog
import dev.vpsdeck.store.VaultDao
import dev.vpsdeck.store.VaultSession
import dev.vpsdeck.terminal.PanelView
import dev.vpsdeck.ui.DeckThemeId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Robolectric has WebView and WebStorage shadows, but no ServiceWorkerController provider.
@org.robolectric.annotation.Implements(android.webkit.ServiceWorkerController::class)
class WorkerControllerShadow {
    companion object {
        private val settings = object : android.webkit.ServiceWorkerWebSettings() {
            private var networkBlocked = false
            private var files = true
            private var content = true
            override fun getAllowContentAccess() = content
            override fun setAllowContentAccess(value: Boolean) { content = value }
            override fun getAllowFileAccess() = files
            override fun setAllowFileAccess(value: Boolean) { files = value }
            override fun getBlockNetworkLoads() = networkBlocked
            override fun setBlockNetworkLoads(value: Boolean) { networkBlocked = value }
            override fun getCacheMode() = 0
            override fun setCacheMode(value: Int) = Unit
        }

        @JvmStatic
        @Suppress("DEPRECATION")
        @org.robolectric.annotation.Implementation
        fun getInstance(): android.webkit.ServiceWorkerController =
            object : android.webkit.ServiceWorkerController() {
                override fun getServiceWorkerWebSettings() = settings
                override fun setServiceWorkerClient(client: android.webkit.ServiceWorkerClient?) = Unit
            }
    }
}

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
    fun themeSwitching() {
        val vm = fixture(Catalog())
        val store = (compose.activity.application as DeckApp).options
        compose.onNodeWithText("设置").performClick()
        fun awaitSaved(theme: DeckThemeId, black: Boolean = false) {
            compose.waitUntil(5000) {
                // The DataStore edit resumes on the caller's dispatcher under Robolectric.
                shadowOf(Looper.getMainLooper()).idle()
                val saved = runBlocking { store.values.first() }
                saved.theme == theme.id && saved.black == black
            }
        }
        compose.onNodeWithText("外观与主题").assertIsDisplayed()
        compose.onNodeWithText("Tokyo Night").assertIsSelected()
        val themes = DeckThemeId.entries.drop(1) + DeckThemeId.TOKYO_NIGHT
        for (theme in themes) {
            compose.onNodeWithText(theme.title).performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(theme.id, vm.options.theme)
                val window = compose.activity.window
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                val light = theme == DeckThemeId.CATPPUCCIN_LATTE
                assertEquals(light, bars.isAppearanceLightStatusBars)
                assertEquals(light, bars.isAppearanceLightNavigationBars)
            }
            compose.onNodeWithText(theme.title).assertIsSelected()
            awaitSaved(theme)
            if (theme == DeckThemeId.CATPPUCCIN_LATTE) {
                compose.onNodeWithText("仅在深色主题下生效").performScrollTo().assertIsDisplayed()
            }
            capture("theme-" + theme.id)
            if (theme == DeckThemeId.CATPPUCCIN_LATTE) {
                compose.onNodeWithText("快捷命令").performScrollTo()
                compose.onNodeWithText("ops@deck", substring = true).assertIsDisplayed()
                capture("theme-terminal-latte")
            }
        }
        val oled = compose.onNodeWithText("OLED 纯黑")
        oled.performScrollTo().performClick().assertIsOn()
        awaitSaved(DeckThemeId.TOKYO_NIGHT, black = true)
        capture("theme-oled")
        compose.onNodeWithText("Catppuccin Latte").performScrollTo().performClick()
        oled.performScrollTo().assertIsOn()
        compose.onNodeWithText("仅在深色主题下生效").assertIsDisplayed()
        awaitSaved(DeckThemeId.CATPPUCCIN_LATTE, black = true)
        oled.performClick().assertIsOff()
        awaitSaved(DeckThemeId.CATPPUCCIN_LATTE)
        compose.onNodeWithText("Tokyo Night").performScrollTo().performClick()
        awaitSaved(DeckThemeId.TOKYO_NIGHT)
    }

    private fun panelRequest(address: String, mainFrame: Boolean = true) = object : WebResourceRequest {
        override fun getUrl() = android.net.Uri.parse(address)
        override fun isForMainFrame() = mainFrame
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private fun response(status: Int) =
        WebResourceResponse("text/html", "UTF-8", status, "Fixture", emptyMap(), null)

    private fun panelView() = (compose.activity.window.decorView as ViewGroup)
        .descendants.filterIsInstance<PanelView>().single()

    @Test
    @Config(shadows = [WorkerControllerShadow::class])
    fun panelHttpErrorBeforePageStarted() {
        val route = Route()
        val server = Server(name = "面板", host = "panel.invalid", routeId = route.id,
            panelEnabled = true, panelHttps = true)
        val vm = fixture(Catalog(listOf(server), listOf(route)))
        compose.runOnIdle { vm.openPanel(server) }
        fun awaitEntry() = compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.panelEntry != null
        }
        awaitEntry()
        val url = requireNotNull(vm.panelEntry).substringBefore("/_deck/") + "/app/"
        val request = panelRequest(url)
        compose.runOnIdle {
            val view = panelView()
            val client = view.webViewClient
            client.onReceivedHttpError(view, request, response(404))
            client.onPageStarted(view, url, null)
        }
        compose.onNodeWithText("服务端返回 HTTP 404").assertIsDisplayed()
        compose.onNodeWithText("代理已连通，请核对面板路径或主机").assertIsDisplayed()
        compose.runOnIdle {
            val view = panelView()
            view.webViewClient.onPageStarted(view, "${url}next", null)
        }
        compose.onNodeWithText("服务端返回 HTTP 404").assertDoesNotExist()
        compose.runOnIdle {
            val view = panelView()
            view.webViewClient.onReceivedHttpError(view, request, response(429))
        }
        compose.onNodeWithText("代理已连通，请核对面板配置").assertIsDisplayed()
        compose.runOnIdle { panelView().enter(requireNotNull(vm.panelEntry)) }
        compose.onNodeWithText("服务端返回 HTTP 429").assertDoesNotExist()
        compose.runOnIdle {
            val view = panelView()
            val local = response(502).apply { responseHeaders = mapOf(LOCAL_ERROR_HEADER to "1") }
            view.webViewClient.onReceivedHttpError(view, request, local)
        }
        compose.onNodeWithText("服务端返回 HTTP 502").assertDoesNotExist()
        compose.runOnIdle {
            val view = panelView()
            val denied = response(403).apply { responseHeaders = mapOf(LOCAL_ERROR_HEADER to "1") }
            view.webViewClient.onReceivedHttpError(view, request, denied)
        }
        assertEquals(PanelErrorKind.DEVICE, vm.panelError?.kind)
        compose.onNodeWithText("本机 WebView 异常").assertIsDisplayed()
        compose.onNodeWithText("本机回环请求被拒绝（403）").assertIsDisplayed()
        compose.onNodeWithText("重新连接").performClick()
        awaitEntry()
        compose.runOnIdle {
            // Robolectric does not make HTTP requests. Deliver the bridge's typed callback directly.
            val bridge = DeckVm::class.java.getDeclaredField("panelBridge")
                .apply { isAccessible = true }.get(vm) as PanelBridge
            @Suppress("UNCHECKED_CAST")
            val fail = PanelBridge::class.java.getDeclaredField("onError")
                .apply { isAccessible = true }.get(bridge) as (ConnectionFailure) -> Unit
            fail(ConnectionFailure.Tls("请核对面板协议"))
        }
        assertEquals(PanelErrorKind.TLS, vm.panelError?.kind)
        compose.onNodeWithText("HTTPS / TLS 握手失败").assertIsDisplayed()
        compose.onNodeWithText("请核对面板协议").assertIsDisplayed()
        compose.onNodeWithText("编辑配置").assertIsDisplayed()
        compose.onNodeWithText("重新连接").assertIsDisplayed()
        compose.runOnIdle { vm.closePanel() }
    }

    @Test
    @Config(shadows = [WorkerControllerShadow::class])
    fun panelIsolation() {
        compose.runOnIdle {
            val errors = mutableListOf<Int>()
            CookieManager.getInstance().setAcceptCookie(false)
            val view = PanelView(compose.activity, 12345, {}, {}, {}, httpError = { errors += it })
            assertTrue(CookieManager.getInstance().acceptCookie())
            assertFalse(CookieManager.getInstance().acceptThirdPartyCookies(view))
            assertFalse(view.settings.allowFileAccess)
            assertFalse(view.settings.allowContentAccess)
            assertTrue(android.webkit.ServiceWorkerController.getInstance().serviceWorkerWebSettings.blockNetworkLoads)
            val client = view.webViewClient
            val base = "http://127.0.0.1:12345/"
            for (address in listOf(
                "http://127.0.0.1:12346/", "http://localhost:12345/", "https://127.0.0.1:12345/",
                "http://user@127.0.0.1:12345/", "file:///tmp/test", "https://example.invalid/",
                "blob:http://127.0.0.1:12346/id", "blob:http://127.0.0.1:123450/id",
                "blob:https://example.invalid/id", "blob:null/id",
            )) {
                val external = panelRequest(address)
                assertTrue(client.shouldOverrideUrlLoading(view, external))
                assertEquals(403, client.shouldInterceptRequest(view, external)?.statusCode)
                assertEquals(403, client.shouldInterceptRequest(view, panelRequest(address, false))?.statusCode)
                client.onReceivedHttpError(view, external, response(403))
            }
            val resources = listOf("data:font/woff2;base64,AA==", "blob:${base}id")
            for (address in resources) {
                assertNull(client.shouldInterceptRequest(view, panelRequest(address, false)))
                assertEquals(403, client.shouldInterceptRequest(view, panelRequest(address))?.statusCode)
                assertTrue(client.shouldOverrideUrlLoading(view, panelRequest(address)))
            }
            val local = panelRequest("${base}app/")
            assertFalse(client.shouldOverrideUrlLoading(view, local))
            assertNull(client.shouldInterceptRequest(view, local))
            client.onReceivedHttpError(view, panelRequest("${base}app.js", false), response(404))
            client.onReceivedHttpError(view, local, response(200))
            client.onReceivedHttpError(view, local, response(401))
            client.onReceivedHttpError(view, local, response(404))
            assertEquals(listOf(401, 404), errors)
            view.enter(local.url.toString())
            view.release()
            assertNotNull(client.shouldInterceptRequest(view, local))
            for (address in resources)
                assertEquals(403, client.shouldInterceptRequest(view, panelRequest(address, false))?.statusCode)
            client.onReceivedHttpError(view, local, response(500))
            assertEquals(listOf(401, 404), errors)
        }
    }

    @Test
    fun terminalDocumentInterception() {
        compose.runOnIdle {
            val tab = Terminal(ProxyGate { null }, Server(), null)
            val view = dev.vpsdeck.terminal.TerminalView(compose.activity, tab)
            val client = view.webViewClient
            fun req(address: String, mainFrame: Boolean = true, method: String = "GET") =
                object : android.webkit.WebResourceRequest {
                    override fun getUrl() = android.net.Uri.parse(address)
                    override fun isForMainFrame() = mainFrame
                    override fun isRedirect() = false
                    override fun hasGesture() = false
                    override fun getMethod() = method
                    override fun getRequestHeaders() = emptyMap<String, String>()
                }
            val flag = dev.vpsdeck.terminal.TerminalView::class.java
                .getDeclaredField("allowInitialDocument")
                .apply { isAccessible = true }
                .get(view) as java.util.concurrent.atomic.AtomicBoolean
            flag.set(true)
            assertEquals(403, client.shouldInterceptRequest(view, req("https://example.invalid/"))?.statusCode)
            assertEquals(403, client.shouldInterceptRequest(view, req("data:text/html;charset=utf-8;base64,", mainFrame = false))?.statusCode)
            assertNull(client.shouldInterceptRequest(view, req("data:text/html;charset=utf-8;base64,")))
            assertEquals(403, client.shouldInterceptRequest(view, req("data:text/html;charset=utf-8;base64,"))?.statusCode)
            view.release()
            tab.close()
        }
    }

    @Test
    @Config(shadows = [WorkerControllerShadow::class])
    fun suiPanelFlow() {
        val route = Route()
        val server = Server(
            name = "东京开发机", host = "server.invalid", routeId = route.id,
            user = "tester", secret = "fixture", group = "开发",
        )
        val vm = fixture(Catalog(listOf(server), listOf(route)))
        val dao = object : VaultDao {
            override fun current(): EncryptedCatalog? = null
            override fun save(value: EncryptedCatalog) = Unit
            override fun erase() = Unit
        }
        compose.runOnIdle {
            DeckVm::class.java.getDeclaredField("session").apply {
                isAccessible = true
                set(vm, VaultSession(dao, ByteArray(0), ByteArray(32)))
            }
        }
        compose.onNodeWithContentDescription("服务器操作").performClick()
        compose.onNodeWithText("配置 S-UI 面板").performClick()
        compose.onNodeWithText("启用 S-UI 面板").performScrollTo().performClick()
        compose.onNodeWithText("HTTPS").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.onNodeWithText("HTTPS").assertIsSelected()
        compose.onNodeWithText("2095").assertExists()
        compose.onNodeWithText("/app/").assertExists()
        compose.onNodeWithText("TLS 证书指纹 · 可选").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("保存").performClick()
        compose.onAllNodesWithText("保存").onLast().performClick()
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.editor == null
        }
        assertTrue(vm.catalog!!.servers.single().panelHttps)
        compose.onNodeWithText("S-UI").assertIsDisplayed()
        capture("server-panel")
        compose.onNodeWithText("S-UI").performClick()
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.panelEntry != null || vm.panelError != null
        }
        compose.onNodeWithContentDescription("刷新面板").assertIsDisplayed()
        compose.onNodeWithText("https://server.invalid:2095/app/").assertIsDisplayed()
        compose.onNodeWithText("SOCKS5 · 本地代理").assertIsDisplayed()
        capture("panel")
        val original = requireNotNull(vm.panelEntry) { vm.panelError?.detail.orEmpty() }
        fun httpError(code: Int) = compose.runOnIdle {
            val view = panelView()
            val request = panelRequest(original.substringBefore("/_deck/") + "/app/")
            view.webViewClient.onReceivedHttpError(view, request, response(code))
            view.webChromeClient?.onProgressChanged(view, 100)
        }
        httpError(401)
        compose.onNodeWithText("服务端返回 HTTP 401").assertDoesNotExist()
        httpError(403)
        compose.onNodeWithText("服务端返回 HTTP 403").assertIsDisplayed()
        compose.onNodeWithText("代理已连通，面板拒绝访问").assertIsDisplayed()
        httpError(404)
        compose.onNodeWithText("服务端返回 HTTP 404").assertIsDisplayed()
        compose.onNodeWithText("代理已连通，请核对面板路径或主机").assertIsDisplayed()
        compose.onNodeWithText("编辑配置").assertIsDisplayed()
        compose.onNodeWithText("重新连接").assertIsDisplayed()
        capture("panel-http-error")
        compose.onNodeWithContentDescription("刷新面板").performClick()
        compose.onNodeWithText("服务端返回 HTTP 404").assertDoesNotExist()
        httpError(503)
        compose.onNodeWithText("服务端返回 HTTP 503").assertIsDisplayed()
        compose.onNodeWithText("代理已连通，远程面板服务异常").assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭提示").performClick()
        compose.onNodeWithText("服务端返回 HTTP 503").assertDoesNotExist()
        httpError(502)
        compose.onNodeWithText("服务端返回 HTTP 502").assertIsDisplayed()
        compose.onNodeWithText("重新连接").performClick()
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.panelEntry != null && vm.panelEntry != original
        }
        compose.onNodeWithText("服务端返回 HTTP 502").assertDoesNotExist()
        val reconnected = vm.panelEntry
        compose.onNodeWithContentDescription("面板操作").performClick()
        compose.onNodeWithText("清除面板会话").performClick()
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.panelEntry != null && vm.panelEntry != reconnected
        }
        compose.runOnIdle { vm.getApplication<DeckApp>().gate.invalidate() }
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.panelEntry == null && vm.panelError != null
        }
        capture("panel-error")
        assertEquals(PanelErrorKind.NETWORK, vm.panelError?.kind)
        compose.onNodeWithText("网络或代理连接失败").assertIsDisplayed()
        compose.onNodeWithText("网络已变化或不可用，已关闭连接").assertIsDisplayed()
        compose.runOnIdle { assertNull(vm.panelEntry) }
        compose.onNodeWithText("编辑配置").performClick()
        compose.onNodeWithText("显示名称").assertExists()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("S-UI").performClick()
        compose.runOnIdle {
            vm.lock()
            assertNull(vm.panelServerId)
            assertNull(vm.panelEntry)
        }
        compose.onNodeWithText("验证身份并解锁").assertIsDisplayed()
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
            assertEquals(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                terminal.layoutParams.width,
            )
            assertEquals(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                terminal.layoutParams.height,
            )
            assertTrue(terminal.settings.blockNetworkLoads)
            assertFalse(terminal.settings.allowFileAccess)
            assertFalse(terminal.settings.allowContentAccess)
            terminal.release()
            tab.close()
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun terminalInputVariants() {
        compose.runOnIdle {
            val tab = Terminal(ProxyGate { null }, Server(), null)
            val terminal = dev.vpsdeck.terminal.TerminalView(compose.activity, tab)
            val input = mutableListOf<String>()
            var preedit = ""
            terminal.onInput = { input += it }
            terminal.onPreedit = { preedit = it }
            val ime = terminal.onCreateInputConnection(android.view.inputmethod.EditorInfo())
            if (Build.VERSION.SDK_INT >= 34) {
                ime.setComposingText("zhong", 1, null)
                assertTrue(ime.replaceText(0, 5, "中", 1, null))
                assertEquals("", preedit)
                ime.finishComposingText()
                ime.commitText("文", 1, null)
                assertEquals(listOf("中", "文"), input)
                input.clear()
            }
            ime.setComposingText("ni", 1)
            assertTrue(ime.sendKeyEvent(KeyEvent(0L, "你好", 0, 0)))
            assertEquals("", preedit)
            assertTrue(terminal.onKeyMultiple(KeyEvent.KEYCODE_UNKNOWN, 0, KeyEvent(0L, "世界", 0, 0)))
            ime.commitText("！", 1)
            ime.deleteSurroundingText(1, 1)
            assertEquals(listOf("你好", "世界", "！", "\u007f", "\u001b[3~"), input)
            input.clear()
            ime.setComposingText("a🌏", 1)
            ime.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            assertEquals("a", preedit)
            assertTrue(input.isEmpty())
            ime.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ime.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            ime.finishComposingText()
            assertEquals(listOf("a", "\r"), input)
            ime.setComposingText("草稿", 1)
            ime.closeConnection()
            assertEquals("", preedit)
            assertFalse(ime.commitText("过期", 1))
            assertEquals(listOf("a", "\r"), input)
            val next = terminal.onCreateInputConnection(android.view.inputmethod.EditorInfo())
            next.setComposingText("b🌏", 1)
            next.deleteSurroundingText(1, 0)
            assertEquals("b", preedit)
            next.finishComposingText()
            next.finishComposingText()
            assertEquals(listOf("a", "\r", "b"), input)
            terminal.release()
            assertFalse(next.commitText("过期", 1))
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
