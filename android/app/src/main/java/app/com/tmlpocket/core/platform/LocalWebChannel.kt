package app.com.tmlpocket.core.platform

import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal class LocalWebChannel(private val origin: String, private val name: String, private val path: String) {
    private val modern = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    private var local: WebMessagePort? = null
    private var receive: ((String, (String) -> Unit) -> Unit)? = null

    fun bind(web: WebView, callback: (String, (String) -> Unit) -> Unit) {
        receive = callback
        if (modern) WebViewCompat.addWebMessageListener(web, name, setOf(origin)) { _, message, source, main, reply ->
            if (main && source.toString() == origin) message.data?.let { callback(it, reply::postMessage) }
        }
    }

    fun pageReady(web: WebView, url: String) {
        if (modern || local != null) return
        val document = url.substringBefore('#')
        if (document.substringBefore('?') != origin + path || web.url?.substringBefore('#') != document) return
        val (native, page) = web.createWebMessageChannel()
        local = native
        native.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (port === local && web.url?.substringBefore('#') == document) message.data?.let { text ->
                    receive?.invoke(text) { if (port === local) port.postMessage(WebMessage(it)) }
                }
            }
        })
        web.postWebMessage(WebMessage(name, arrayOf(page)), Uri.parse(origin))
    }

    fun close() {
        local?.close()
        local = null
    }
}
