package dev.vpsdeck.terminal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.webkit.*
import androidx.core.net.toUri
import dev.vpsdeck.core.LOCAL_ERROR_HEADER
import java.io.ByteArrayInputStream

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class PanelView(
    context: Context,
    private val bridgePort: Int,
    private val blocked: () -> Unit,
    private val failed: (String) -> Unit,
    private val progress: (Int) -> Unit,
    private val httpError: (Int) -> Unit,
    private val pageStarted: () -> Unit = {},
) : WebView(context) {
    @Volatile private var released = false
    private var rendererGone = false
    private var failedMainUrl: String? = null

    private fun allowed(uri: Uri) =
        !released && uri.scheme == "http" && uri.host == "127.0.0.1" &&
            uri.port == bridgePort && uri.encodedAuthority == "127.0.0.1:$bridgePort"

    init {
        require(bridgePort in 1..65535)
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30)
            importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setGeolocationEnabled(false)
        }
        // Worker fetches do not pass through WebViewClient.
        ServiceWorkerController.getInstance().serviceWorkerWebSettings.apply {
            blockNetworkLoads = true
            allowContentAccess = false
            allowFileAccess = false
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        setDownloadListener { _, _, _, _, _ -> blocked() }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (!released) progress(newProgress)
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (allowed(request.url)) return false
                if (!released) blocked()
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val uri = request.url
                if (allowed(uri)) return null
                if (!released && !request.isForMainFrame) {
                    if (uri.scheme == "data") return null
                    if (uri.scheme == "blob" &&
                        uri.schemeSpecificPart.startsWith("http://127.0.0.1:$bridgePort/")
                    ) return null
                }
                return WebResourceResponse(
                    "text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                    ByteArrayInputStream(ByteArray(0)),
                )
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!allowed(url.toUri())) return
                // Chromium may start the error document after reporting its HTTP status.
                val errorDocument = url == failedMainUrl
                failedMainUrl = null
                if (!errorDocument) pageStarted()
            }

            override fun onReceivedHttpError(
                view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse,
            ) {
                val status = errorResponse.statusCode
                if (!request.isForMainFrame || !allowed(request.url) || status < 400) return
                if (errorResponse.responseHeaders?.keys?.any { it.equals(LOCAL_ERROR_HEADER, true) } == true) {
                    // A local 502 is reported by the bridge with the original transport failure.
                    if (status != 502) failed("本机回环请求被拒绝（$status）")
                    return
                }
                failedMainUrl = request.url.toString()
                httpError(status)
            }

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest, error: WebResourceError,
            ) {
                if (request.isForMainFrame && allowed(request.url))
                    failed("本机回环加载失败（错误码 ${error.errorCode}）")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                rendererGone = true
                if (!released) failed("WebView 渲染进程异常终止")
                return true
            }
        }
    }

    override fun reload() {
        if (released) return
        failedMainUrl = null
        pageStarted()
        super.reload()
    }

    fun enter(entry: String) {
        require(allowed(entry.toUri()))
        failedMainUrl = null
        pageStarted()
        // Loopback cookies are shared across ports. Wait for the old jar to be cleared.
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies {
            if (!released) loadUrl(entry)
        }
    }

    fun release() {
        if (released) return
        released = true
        if (!rendererGone) {
            runCatching { stopLoading() }
            runCatching { clearCache(true) }
            runCatching { clearHistory() }
        }
        runCatching { (parent as? ViewGroup)?.removeView(this) }
        runCatching { destroy() }
        runCatching { CookieManager.getInstance().removeAllCookies(null) }
        runCatching { WebStorage.getInstance().deleteAllData() }
    }
}
