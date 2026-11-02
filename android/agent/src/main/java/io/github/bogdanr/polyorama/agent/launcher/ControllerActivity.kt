package io.github.bogdanr.polyorama.agent.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.KeyBus
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.gamepad.PadLink
import io.github.bogdanr.polyorama.core.gamepad.Ds4Lines
import io.github.bogdanr.polyorama.core.gamepad.Ds4Mesh
import io.github.bogdanr.polyorama.core.gamepad.Ds4Report
import io.github.bogdanr.polyorama.core.gamepad.Ds4Report.Button
import io.github.bogdanr.polyorama.core.gamepad.PadCamera
import io.github.bogdanr.polyorama.core.remote.Key
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private fun paint(size: Float, color: Int, face: String, align: Paint.Align = Paint.Align.LEFT) =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = Typeface.create(face, Typeface.NORMAL); textAlign = align }

/**
 * Controller Live (Controller Live plan, CL1): a game controller on the wall, live. A DualShock 4
 * is a 3D line drawing that turns as the real pad turns (its gyro and accelerometer), every button
 * lights where it sits, the sticks lean, the triggers swing, fingers on the touchpad leave a trail;
 * around it, quietly, the numbers: sticks, triggers, gyro, acceleration, battery, report rate. The
 * pad's lightbar takes the wall's colour and the triggers drive its two motors, so it is felt too.
 *
 * The DS4's data comes raw from hidraw ([PadLink]); any other pad shows through Android's own key
 * and axis events (no motion then). The pad's buttons never navigate here, so each can be tried:
 * hold ○ or PS for a second (a ring fills around it) or press Back on the remote to leave. It doubles as a checklist: each button's dot
 * lights the first time it is pressed. Each frame is guarded like Muse Live's.
 */
class ControllerActivity : Activity() {
    private lateinit var view: PadView
    private lateinit var glView: android.opengl.GLSurfaceView
    private lateinit var gl: Ds4Gl
    private lateinit var mesh: Ds4Mesh
    private var link: PadLink? = null
    private lateinit var prefs: LauncherPrefs

    // Any other pad (or the DS4 before its hidraw node answers): Android's key and axis events.
    private val fb = Ds4Report()
    private var fbAt = 0L

    override fun attachBaseContext(base: Context) = super.attachBaseContext(L10n.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = AgentService.instance?.cluster?.prefs ?: LauncherPrefs(this)
        setContentView(root)
        // the model's lines take seconds to work out the first time: never on the UI thread
        cached?.let { build(it) } ?: Thread({
            val m = try { loadMesh(this) } catch (e: Exception) { CrashLog.caught("controller model", e); null }
            runOnUiThread { if (m == null) finish() else if (!isDestroyed) build(m) }
        }, "pad-model").start()
    }

    private val root by lazy { android.widget.FrameLayout(this).apply { setBackgroundColor(Color.BLACK) } }
    private var resumed = false

    private fun build(model: Pair<Ds4Mesh, Ds4Lines>) {
        mesh = model.first
        gl = Ds4Gl(mesh, model.second) { runOnUiThread { finish() } }
        glView = android.opengl.GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(Ds4Gl.ConfigChooser())
            preserveEGLContextOnPause = true
            setRenderer(gl)
            renderMode = android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        view = PadView(this)
        // the pad on the GPU underneath, the numbers and rings on top
        root.addView(glView)
        root.addView(view)
        if (resumed) { glView.onResume(); view.postInvalidateOnAnimation() }
        if (hasWindowFocus()) view.requestPointerCapture()
    }

    private val built get() = ::view.isInitialized

    override fun onResume() {
        super.onResume()
        KeyBus.attach(this)
        resumed = true
        io.github.bogdanr.polyorama.agent.gamepad.PadKeys.passThrough = true   // PS is tried here
        attach()
        if (built) { glView.onResume(); view.postInvalidateOnAnimation() }
    }

    private fun attach(): PadLink? {
        link?.let { return it }
        val l = AgentService.instance?.pads ?: return null
        l.lightRgb = Design.accent(prefs.wall) and 0xFFFFFF
        l.hold()
        link = l
        return l
    }

