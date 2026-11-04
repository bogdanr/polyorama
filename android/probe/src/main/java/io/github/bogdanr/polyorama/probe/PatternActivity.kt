package io.github.bogdanr.polyorama.probe

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.view.WindowManager

/**
 * Plan B4 (geometry settings): a full-panel test pattern so keystone / zoom / ceiling-mode
 * changes are visible on the wall. Edge frame, one colored labelled bracket per corner, a 10 %
 * grid, a centre cross and circle, and a live readout of the OEM geometry properties.
 *
 *   am start -n io.github.bogdanr.polyorama.probe/.PatternActivity
 *
 * Back (or starting any other activity) ends it.
 *
 *   am start -n …/.PatternActivity --es image /data/local/tmp/x.png
 *
 * shows a PNG 1:1 on the panel (top-left at 0,0, no scaling or filtering), for camera-keystone
 * and focus measurements; a new intent with another image swaps it in place (no black frame).
 */
class PatternActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        // `--es fill white|grey|#rrggbb`: plain full-panel colour (lamp brightness checks), no redraws.
        val fill = intent.getStringExtra("fill")
        val image = intent.getStringExtra("image")
        if (image != null) {
            imageView = ImageView(this).also { it.show(image) }
            setContentView(imageView)
        } else if (fill != null) {
            val c = when (fill) {
                "white" -> Color.WHITE
                "grey", "gray" -> Color.rgb(128, 128, 128)
                else -> try { Color.parseColor(fill) } catch (e: Exception) { Color.WHITE }
            }
            setContentView(View(this).apply { setBackgroundColor(c) })
        } else {
            setContentView(PatternView(this))
        }
    }

    private var imageView: ImageView? = null

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val image = intent.getStringExtra("image")
        val v = imageView
        if (image != null && v != null) v.show(image) else recreate()
    }
}

/** One bitmap drawn 1:1 from the panel's top-left corner, black elsewhere. Logs "pattern drawn <path>" once drawn. */
private class ImageView(context: Context) : View(context) {
    private var bmp: android.graphics.Bitmap? = null
    private var path = ""
    private var logged = true
    private val paint = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }

    fun show(p: String) {
        val o = android.graphics.BitmapFactory.Options().apply { inScaled = false; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 }
        bmp = android.graphics.BitmapFactory.decodeFile(p, o)
        path = p
        logged = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        bmp?.let { canvas.drawBitmap(it, 0f, 0f, paint) }
        if (!logged) { logged = true; post { android.util.Log.i("PatternActivity", "pattern drawn $path ${bmp?.width}x${bmp?.height}") } }
    }
}

private class PatternView(context: Context) : View(context) {
    private val props = listOf(
        "persist.sys.tpryauto",
        "persist.display.keystone_ltx", "persist.display.keystone_lty",
        "persist.display.keystone_rtx", "persist.display.keystone_rty",
        "persist.display.keystone_lbx", "persist.display.keystone_lby",
        "persist.display.keystone_rbx", "persist.display.keystone_rby",
        "persist.sys.keystone.lt", "persist.sys.keystone.rt",
        "persist.sys.keystone.lb", "persist.sys.keystone.rb",
        "persist.sys.zoom.value", "persist.sys.projection.position", "persist.sys.keystoneAngle",
    )
    private val getMethod = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
    } catch (e: Exception) {
        null
    }

    private val grid = Paint().apply { color = Color.rgb(70, 70, 70); strokeWidth = 1f }
    private val frame = Paint().apply { color = Color.WHITE; strokeWidth = 4f; style = Paint.Style.STROKE }
    private val centre = Paint().apply {
        color = Color.rgb(200, 200, 200); strokeWidth = 2f; style = Paint.Style.STROKE; isAntiAlias = true
    }
    private val text = Paint().apply { color = Color.WHITE; textSize = 22f; isAntiAlias = true; typeface = android.graphics.Typeface.MONOSPACE }
    private val label = Paint().apply { textSize = 34f; isAntiAlias = true; isFakeBoldText = true }
    private val corner = Paint().apply { strokeWidth = 10f; strokeCap = Paint.Cap.SQUARE }

    private var lines: List<String> = emptyList()
    private val tick = object : Runnable {
        override fun run() {
            val now = props.map { "$it = ${get(it)}" }
            if (now != lines) {
                lines = now
                invalidate()
            }
            postDelayed(this, 300)
        }
    }

    private fun get(name: String): String =
        try { getMethod?.invoke(null, name) as? String ?: "?" } catch (e: Exception) { "?" }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawColor(Color.BLACK)
        for (i in 1..9) {
            c.drawLine(w * i / 10, 0f, w * i / 10, h, grid)
            c.drawLine(0f, h * i / 10, w, h * i / 10, grid)
        }
        c.drawRect(2f, 2f, w - 2f, h - 2f, frame)
        c.drawLine(w / 2 - 40, h / 2, w / 2 + 40, h / 2, centre)
        c.drawLine(w / 2, h / 2 - 40, w / 2, h / 2 + 40, centre)
        c.drawCircle(w / 2, h / 2, h / 4, centre)

        val len = 120f
        val m = 5f
        bracket(c, m, m, len, len, Color.RED, "LT", m + 20, m + 55)
        bracket(c, w - m, m, -len, len, Color.GREEN, "RT", w - m - 70, m + 55)
        bracket(c, m, h - m, len, -len, Color.rgb(60, 140, 255), "LB", m + 20, h - m - 25)
        bracket(c, w - m, h - m, -len, -len, Color.YELLOW, "RB", w - m - 70, h - m - 25)

        var y = h / 2 - lines.size * 13f
        for (l in lines) {
            c.drawText(l, w / 2 - 300f, y, text)
            y += 26f
        }
        c.drawText("${width}x$height", w / 2 - 50f, h - 30f, text)
    }

    private fun bracket(c: Canvas, x: Float, y: Float, dx: Float, dy: Float, color: Int, name: String, tx: Float, ty: Float) {
        corner.color = color
        label.color = color
        c.drawLine(x, y, x + dx, y, corner)
        c.drawLine(x, y, x, y + dy, corner)
        c.drawText(name, tx, ty, label)
    }
}
