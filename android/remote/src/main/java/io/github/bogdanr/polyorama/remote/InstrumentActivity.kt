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
    // the volume keys are the room's, unless the synth plays on this phone
    override fun dispatchKeyEvent(e:android.view.KeyEvent):Boolean=RoomKeys.volume(this,e,own=local!=null) || super.dispatchKeyEvent(e)
    private var origin=""
    private var disposed=false
    @Volatile private var roomConnected=true
    @Volatile private var roomBase=""
    private val roomIo=java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(16),{task -> Thread(task,"InstrumentRoom").apply { isDaemon=true } },java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
    private val lightIo=java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(1),{task -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);task.run() },"InstrumentLight").apply { isDaemon=true } },java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
    private fun roomRequest(method:String,body:String,visual:Boolean=false):String {
        val candidates=if(visual)listOf(roomBase.ifEmpty { Net.base }).filter { it.isNotEmpty() } else if(method=="GET")(listOf(roomBase)+Net.bases()).filter { it.isNotEmpty() }.distinct().take(2)
            else listOf(roomBase.ifEmpty { Net.base }).filter { it.isNotEmpty() }
        for(base in candidates) {
            var connection:java.net.HttpURLConnection?=null
            try {
                connection=java.net.URL(base+"/api/instrument/preview"+if(body.isNotEmpty())"?$body" else "").openConnection() as java.net.HttpURLConnection
                connection.requestMethod=method;connection.connectTimeout=500;connection.readTimeout=if(visual)400 else 1000
                if(Net.token.isNotEmpty())connection.setRequestProperty("Authorization","Bearer ${Net.token}")
                if(method=="POST") { connection.doOutput=true;connection.setFixedLengthStreamingMode(0) }
                val status=connection.responseCode
                val stream=if(status in 200..299)connection.inputStream else connection.errorStream
                val data=stream?.bufferedReader()?.use { JSONObject(it.readText()) } ?: JSONObject().put("ok",false).put("error","room_unavailable")
                if(!visual){roomConnected=status==200;if(roomConnected)roomBase=base}
                return JSONObject().put("status",status).put("data",data).toString()
            }catch(_:Exception) { if(!visual)roomConnected=false;if(method=="POST")break }
            finally { connection?.disconnect() }
        }
        return JSONObject().put("status",503).put("data",JSONObject().put("ok",false).put("error","room_unavailable")).toString()
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val preview=true
        if(!intent.hasExtra("room")) {
            val status=android.widget.TextView(this).apply { setText(R.string.instrument_perf_connecting);setTextColor(Color.LTGRAY);setBackgroundColor(Color.BLACK);gravity=android.view.Gravity.CENTER }
            setContentView(status)
            fun enter(room:Boolean) {
                if(isFinishing || isDestroyed)return
                startActivity(android.content.Intent(this,InstrumentActivity::class.java).putExtra("room",room));finish()
            }
            val preference=getSharedPreferences("instrument",MODE_PRIVATE).getString("destination","room")
            if(preference=="phone" || Net.base.isEmpty())enter(false)
            else Net.post("/api/instrument?action=open&source=touch:phone-join") { result ->
                val joined=result?.optBoolean("preview",false)==true
                if(!joined)android.widget.Toast.makeText(this,R.string.instrument_perf_room_unavailable,android.widget.Toast.LENGTH_LONG).show()
                enter(joined)
            }
            return
        }
        val room=intent.getBooleanExtra("room",false)
        val webRemote=false
        val page="instrument-preview"
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        origin=if(webRemote)Net.base.trimEnd('/') else "https://appassets.androidplatform.net"
        if(origin.isEmpty()) { finish();return }
        if(!room)local=LocalInstrument(this,preview)
        if(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        web=WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.mediaPlaybackRequiresUserGesture=true
            // Offline pages only use intercepted APK assets and the native bridge.
            settings.blockNetworkLoads=!webRemote
            if(!webRemote)addJavascriptInterface(object {
                @JavascriptInterface fun request(method:String,path:String,body:String):String {
                    if(!room)return local?.request(method,path,body) ?: "{}"
                    if(path !in listOf("/api/instrument","/api/instrument?light=1") || method !in listOf("GET","POST"))return "{}"
                    val (code,data)=Net.execCode(method,"/api/instrument/preview"+if(method=="POST")"?$body" else if(path.endsWith("?light=1"))"?light=1" else "")
                    return JSONObject().put("status",if(code==0)503 else code).put("data",data ?: JSONObject().put("ok",false).put("error","room_unavailable")).toString()
                }
                @JavascriptInterface fun asyncRoom()=room && preview
                @JavascriptInterface fun requestAsync(id:String,method:String,path:String,body:String) {
                    if(!room || !preview || path !in listOf("/api/instrument","/api/instrument?light=1") || method !in listOf("GET","POST") || id.length>64)return
                    fun reply(result:String) { runOnUiThread { if(!disposed)web.evaluateJavascript("window.polyoramaReply && window.polyoramaReply(${JSONObject.quote(id)},$result)",null) } }
                    val visual=method=="GET" && path.endsWith("?light=1")
                    try { (if(visual)lightIo else roomIo).execute {
                        if(method=="POST" && !roomConnected)reply(JSONObject().put("status",503).put("data",JSONObject().put("ok",false).put("error","room_unavailable")).toString())
                        else reply(roomRequest(method,if(visual)"light=1&$body" else body,visual))
                    } }catch(_:java.util.concurrent.RejectedExecutionException) { reply(JSONObject().put("status",503).put("data",JSONObject().put("ok",false).put("error","room_unavailable")).toString()) }
                }
                @JavascriptInterface fun scanMidi() { runOnUiThread { requestMidiScan() } }
                @JavascriptInterface fun output(target:String) { runOnUiThread {
                    if(!preview || target !in listOf("phone","room"))return@runOnUiThread
                    fun launch(inRoom:Boolean) {
                        getSharedPreferences("instrument",MODE_PRIVATE).edit().putString("destination",if(inRoom)"room" else "phone").apply()
                        startActivity(android.content.Intent(this@InstrumentActivity,InstrumentActivity::class.java).putExtra("preview",true).putExtra("room",inRoom));finish()
                    }
                    if(target=="phone")launch(false) else Net.post("/api/instrument/preview?action=open&source=touch:phone-preview") { result ->
                        if(result?.optBoolean("preview",false)==true)launch(true)
                        else android.widget.Toast.makeText(this@InstrumentActivity,if(result?.optString("error")=="room_upgrade")R.string.instrument_perf_room_upgrade else R.string.instrument_perf_room_unavailable,android.widget.Toast.LENGTH_LONG).show()
                    }
                } }
                @JavascriptInterface fun roomAvailable():Boolean = Net.base.isNotEmpty()
                @JavascriptInterface fun regular() { runOnUiThread {

                } }
                @JavascriptInterface fun room() { if(preview)return;runOnUiThread {
                    Net.post("/api/catalog/start?id=instrument") { result ->
                        if(result?.optBoolean("ok",false)==true)startActivity(android.content.Intent(this@InstrumentActivity,InstrumentActivity::class.java).putExtra("room",true))
                        else android.widget.Toast.makeText(this@InstrumentActivity,R.string.instrument_room_offline,android.widget.Toast.LENGTH_LONG).show()
                    }
                } }
                @JavascriptInterface fun close() { runOnUiThread { finish() } }
            },"PolyoramaInstrument")
            webViewClient=object:WebViewClient() {
                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                    val allowed=Uri.parse(origin);val u=request.url
                    return u.scheme!=allowed.scheme || u.host!=allowed.host || u.port!=allowed.port || (!webRemote && !u.path.orEmpty().startsWith("/$page/"))
                }
                override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse? {
                    if(webRemote)return null
                    val u=request.url
                    val path=u.path.orEmpty().removePrefix("/").let { if(it=="$page/")"$page/index.html" else it }
                    val allowed=u.scheme=="https" && u.host=="appassets.androidplatform.net" && InstrumentAssets.allows(path,page)
                    if(allowed)try {
                        val mime=when(path.substringAfterLast('.')) { "html"->"text/html";"js"->"application/javascript";"css"->"text/css";else->"application/json" }
                        return WebResourceResponse(mime,"UTF-8",assets.open(path))
                    }catch(_:Exception) { }
                    return WebResourceResponse("text/plain","UTF-8",404,"Not found",emptyMap(),ByteArrayInputStream(ByteArray(0)))
                }
                override fun onPageFinished(view:WebView,url:String) {
                    if(webRemote && (url=="$origin/" || url==origin)) { finish();return }
                    if(url.startsWith("$origin/$page/"))view.evaluateJavascript("window.polyoramaReady && window.polyoramaReady(${JSONObject.quote(if(webRemote)Net.token else "")})",null)
                }
            }
        }
        setContentView(web)
        web.loadUrl("$origin/$page/" + if(intent.getBooleanExtra("tests",false))"#tests" else "",if(webRemote && Net.token.isNotEmpty())mapOf("Authorization" to "Bearer ${Net.token}") else emptyMap())
    }
    private fun requestMidiScan() {
        val permissions=if(android.os.Build.VERSION.SDK_INT>=31)arrayOf(android.Manifest.permission.BLUETOOTH_SCAN,android.Manifest.permission.BLUETOOTH_CONNECT)
            else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val missing=permissions.filter { checkSelfPermission(it)!=android.content.pm.PackageManager.PERMISSION_GRANTED }
        if(missing.isEmpty())local?.scanMidi() else requestPermissions(missing.toTypedArray(),73)
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==73 && grantResults.isNotEmpty() && grantResults.all { it==android.content.pm.PackageManager.PERMISSION_GRANTED })local?.scanMidi()
    }
    override fun onResume() { super.onResume();local?.resume() }
    override fun onPause() {
        if(::web.isInitialized)web.evaluateJavascript("window.dispatchEvent(new Event('blur'))",null)
        local?.pause()
        super.onPause()
    }
    override fun onDestroy() { disposed=true;roomIo.shutdownNow();lightIo.shutdownNow();local?.close();if(::web.isInitialized)web.destroy();super.onDestroy() }
}