    override fun onPause() {
        io.github.bogdanr.polyorama.agent.gamepad.PadKeys.passThrough = false
        resumed = false
        if (built) glView.onPause()
        link?.release()
        link = null
        KeyBus.detach(this)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The touchpad is a mouse to Android: capture it so no pointer wanders over the wall.
        if (hasFocus && built) view.requestPointerCapture()
    }

    private fun fromPad(e: KeyEvent): Boolean {
        val d = InputDevice.getDevice(e.deviceId) ?: return false
        return d.supportsSource(InputDevice.SOURCE_GAMEPAD) || d.supportsSource(InputDevice.SOURCE_JOYSTICK)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (fromPad(e)) {
            val b = when (e.keyCode) {
                KeyEvent.KEYCODE_BUTTON_A -> Button.CROSS; KeyEvent.KEYCODE_BUTTON_B -> Button.CIRCLE
                KeyEvent.KEYCODE_BUTTON_X -> Button.SQUARE; KeyEvent.KEYCODE_BUTTON_Y -> Button.TRIANGLE
                KeyEvent.KEYCODE_BUTTON_L1 -> Button.L1; KeyEvent.KEYCODE_BUTTON_R1 -> Button.R1
                KeyEvent.KEYCODE_BUTTON_L2 -> Button.L2; KeyEvent.KEYCODE_BUTTON_R2 -> Button.R2
                KeyEvent.KEYCODE_BUTTON_SELECT -> Button.SHARE; KeyEvent.KEYCODE_BUTTON_START -> Button.OPTIONS
                KeyEvent.KEYCODE_BUTTON_THUMBL -> Button.L3; KeyEvent.KEYCODE_BUTTON_THUMBR -> Button.R3
                KeyEvent.KEYCODE_BUTTON_MODE -> Button.PS
                KeyEvent.KEYCODE_DPAD_UP -> Button.UP; KeyEvent.KEYCODE_DPAD_DOWN -> Button.DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> Button.LEFT; KeyEvent.KEYCODE_DPAD_RIGHT -> Button.RIGHT
                else -> null
            }
            if (b != null) {
                fb.buttons = if (e.action == KeyEvent.ACTION_UP) fb.buttons and b.bit.inv() else fb.buttons or b.bit
                fbAt = SystemClock.elapsedRealtime()
            }
            return true   // the pad is being tested here, not driving the menus
        }
        if (KeyLog.map(e.keyCode) == Key.BACK) {
            if (e.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.isFromSource(InputDevice.SOURCE_JOYSTICK)) {
            fb.lx = e.getAxisValue(MotionEvent.AXIS_X); fb.ly = e.getAxisValue(MotionEvent.AXIS_Y)
            fb.rx = e.getAxisValue(MotionEvent.AXIS_Z); fb.ry = e.getAxisValue(MotionEvent.AXIS_RZ)
            fb.l2 = max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE))
            fb.r2 = max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS))
            fb.hatX = e.getAxisValue(MotionEvent.AXIS_HAT_X).roundToInt(); fb.hatY = e.getAxisValue(MotionEvent.AXIS_HAT_Y).roundToInt()
            var bits = fb.buttons and (Button.UP.bit or Button.DOWN.bit or Button.LEFT.bit or Button.RIGHT.bit).inv()
            if (fb.hatY < 0) bits = bits or Button.UP.bit
            if (fb.hatY > 0) bits = bits or Button.DOWN.bit
            if (fb.hatX < 0) bits = bits or Button.LEFT.bit
            if (fb.hatX > 0) bits = bits or Button.RIGHT.bit
            fb.buttons = bits
            fbAt = SystemClock.elapsedRealtime()
            return true
        }
        return super.dispatchGenericMotionEvent(e)
    }

    /** A pad Android knows about (any maker), for the fallback and the "turn it on" line. */
    private fun androidPad(): String? {
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            if (d.supportsSource(InputDevice.SOURCE_GAMEPAD) && !d.isVirtual) return d.name
        }
        return null
    }

    private inner class PadView(ctx: Context) : View(ctx) {
        private val snap = PadLink.Snap()
        private val cam = PadCamera()
        private val glFrame = Ds4Gl.Frame(mesh.parts.size)
        private val lit = FloatArray(Button.entries.size)
        private val trail = Array(2) { FloatArray(TRAIL * 2) }
        private val trailN = IntArray(2)
        private val touchDown = BooleanArray(2)
        private val pm = FloatArray(12)
        private val xz = FloatArray(2)
        private var lastDraw = 0L
        private var failures = 0
        private var liveSince = 0L
        private var seen = 0
        private var holdAt = 0L
        private var holdButton: Button? = null
        private var padName: String? = null
        private var padNameAt = 0L
        private val m = FloatArray(9)
        private val tmp = FloatArray(3)
        private val p2 = FloatArray(2)

        private val accent get() = Design.accent(prefs.wall)
        private val accent2 get() = Design.accent(prefs.wall + 1)
        private val good = Design.accent(3)

        private val pTitle = paint(Design.LABEL, Design.TEXT, "sans-serif-light")
        private val pBody = paint(Design.BODY, Design.DIM, "sans-serif-light")
        private val pBodyR = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.RIGHT)
        private val pBodyC = paint(Design.BODY, Design.DIM, "sans-serif-light", Paint.Align.CENTER)
        private val pHint = paint(Design.BODY, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = Design.STROKE
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val r = RectF()

        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onCapturedPointerEvent(event: MotionEvent): Boolean = true   // read from hidraw instead

        override fun onDraw(c: Canvas) {
            try {
                frame(c)
                failures = 0
            } catch (e: Exception) {
                CrashLog.caught("controller screen", e)
                if (++failures >= 5) { (context as? Activity)?.finish(); return }
            }
            postInvalidateOnAnimation()
        }

        private fun frame(c: Canvas) {
            val now = SystemClock.elapsedRealtime()
            val dt = if (lastDraw == 0L) 16f else min(100f, (now - lastDraw).toFloat())
            lastDraw = now
            c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            c.scale(width / Design.W, height / Design.H)
            val l = attach()
            l?.snapshot(snap)
            val raw = l != null && snap.live && now - snap.atMs < 1500
            // Android's own pad (another make, or the DS4 a moment before hidraw answers)
            if (now - padNameAt > 1000) { padName = androidPad(); padNameAt = now }
            val other = !raw && padName != null
            val live = raw || other
            if (live && liveSince == 0L) liveSince = now
            if (!live) liveSince = 0L
            val r0 = if (raw) snap.r else fb

            // lit: on at once, fading out over FOCUS_MS
            val fade = dt / Design.FOCUS_MS
            for (b in Button.entries) {
                val on = live && r0.held(b)
                lit[b.ordinal] = if (on) 1f else max(0f, lit[b.ordinal] - fade)
            }
            if (live) seen = seen or r0.buttons
            trails(raw)

            // the pose: the pad's own (drawn ahead to the frame time), or a slow sway while there is none
            if (raw) predict(now) else sway(now)
            cam.pose(m)
            submit(r0, live, raw)

            // motors follow the triggers (the big one L2, the small one R2)
            l?.let { it.strong = if (raw) r0.l2 else 0f; it.weak = if (raw) r0.r2 else 0f; it.lightRgb = accent and 0xFFFFFF }

            header(c, raw, now)
            val cx = Design.W / 2
            touches(c)
            if (live) {
                sticksColumn(c, r0)
                if (raw) motion(c) else {
                    pBodyC.color = Design.DIM
                    c.drawText(context.getString(R.string.pad_no_motion), cx, 620f, pBodyC)
                }
            }
            leaveRing(c, r0, live, now)
            checklist(c, live, now)
        }

        private fun predict(now: Long) {
            System.arraycopy(snap.m, 0, m, 0, 9)
            val ahead = min(60L, now - snap.atMs) / 1000.0
            // M·(I + [ω]×·t): the last turn rates carried to the frame time
            val wx = Math.toRadians(snap.rate[0]) * ahead; val wy = Math.toRadians(snap.rate[1]) * ahead; val wz = Math.toRadians(snap.rate[2]) * ahead
            for (row in 0..2) {
                val a = snap.m[3 * row]; val b = snap.m[3 * row + 1]; val d = snap.m[3 * row + 2]
                m[3 * row] = (a + b * wz - d * wy).toFloat()
                m[3 * row + 1] = (-a * wz + b + d * wx).toFloat()
                m[3 * row + 2] = (a * wy - b * wx + d).toFloat()
            }
        }

        /** Held at ~35° toward the viewer, turning a little: a 3D pad even without its motion data. */
        private fun sway(now: Long) {
            val pitch = Math.toRadians(35.0)
            val yaw = Math.toRadians(8.0 * sin(now / 2600.0))
            val cp = cos(pitch); val sp = sin(pitch); val cy = cos(yaw); val sy = sin(yaw)
            // Ry(yaw) · Rx(pitch)
            m[0] = cy.toFloat(); m[1] = (sy * sp).toFloat(); m[2] = (sy * cp).toFloat()
            m[3] = 0f; m[4] = cp.toFloat(); m[5] = (-sp).toFloat()
            m[6] = (-sy).toFloat(); m[7] = (cy * sp).toFloat(); m[8] = (cy * cp).toFloat()
        }

        private fun trails(raw: Boolean) {
            for (f in 0..1) {
                val down = raw && snap.r.touchDown[f]
                touchDown[f] = down
                val t = trail[f]
                var n = trailN[f]
                if (down) {
                    val x = snap.r.touchX[f].toFloat(); val y = snap.r.touchY[f].toFloat()
                    val moved = n == 0 || abs(t[2 * (n - 1)] - x) + abs(t[2 * (n - 1) + 1] - y) > 6
                    if (moved) {
                        if (n == TRAIL) { System.arraycopy(t, 2, t, 0, 2 * (n - 1)); n-- }
                        t[2 * n] = x; t[2 * n + 1] = y; n++
                    }
                } else if (n > 0) {
                    System.arraycopy(t, 2, t, 0, 2 * (n - 1)); n--
                }
                trailN[f] = n
            }
        }

        /** This frame for the GPU: pose, how each part moves, what is lit, the colours. */
        private fun submit(r0: Ds4Report, live: Boolean, raw: Boolean) {
            val f = glFrame
            System.arraycopy(cam.m, 0, f.view, 0, 9)
            f.cx = cam.cx; f.cy = cam.cy; f.scale = cam.scale
            f.accent = accent and 0xFFFFFF
            f.line = (if (live) Design.TEXT else Design.DIM) and 0xFFFFFF
            f.lit.fill(0f)
            for ((i, p) in mesh.parts.withIndex()) {
                val m = f.part[i]
                when (p.role) {
                    Ds4Mesh.Role.STICK_L -> mesh.stickMatrix(false, if (live) r0.lx else 0f, if (live) r0.ly else 0f, lit[Button.L3.ordinal] > 0.5f, m)
                    Ds4Mesh.Role.STICK_R -> mesh.stickMatrix(true, if (live) r0.rx else 0f, if (live) r0.ry else 0f, lit[Button.R3.ordinal] > 0.5f, m)
                    Ds4Mesh.Role.L2 -> mesh.triggerMatrix(false, if (live) r0.l2 else 0f, m)
                    Ds4Mesh.Role.R2 -> mesh.triggerMatrix(true, if (live) r0.r2 else 0f, m)
                    else -> mesh.pressMatrix(p.role.button?.let { lit[it.ordinal] } ?: 0f, m)
                }
                val b = p.role.button
                f.lit[i] = when {
                    p.role == Ds4Mesh.Role.LIGHTSTRIP || p.role == Ds4Mesh.Role.LIGHTBAR -> if (raw) 1f else 0f
                    b == Button.L2 -> max(lit[b.ordinal] * 0.5f, if (live) r0.l2 else 0f)
                    b == Button.R2 -> max(lit[b.ordinal] * 0.5f, if (live) r0.r2 else 0f)
                    b == Button.PAD -> lit[b.ordinal] * 0.6f
                    b != null -> lit[b.ordinal]
                    else -> 0f
                }
            }
            for ((k, sp) in Ds4Mesh.SPOTS.withIndex()) f.lit[mesh.parts.size + k] = lit[sp.button.ordinal]
            gl.submit(f)
            glView.requestRender()
        }

        /** Fingers on the touchpad: a ring where each one is and a short fading trail, on the model. */
        private fun touches(c: Canvas) {
            if (cam.facing(0f, 1f, 0f) < 0.1f) return
            for (f in 0..1) {
                val n = trailN[f]
                if (n == 0) continue
                val col = if (f == 0) accent else accent2
                path.reset()
                for (k in 0 until n) {
                    mesh.touchXZ(trail[f][2 * k].toInt(), trail[f][2 * k + 1].toInt(), xz)
                    cam.project(xz[0], mesh.topY(Ds4Mesh.Role.TOUCHPAD, xz[0], xz[1]) + 0.01f, xz[1], p2)
                    if (k == 0) path.moveTo(p2[0], p2[1]) else path.lineTo(p2[0], p2[1])
                }
                line.color = col; line.strokeWidth = 3f; line.alpha = if (touchDown[f]) 140 else 70
                c.drawPath(path, line)
                line.alpha = 255
                if (touchDown[f]) {
                    fill.color = col; fill.alpha = 90
                    c.drawCircle(p2[0], p2[1], 15f, fill)
                    fill.alpha = 255
                    line.strokeWidth = Design.STROKE
                    c.drawCircle(p2[0], p2[1], 15f, line)
                }
            }
        }

        // ---- Around the pad -------------------------------------------------------------------

        private fun header(c: Canvas, raw: Boolean, now: Long) {
            val name = when {
                raw -> snap.name.ifEmpty { context.getString(R.string.pad_title) }
                padName != null -> padName!!
                else -> context.getString(R.string.pad_title)
            }
            c.drawText(name.take(34), Design.SAFE, 84f, pTitle)
            pBody.color = Design.DIM
            val sub = when {
                raw -> context.getString(if (snap.r.bluetooth) R.string.pad_link_bt else R.string.pad_link_usb) + " · " +
                    context.getString(R.string.pad_hz, snap.hz.roundToInt())
                padName != null -> context.getString(R.string.pad_link_android)
                else -> context.getString(R.string.pad_none_sub)
            }
            c.drawText(sub, Design.SAFE, 124f, pBody)
            if (!raw || snap.r.battery < 0) return
            // battery: outline, level, the number, "charging" on the cable
            val pct = snap.r.battery
            val right = Design.W - Design.SAFE
            line.strokeWidth = 3f; line.color = Design.DIM
            r.set(right - 44, 62f, right - 4, 84f); c.drawRect(r, line)
            fill.color = if (pct <= 20 && !snap.r.cable) Design.ALERT else Design.DIM
            c.drawRect(right, 68f, right + 3, 78f, fill)
            c.drawRect(right - 40, 66f, right - 40 + 32 * pct / 100f, 80f, fill)
            if (snap.r.cable && pct < 100) {
                // a small bolt in the cell
                fill.color = Color.BLACK
                path.reset(); path.moveTo(right - 22, 64f); path.lineTo(right - 30, 74f); path.lineTo(right - 22, 74f); path.lineTo(right - 26, 82f)
                path.lineTo(right - 16, 71f); path.lineTo(right - 24, 71f); path.close()
                c.drawPath(path, fill)
            }
            pBodyR.color = Design.TEXT
            c.drawText("$pct%", right - 58, 84f, pBodyR)
            if (snap.r.cable) {
                pBodyR.color = Design.DIM
                c.drawText(context.getString(if (pct >= 100) R.string.pad_full else R.string.pad_charging), right, 124f, pBodyR)
            }
        }

        /** Left and right: each stick in a ring with its numbers, each trigger as a bar. */
        private fun sticksColumn(c: Canvas, r0: Ds4Report) {
            stickRing(c, Design.SAFE + 92f, 262f, r0.lx, r0.ly, "L", r0.held(Button.L3))
            stickRing(c, Design.W - Design.SAFE - 92f, 262f, r0.rx, r0.ry, "R", r0.held(Button.R3))
            triggerBar(c, Design.SAFE, 440f, "L2", r0.l2, false)
            triggerBar(c, Design.W - Design.SAFE, 440f, "R2", r0.r2, true)
        }

        private fun stickRing(c: Canvas, x: Float, y: Float, ax: Float, ay: Float, label: String, pressed: Boolean) {
            val rr = 58f
            line.strokeWidth = 3f; line.color = Design.FAINT
            c.drawCircle(x, y, rr, line)
            c.drawLine(x - rr, y, x + rr, y, line); c.drawLine(x, y - rr, x, y + rr, line)
            val moved = ax * ax + ay * ay > 0.015f
            fill.color = if (moved || pressed) accent else Design.DIM
            c.drawCircle(x + ax * rr, y + ay * rr, if (pressed) 14f else 10f, fill)
            pBodyC.color = Design.DIM
            c.drawText(label, x, y - rr - 16f, pBodyC)
            pBodyC.color = if (moved) Design.TEXT else Design.DIM
            c.drawText("%+.2f  %+.2f".format(ax, ay), x, y + rr + 40f, pBodyC)
        }

        private fun triggerBar(c: Canvas, edge: Float, y: Float, label: String, v: Float, right: Boolean) {
            val w = 184f
            val x0 = if (right) edge - w else edge
            fill.color = Design.FAINT
            c.drawRect(x0, y + 12f, x0 + w, y + 18f, fill)
            fill.color = if (v > 0.02f) accent else Design.DIM
            if (right) c.drawRect(x0 + w * (1 - v), y + 10f, x0 + w, y + 20f, fill)
            else c.drawRect(x0, y + 10f, x0 + w * v, y + 20f, fill)
            pBody.color = Design.DIM; pBodyR.color = if (v > 0.02f) Design.TEXT else Design.DIM
            val pct = (v * 100).roundToInt().toString()
            if (right) { c.drawText(pct, x0 + 60f, y - 6f, pBodyR); pBodyR.color = Design.DIM; c.drawText(label, edge, y - 6f, pBodyR) }
            else { c.drawText(label, x0, y - 6f, pBody); c.drawText(pct, x0 + w, y - 6f, pBodyR) }
        }

        /** Bottom corners: gyro (°/s) on the left, acceleration (g) on the right, three centred bars each. */
        private fun motion(c: Canvas) {
            axes(c, Design.SAFE, context.getString(R.string.pad_gyro), floatArrayOf(snap.rate[0].toFloat(), snap.rate[1].toFloat(), snap.rate[2].toFloat()), 360f, "%+.0f")
            axes(c, Design.W - Design.SAFE - 230f, context.getString(R.string.pad_accel), snap.r.accel, 2f, "%+.2f")
        }

        private fun axes(c: Canvas, x0: Float, title: String, v: FloatArray, range: Float, fmt: String) {
            pBody.color = Design.DIM
            c.drawText(title, x0, 528f, pBody)
            val w = 120f
            for (k in 0..2) {
                val y = 566f + 34f * k
                c.drawText("xyz"[k].toString(), x0, y, pBody)
                val bx = x0 + 30f; val mid = bx + w / 2
                fill.color = Design.FAINT
                c.drawRect(bx, y - 11f, bx + w, y - 7f, fill)
                c.drawRect(mid - 1.5f, y - 18f, mid + 1.5f, y, fill)
                val f = (v[k] / range).coerceIn(-1f, 1f)
                fill.color = if (abs(f) > 0.05f) accent else Design.DIM
                if (f >= 0) c.drawRect(mid, y - 13f, mid + f * w / 2, y - 5f, fill) else c.drawRect(mid + f * w / 2, y - 13f, mid, y - 5f, fill)
                pBodyR.color = if (abs(f) > 0.05f) Design.TEXT else Design.DIM
                // no "-0": a value that rounds to zero is just 0
                val txt = fmt.format(v[k]).let { t -> if (t.trimStart('+', '-').all { it == '0' || it == '.' }) t.trimStart('+', '-') else t }
                c.drawText(txt, x0 + 230f, y, pBodyR)
            }
        }

        /** Holding ○ or PS leaves: a ring fills around the held button on the model, 1 s. */
        private fun leaveRing(c: Canvas, r0: Ds4Report, live: Boolean, now: Long) {
            val b = when {
                !live -> null
                r0.held(Button.PS) -> Button.PS
                r0.held(Button.CIRCLE) -> Button.CIRCLE
                else -> null
            }
            if (b == null) { holdAt = 0L; holdButton = null; return }
            if (b != holdButton) { holdButton = b; holdAt = now }
            val p = ((now - holdAt) / LEAVE_HOLD_MS.toFloat()).coerceIn(0f, 1f)
            if (b == Button.PS) {
                val sp = Ds4Mesh.SPOTS.first { it.button == Button.PS }
                cam.project(sp.x, mesh.topY(Ds4Mesh.Role.SHELL_TOP, sp.x, sp.z), sp.z, p2)
            } else {
                val q = mesh.part(Ds4Mesh.Role.CIRCLE)
                cam.project(q.centre(0), q.max[1], q.centre(2), p2)
            }
            val x = p2[0]; val y = p2[1]
            line.strokeWidth = Design.STROKE
            line.color = Design.FAINT
            c.drawCircle(x, y, 34f, line)
            line.color = accent
            r.set(x - 34, y - 34, x + 34, y + 34)
            c.drawArc(r, -90f, 360f * p, false, line)
            if (p >= 1f) finish()
        }

        /** Bottom centre: one dot per button (lit once tried), and one line: the hint or the count. */
        private fun checklist(c: Canvas, live: Boolean, now: Long) {
            val all = Button.entries
            val tried = all.count { seen and it.bit != 0 }
            if (live) {
                val gap = 22f
                val x0 = Design.W / 2 - gap * (all.size - 1) / 2
                for ((i, b) in all.withIndex()) {
                    fill.color = when {
                        lit[b.ordinal] > 0.02f -> accent
                        seen and b.bit != 0 -> if (tried == all.size) good else Design.TEXT
                        else -> Design.FAINT
                    }
                    c.drawCircle(x0 + i * gap, 628f, 6f, fill)
                }
            }
            val (text, color) = when {
                !live -> context.getString(R.string.pad_none) to Design.TEXT
                holdAt != 0L && now - holdAt > 250 -> context.getString(if (holdButton == Button.PS) R.string.pad_leaving else R.string.pad_leaving_circle) to Design.TEXT
                now - liveSince < 6000 || tried == 0 -> context.getString(R.string.pad_leave) to Design.DIM
                tried == all.size -> context.getString(R.string.pad_all) to good
                else -> context.getString(R.string.pad_tried, tried, all.size) to Design.DIM
            }
            pHint.color = color
            c.drawText(text, Design.W / 2, 672f, pHint)
        }
    }

    companion object {
        const val LEAVE_HOLD_MS = 1000L
        const val TRAIL = 14
        @Volatile var cached: Pair<Ds4Mesh, Ds4Lines>? = null
            private set

        /** The model and its lines, made once per process (half a megabyte, a few hundred ms). */
        fun loadMesh(ctx: Context): Pair<Ds4Mesh, Ds4Lines> = cached ?: synchronized(this) {
            cached ?: run {
                val t0 = SystemClock.elapsedRealtime()
                val mesh = Ds4Mesh(ctx.assets.open("models/ds4.mesh").use { it.readBytes() })
                val t1 = SystemClock.elapsedRealtime()
                (mesh to Ds4Lines(mesh)).also {
                    cached = it
                    io.github.bogdanr.polyorama.agent.AgentLog.add("pad: model read in ${t1 - t0} ms, lines in ${SystemClock.elapsedRealtime() - t1} ms")
                }
            }
        }
    }
}
