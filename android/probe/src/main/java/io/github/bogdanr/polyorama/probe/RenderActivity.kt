package io.github.bogdanr.polyorama.probe

import android.app.Activity
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView

/**
 * Plan 0.3 benchmark screen. Started from the PC (render_spike.sh):
 *
 *   am start -n io.github.bogdanr.polyorama.probe/.RenderActivity --es engine idle|gl|canvas|webgl --ei n 500
 *
 * `idle` is a black screen (baseline and cool-down); `gl` is the native GLES 3.0 renderer;
 * `canvas` and `webgl` run assets/sketch.html in the system WebView (83) with Canvas2D or WebGL2.
 * Keeps the screen on, so the idle timeout can't put Android to sleep during a run. Back or
 * starting ProbeActivity ends the run.
 */
class RenderActivity : Activity() {
    private var glView: GLSurfaceView? = null
    private var webView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        // The HTTP server (GET /render) lives in the service; after a force-stop we may be first.
        ProbeService.start(this)
        val engine = intent.getStringExtra("engine") ?: "gl"
        val n = intent.getIntExtra("n", 500)
        @Suppress("DEPRECATION")
        val hz = windowManager.defaultDisplay.refreshRate
        RenderStats.begin(engine, n)
        RenderStats.note("display ${hz}Hz")

        if (engine == "idle") {
            // Baseline and cool-down: lamp on, screen kept on, nothing drawn.
            setContentView(View(this).apply { setBackgroundColor(0xff000000.toInt()) })
        } else if (engine == "page") {
            // Full-screen page display (wall look tests: creature sprites, scene mock-ups).
            // Unlike com.android.htmlviewer there is no title bar, so a 1280x720 page maps
            // 1:1 onto the wall:
            //   am start -n io.github.bogdanr.polyorama.probe/.RenderActivity \
            //       --es engine page --es url file:///sdcard/varmints/rat-real.html
            val url = intent.getStringExtra("url") ?: "about:blank"
            webView = WebView(this).apply {
                setBackgroundColor(0xff000000.toInt())
                settings.javaScriptEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = false
                settings.setSupportZoom(false)
                settings.builtInZoomControls = false
                settings.displayZoomControls = false
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        RenderStats.note("js ${m.messageLevel()}: ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                        return true
                    }
                }
                loadUrl(url)
            }
            RenderStats.note("page $url")
            setContentView(webView)
        } else if (engine == "gl") {
            glView = GLSurfaceView(this).apply {
                setEGLContextClientVersion(3)
                setRenderer(GlSketchRenderer(n, hz))
                renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            }
            setContentView(glView)
        } else {
            webView = WebView(this).apply {
                setBackgroundColor(0xff000000.toInt())
                settings.javaScriptEnabled = true
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        RenderStats.note("js ${m.messageLevel()}: ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                        return true
                    }
                }
                addJavascriptInterface(Bridge(engine, n, hz), "Probe")
                loadUrl("file:///android_asset/sketch.html")
            }
            RenderStats.note("webview ${WebView.getCurrentWebViewPackage()?.versionName}")
            setContentView(webView)
        }
    }

    override fun onResume() {
        super.onResume()
        glView?.onResume()
        webView?.onResume()
    }

    override fun onPause() {
        glView?.onPause()
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        webView?.destroy()
        RenderStats.end()
        super.onDestroy()
    }

    /** JS side of the frame meter. Called on a WebView binder thread. */
    class Bridge(private val mode: String, private val n: Int, private val hz: Float) {
        @JavascriptInterface
        fun config(): String = """{"mode":"$mode","n":$n,"hz":$hz}"""

        @JavascriptInterface
        fun window(frames: Int, dropped: Int, jank: Int, maxMs: Double, workMs: Double, seconds: Double) =
            RenderStats.addWindow(frames, dropped, jank, maxMs, workMs, seconds)

        @JavascriptInterface
        fun note(msg: String) = RenderStats.note(msg)
    }
}
