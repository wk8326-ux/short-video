package you.deepfuck.shortvideo.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Resolves parse:1 pages on the device via headless Android WebView. */
@SuppressLint("SetJavaScriptEnabled")
internal class TvBoxWebSniffer(private val context: Context) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val pending = ConcurrentHashMap.newKeySet<CompletableFuture<JSONObject>>()

    fun resolve(url: String, headers: Map<String, String>): JSONObject {
        val result = CompletableFuture<JSONObject>()
        pending += result
        var browser: WebView? = null
        main.post {
            if (result.isDone) return@post
            try {
                val webView = WebView(context)
                val defaultUa = webView.settings.userAgentString.orEmpty()
                val effectiveUa = headers.entries
                    .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                    ?.value
                    ?.takeIf { it.isNotBlank() }
                    ?: defaultUa
                webView.apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.blockNetworkImage = true
                    settings.loadsImagesAutomatically = false
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    if (effectiveUa.isNotBlank()) {
                        settings.userAgentString = effectiveUa
                    }
                    runCatching {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            result.completeExceptionally(TvBoxPlaybackException("网页解析引擎已退出，请重试"))
                            view.destroy()
                            browser = null
                            return true
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            if (result.isDone) return null
                            val address = request.url.toString()
                            if (isMedia(address, url)) {
                                val captured = LinkedHashMap<String, String>()
                                headers.forEach { (k, v) ->
                                    if (!k.equals("Host", ignoreCase = true)) captured[k] = v
                                }
                                request.requestHeaders?.forEach { (k, v) ->
                                    if (!k.equals("Host", ignoreCase = true) && v.isNotBlank()) {
                                        captured[k] = v
                                    }
                                }
                                if (captured.keys.none { it.equals("User-Agent", ignoreCase = true) } && effectiveUa.isNotBlank()) {
                                    captured["User-Agent"] = effectiveUa
                                }
                                if (captured.keys.none { it.equals("Referer", ignoreCase = true) }) {
                                    captured["Referer"] = url
                                }
                                runCatching {
                                    val cookie = CookieManager.getInstance().getCookie(address)
                                    if (!cookie.isNullOrBlank() && captured.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                                        captured["Cookie"] = cookie
                                    }
                                }
                                result.complete(
                                    JSONObject()
                                        .put("parse", 0)
                                        .put("url", address)
                                        .put("header", JSONObject(captured)),
                                )
                            }
                            return null
                        }
                    }
                    loadUrl(url, headers)
                }
                browser = webView
            } catch (error: Throwable) {
                result.completeExceptionally(error)
            }
        }
        try {
            return result.get(25, TimeUnit.SECONDS)
        } catch (error: java.util.concurrent.TimeoutException) {
            throw TvBoxPlaybackException("网页在 25 秒内没有嗅探到视频地址，请切换线路或重试")
        } finally {
            result.cancel(true)
            pending -= result
            main.post {
                browser?.apply {
                    stopLoading()
                    destroy()
                }
                browser = null
            }
        }
    }

    override fun close() {
        pending.toList().forEach { it.cancel(true) }
    }

    private fun isMedia(candidateUrl: String, initialPageUrl: String): Boolean {
        if (!candidateUrl.startsWith("http", ignoreCase = true)) return false
        if (candidateUrl.equals(initialPageUrl, ignoreCase = true)) return false
        val pathOnly = candidateUrl.substringBefore('?').substringBefore('#')
        if (NON_MEDIA_EXT.containsMatchIn(pathOnly)) return false
        return MEDIA_PATH_EXT.containsMatchIn(pathOnly)
    }

    private companion object {
        private val MEDIA_PATH_EXT = Regex("\\.(m3u8|mp4|mpd|m4v|webm|flv)(?:$|/)", RegexOption.IGNORE_CASE)
        private val NON_MEDIA_EXT = Regex("\\.(js|css|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|eot|html?)$", RegexOption.IGNORE_CASE)
    }
}
