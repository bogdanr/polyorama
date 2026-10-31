package io.github.bogdanr.polyorama.remote

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.ByteArrayInputStream

/** Bundled portable instrument by default; room control is an explicit separate destination. */
class InstrumentActivity: Activity() {
    private lateinit var web:WebView
    private var local:LocalInstrument?=null
    private var origin=""
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val room=intent.getBooleanExtra("room",false)
        origin=if(room)Net.base.trimEnd('/') else "https://appassets.androidplatform.net"
        if(origin.isEmpty()) { finish();return }
        if(!room)local=LocalInstrument(this)
        if(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        web=WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.mediaPlaybackRequiresUserGesture=true
            // Offline pages only use intercepted APK assets and the native bridge.
            settings.blockNetworkLoads=!room
            if(!room)addJavascriptInterface(object {
                @JavascriptInterface fun request(method:String,path:String,body:String)=local?.request(method,path,body) ?: "{}"
                @JavascriptInterface fun close() { runOnUiThread { finish() } }
            },"PolyoramaInstrument")
            webViewClient=object:WebViewClient() {
                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                    val allowed=Uri.parse(origin);val u=request.url
                    return u.scheme!=allowed.scheme || u.host!=allowed.host || u.port!=allowed.port || (!room && !u.path.orEmpty().startsWith("/instrument/"))
                }
                override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? {
                    if(room)return null
                    val u=request.url
                    val path=u.path.orEmpty().removePrefix("/").let { if(it=="instrument/")"instrument/index.html" else it }
                    val allowed=u.scheme=="https" && u.host=="appassets.androidplatform.net" && (path=="i18n.json" || path in listOf("instrument/index.html","instrument/app.js","instrument/style.css"))
                    if(allowed)try {
                        val mime=when(path.substringAfterLast('.')) { "html"->"text/html";"js"->"application/javascript";"css"->"text/css";else->"application/json" }
                        return WebResourceResponse(mime,"UTF-8",assets.open(path))
                    }catch(_:Exception) { }
                    return WebResourceResponse("text/plain","UTF-8",404,"Not found",emptyMap(),ByteArrayInputStream(ByteArray(0)))
                }
                override fun onPageFinished(view:WebView,url:String) {
                    if(room && (url=="$origin/" || url==origin)) { finish();return }
                    if(url.startsWith("$origin/instrument/"))view.evaluateJavascript("window.polyoramaReady && window.polyoramaReady(${JSONObject.quote(if(room)Net.token else "")})",null)
                }
            }
        }
        setContentView(web)
        web.loadUrl("$origin/instrument/" + if(intent.getBooleanExtra("tests",false))"#tests" else "",if(room && Net.token.isNotEmpty())mapOf("Authorization" to "Bearer ${Net.token}") else emptyMap())
    }
    override fun onResume() { super.onResume();local?.resume() }
    override fun onPause() {
        if(::web.isInitialized)web.evaluateJavascript("window.dispatchEvent(new Event('blur'))",null)
        local?.pause()
        super.onPause()
    }
    override fun onDestroy() { local?.close();if(::web.isInitialized)web.destroy();super.onDestroy() }
}
