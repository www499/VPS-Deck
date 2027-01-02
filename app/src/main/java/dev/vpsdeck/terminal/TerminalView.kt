package dev.vpsdeck.terminal

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.*
import android.view.inputmethod.*
import android.webkit.*
import androidx.annotation.RequiresApi
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import dev.vpsdeck.core.Keys
import dev.vpsdeck.core.Terminal
import dev.vpsdeck.ui.DeckThemeId
import dev.vpsdeck.ui.TerminalPalette
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.json.JSONObject

/**
 * The local xterm.js emulator has no URL loader, native JavaScript object, file or network access.
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor", "ClickableViewAccessibility")
class TerminalView(context: Context, private val tab: Terminal) : WebView(context) {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var onInput: (String) -> Unit = {}
    var onPasteRequest: (String) -> Unit = {}
    var onRenderFailure: () -> Unit = {}
    private val binding = tab.connection.value
    var onZoom: (Int) -> Unit = {}
    var onHistory: (String) -> Unit = {}
    var onPreedit: (String) -> Unit = {}
    var onError: (String) -> Unit = {}
    private var channel: WebMessagePort? = null
    private var offset = 0L
    private var awaiting = false
    private var ready = false
    private var dead = false
    private val allowInitialDocument = AtomicBoolean(false)
    private var font = 14
    private var colors = DeckThemeId.TOKYO_NIGHT.resolve(false).terminal
    private var inputConnection: TerminalInputConnection? = null
    private val ime
        get() = context.getSystemService(InputMethodManager::class.java)

    init {
        layoutParams =
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        setBackgroundColor(colors.background.toColorInt())
        isFocusable = true
        isFocusableInTouchMode = true
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30)
            importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            blockNetworkImage = true
            domStorageEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(false)
            builtInZoomControls = false
            textZoom = 100
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        webChromeClient =
            object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true

                override fun onPermissionRequest(request: PermissionRequest) {
                    request.deny()
                }
            }
        webViewClient =
            object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    true

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    if (
                        request.isForMainFrame &&
                            request.method == "GET" &&
                            request.url.toString().startsWith("data:text/html;") &&
                            allowInitialDocument.compareAndSet(true, false)
                    ) {
                        return null
                    }
                    return WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        403,
                        "Denied",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0)),
                    )
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    allowInitialDocument.set(false)
                    if (channel != null || dead || url != ORIGIN) return
                    val pair = createWebMessageChannel()
                    channel = pair[0]
                    pair[0].setWebMessageCallback(
                        object : WebMessagePort.WebMessageCallback() {
                            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                                if (!dead)
                                    runCatching { receive(JSONObject(message.data ?: return)) }
                                        .onFailure { onError("终端渲染消息异常") }
                            }
                        }
                    )
                    postWebMessage(WebMessage("attach", arrayOf(pair[1])), ORIGIN.toUri())
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail,
                ): Boolean {
                    dead = true
                    main.cancel()
                    onRenderFailure()
                    return true
                }
            }
        main.launch {
            try {
                val html = withContext(Dispatchers.IO) { document(context.applicationContext) }
                allowInitialDocument.set(true)
                loadDataWithBaseURL(ORIGIN, html, "text/html", "utf-8", ORIGIN)
                delay(9000)
                if (!ready) onRenderFailure()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onRenderFailure()
            }
        }
        main.launch { tab.transcript.offset.collect { pump() } }
    }

    private fun receive(msg: JSONObject) {
        when (msg.getString("kind")) {
            "ready" -> {
                ready = true
                transmit("font", font)
                transmit("theme", colors.toJson())
                pump()
            }
            "ack" -> {
                tab.transcript.renderedUntil = maxOf(tab.transcript.renderedUntil, offset)
                awaiting = false
                pump()
            }
            "send" ->
                if (!tab.sendFrom(binding, msg.getString("data").toByteArray()))
                    onError("终端未连接或输入队列已满")
            "binary" -> tab.sendFrom(binding, Base64.decode(msg.getString("data"), Base64.NO_WRAP))
            "size" -> msg.getJSONArray("data").let { tab.resize(it.getInt(0), it.getInt(1)) }
            "text" -> onHistory(msg.getString("data"))
        }
    }

    private fun pump() {
        if (awaiting || !ready || dead) return
        val old = tab.transcript.renderedUntil - offset
        val part = tab.transcript.read(offset, if (old > 0) minOf(old, 32768).toInt() else 32768)
        if (part.bytes.isEmpty()) return
        offset = part.next
        awaiting = true
        val msg =
            JSONObject()
                .put("kind", "bytes")
                .put("data", Base64.encodeToString(part.bytes, Base64.NO_WRAP))
                .put("gap", part.gap)
                .put("replay", old > 0)
        channel?.postMessage(WebMessage(msg.toString()))
    }

    private fun transmit(kind: String, value: Any = "") {
        if (ready && !dead)
            channel?.postMessage(
                WebMessage(JSONObject().put("kind", kind).put("data", value).toString())
            )
    }

    fun key(text: String) {
        if (ready) transmit("key", text) else onError("终端正在加载")
    }

    fun paste(text: String) {
        if (ready) transmit("paste", text) else onError("终端正在加载")
    }

    fun history() {
        transmit("snapshot")
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post { if (!dead && isAttachedToWindow) requestFocus() }
    }

    fun showIme() {
        if (dead) return
        requestFocusFromTouch()
        requestFocus()
        if (!ime.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)) {
            post {
                if (!dead && isAttachedToWindow && (hasFocus() || requestFocus()))
                    ime.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    fun hideIme() {
        ime.hideSoftInputFromWindow(windowToken, 0)
    }

    fun configure(size: Int, palette: TerminalPalette) {
        if (dead) return
        if (font != size) {
            font = size
            transmit("font", font)
        }
        if (colors != palette) {
            colors = palette
            setBackgroundColor(palette.background.toColorInt())
            transmit("theme", palette.toJson())
        }
    }

    fun release() {
        inputConnection?.closeConnection()
        main.cancel()
        runCatching { channel?.close() }
        channel = null
        dead = true
        destroy()
    }

    private var scaleFont = 14f
    private var zooming = false
    private val pinch =
        ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    scaleFont = font.toFloat()
                    zooming = true
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    scaleFont = (scaleFont * detector.scaleFactor).coerceIn(9f, 30f)
                    if (scaleFont.roundToInt() != font) onZoom(scaleFont.roundToInt())
                    return true
                }
            },
        )
    private var distance = 0f
    private val gesture =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean {
                    distance = 0f
                    return true
                }

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (!zooming) showIme()
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    if (!zooming) history()
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    dx: Float,
                    dy: Float,
                ): Boolean {
                    if (!zooming) {
                        distance += dy / (font * 1.13f * resources.displayMetrics.density)
                        val lines = distance.toInt()
                        if (lines != 0) {
                            transmit("scroll", lines)
                            distance -= lines
                        }
                    }
                    return true
                }
            },
        )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!hasFocus()) requestFocusFromTouch()
            zooming = false
        }
        if (event.pointerCount > 1) zooming = true
        pinch.onTouchEvent(event)
        gesture.onTouchEvent(event)
        return true
    }

    override fun onCheckIsTextEditor() = true

    private fun commitInput(text: String) {
        if (dead || text.isEmpty()) return
        when {
            text == "\r" || text == "\n" || text == "\r\n" -> onInput("\r")
            text.length > 1 && text.any { it.isISOControl() } -> onPasteRequest(text)
            else -> onInput(text)
        }
    }

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        info.inputType =
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_NORMAL
        info.imeOptions =
            EditorInfo.IME_ACTION_NONE or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        info.initialSelStart = 0
        info.initialSelEnd = 0
        inputConnection?.closeConnection()
        return TerminalInputConnection().also { inputConnection = it }
    }

    private inner class TerminalInputConnection : BaseInputConnection(this@TerminalView, false) {
        private var pending = ""
        private val active get() = !dead && inputConnection === this

        private fun compose(value: String) {
            pending = value
            onPreedit(value)
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!active) return false
            compose(text?.toString().orEmpty())
            return true
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!active) return false
            compose("")
            commitInput(text?.toString().orEmpty())
            return true
        }

        @RequiresApi(34)
        override fun replaceText(
            start: Int, end: Int, text: CharSequence, newCursorPosition: Int,
            textAttribute: TextAttribute?,
        ) = commitText(text, newCursorPosition)

        override fun finishComposingText(): Boolean {
            if (!active) return false
            return pending.isEmpty() || commitText(pending, 1)
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            if (!active) return false
            if (pending.isNotEmpty()) {
                var end = pending.length - beforeLength.coerceIn(0, pending.length)
                if (end > 0 && pending[end - 1].isHighSurrogate()) end--
                compose(pending.take(end))
            } else {
                if (beforeLength > 0) onInput("\u007f".repeat(beforeLength.coerceAtMost(128)))
                if (afterLength > 0) onInput("\u001b[3~".repeat(afterLength.coerceAtMost(128)))
            }
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            if (!active) return false
            if (pending.isEmpty()) return deleteSurroundingText(beforeLength, afterLength)
            val count = beforeLength.coerceIn(0, pending.codePointCount(0, pending.length))
            compose(pending.take(pending.offsetByCodePoints(pending.length, -count)))
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            if (!finishComposingText()) return false
            onInput("\r")
            return true
        }

        fun backspacePreedit() = pending.isNotEmpty() && deleteSurroundingTextInCodePoints(1, 0)

        @Suppress("DEPRECATION")
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (!active) return false
            return when (event.action) {
                KeyEvent.ACTION_DOWN -> hardware(event)
                KeyEvent.ACTION_MULTIPLE -> multiple(event)
                else -> true
            }
        }

        override fun closeConnection() {
            if (inputConnection !== this) return
            // BaseInputConnection.closeConnection calls finishComposingText. Never send a draft on detach.
            inputConnection = null
            if (pending.isNotEmpty()) compose("")
            super.closeConnection()
        }

        override fun performPrivateCommand(action: String?, data: Bundle?) = false
    }

    @Suppress("DEPRECATION")
    private fun multiple(event: KeyEvent): Boolean {
        val text = event.characters?.takeIf { it.isNotEmpty() } ?: return false
        val connection = inputConnection
        if (connection != null) return connection.commitText(text, 1)
        commitInput(text)
        return true
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean =
        multiple(event) || super.onKeyMultiple(keyCode, repeatCount, event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        hardware(event) || super.onKeyDown(keyCode, event)

    private fun hardware(event: KeyEvent): Boolean {
        if (dead) return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> inputConnection?.finishComposingText()
            KeyEvent.KEYCODE_DEL -> if (inputConnection?.backspacePreedit() == true) return true
        }
        val text =
            when (val k = event.keyCode) {
                KeyEvent.KEYCODE_TAB -> if (event.isShiftPressed) "\u001b[Z" else "\t"
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
                KeyEvent.KEYCODE_ESCAPE -> Keys.ESC
                KeyEvent.KEYCODE_DEL -> "\u007f"
                KeyEvent.KEYCODE_FORWARD_DEL -> "\u001b[3~"
                KeyEvent.KEYCODE_DPAD_UP -> "\u001b[A"
                KeyEvent.KEYCODE_DPAD_DOWN -> "\u001b[B"
                KeyEvent.KEYCODE_DPAD_LEFT -> "\u001b[D"
                KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001b[C"
                KeyEvent.KEYCODE_MOVE_HOME -> "\u001b[H"
                KeyEvent.KEYCODE_MOVE_END -> "\u001b[F"
                KeyEvent.KEYCODE_PAGE_UP -> "\u001b[5~"
                KeyEvent.KEYCODE_PAGE_DOWN -> "\u001b[6~"
                in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 ->
                    Keys.strip.first { it.first == "F" + (1 + k - KeyEvent.KEYCODE_F1) }.second
                else -> {
                    val code =
                        event.getUnicodeChar(
                            event.metaState and
                                (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON)
                        )
                    if (code !in 1..0x10ffff) return false
                    String(Character.toChars(code))
                }
            }
        onInput(Keys.modify(text, event.isCtrlPressed, event.isAltPressed))
        return true
    }

    companion object {
        private const val ORIGIN = "https://terminal.invalid/"
        @Volatile private var cached: String? = null

        private fun document(context: Context): String {
            cached?.let {
                return it
            }
            fun asset(name: String) =
                context.assets.open("term/$name").bufferedReader().use { it.readText() }
            return """<!DOCTYPE html><html><head><meta charset="UTF-8">
                <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; base-uri 'none'; form-action 'none'; style-src 'unsafe-inline'; script-src 'nonce-deckLocalOnly'">
                <style>${asset("xterm.css")}
                html,body,#term{width:100%;height:100%;margin:0;padding:0;overflow:hidden;background:transparent}
                #term,.xterm,.xterm .xterm-viewport{background:inherit}
                .xterm{padding-left:2px}.xterm-viewport::-webkit-scrollbar{width:0}
                </style></head><body><div id="term"></div>
                <script nonce="deckLocalOnly">${asset("xterm.js")}
                </script><script nonce="deckLocalOnly">${asset("bridge.js")}
                </script></body></html>"""
                .also { cached = it }
        }
    }
}
