package app.com.tmlpocket.feature.launcher

import android.annotation.SuppressLint
import app.com.tmlpocket.feature.mods.LocalBatchEngine
import app.com.tmlpocket.feature.mods.TranslationScope
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.com.tmlpocket.feature.installation.domain.TranslationExtensionStore
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
internal class ModTranslationWorker(
    private val context: Context,
    private val directory: File,
    private val packaged: Boolean,
    private val foreground: () -> Boolean,
) : LocalBatchEngine {
    private val origin = "https://mod-translation.invalid/"
    private var browser: WebView? = null
    private var loading: CompletableDeferred<Unit>? = null
    private var sequence = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val releaseIdleModel = Runnable { close() }

    override suspend fun process(
        texts: List<String>, scope: TranslationScope, preview: suspend (List<String>) -> Unit,
    ): List<String> = withContext(Dispatchers.Main.immediate) {
        check(foreground()) { "Launcher is in the background" }
        handler.removeCallbacks(releaseIdleModel)
        try {
            withTimeout(90_000) {
                val view = browser ?: open()
                val id = ++sequence
                val info = JSONObject().put("scene", scope.scene).put("modId", scope.modId).put("workshopId", scope.workshopId)
                info.put("topic", scope.topic)
                view.evaluateJavascript("window.submitBatch($id," + JSONArray(texts) + ",$info,$packaged);void 0", null)
                var response: String
                do {
                    delay(30)
                    check(view === browser)
                    val value = CompletableDeferred<String>()
                    view.evaluateJavascript("window.takeBatch($id)") { value.complete(it ?: "null") }
                    response = value.await()
                    if (response != "null") {
                        val partial = JSONObject(response).optJSONArray("preview")
                        if (partial != null) {
                            preview(List(partial.length()) { partial.getString(it) })
                            response = "null"
                        }
                    }
                } while (response == "null")
                val values = JSONObject(response).getJSONArray("values")
                List(values.length()) { values.getString(it) }.also {
                    handler.postDelayed(releaseIdleModel, 15_000)
                }
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private suspend fun open(): WebView {
        val ready = CompletableDeferred<Unit>()
        val view = WebView(context)
        browser = view
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val url = request.url.toString()
                if (url == origin) return WebResourceResponse("text/html", "utf-8", context.assets.open("mod-translation.html"))
                val path = url.removePrefix(origin)
                if (url.startsWith(origin) && path in TranslationExtensionStore.allowed && request.method == "GET") {
                    val mime = when {
                        path.endsWith(".js") -> "text/javascript"
                        path.endsWith(".wasm") -> "application/wasm"
                        else -> "application/octet-stream"
                    }
                    File(directory, path).takeIf { it.isFile }?.let {
                        val stream = runCatching { it.inputStream() }.getOrNull()
                        if (stream != null) return WebResourceResponse(mime, null, stream)
                    }
                }
                return WebResourceResponse("text/plain", "utf-8", 404, "Missing", emptyMap(), ByteArrayInputStream(byteArrayOf()))
            }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (browser === view) close()
                ready.completeExceptionally(IllegalStateException("Translation renderer stopped"))
                return true
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (url == origin) ready.complete(Unit)
            }
        }
        view.loadUrl(origin)
        loading = ready
        try {
            ready.await()
            check(view === browser && foreground())
            return view
        } finally {
            loading = null
        }
    }

    fun close() {
        handler.removeCallbacks(releaseIdleModel)
        loading?.completeExceptionally(IllegalStateException("Translation renderer closed"))
        browser?.destroy()
        browser = null
    }
}
