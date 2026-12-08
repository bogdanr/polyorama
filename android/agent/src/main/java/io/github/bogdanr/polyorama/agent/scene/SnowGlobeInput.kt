package io.github.bogdanr.polyorama.agent.scene

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.gamepad.PadLink
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import io.github.bogdanr.polyorama.core.gamepad.Ds4Report
import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.room.Kind
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The Snow Globe's hands (plan snow-globe v1, SG8): while it runs on this wall, a DualShock connected here and the
 * Kinect (on the unit that has one) become cues that every wall plays at once ([SnowGlobe.Cue], replicated through
 * [io.github.bogdanr.polyorama.agent.launcher.Cluster.sceneCue]).
 *
 *  - **Shake the pad** (or **jump** in front of the Kinect): the globe is shaken, the snow whirls up all round.
 *  - **Triangle** (or **both hands up**): Santa's sleigh comes now (not twice within a minute).
 *  - **Square** (or a **clap**): a shooting star.
 *  - **R2** (or a **throw**): a firework, where the pad points (where the ball was thrown).
 *  - **L2**: the village lights twinkle and golden sparks rise.
 *
 * The pad answers here: its lightbar glows the colour of what plays, and it rumbles with the shake and the booms.
 * The navigation buttons (cross, circle, the D-pad, options) stay the remote's.
 */
object SnowGlobeInput {
    @Volatile private var snap: SceneSnap? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile private var kinect: BodyHub.Listener? = null
    private val last = LongArray(SnowGlobe.Cue.values().size + 1)

    /** Every frame's state from [SceneView.play]: starts with the Snow Globe on a wall, stops with anything else. */
    fun play(s: SceneSnap?) {
        snap = s
        val want = s?.def?.id == Scenes.SNOWGLOBE.id && s.surface == Kind.WALL
        if (want && !running) start() else if (!want && running) stop()
    }

    fun stop() = synchronized(this) {
        if (!running) return
        running = false
        thread?.interrupt(); thread = null
        val svc = AgentService.instance ?: return
        kinect?.let { k -> try { svc.kinect.body.unlisten(k) } catch (e: Exception) { } }
        kinect = null
        try { svc.pads.lightRgb = PAD_RGB; svc.pads.weak = 0f; svc.pads.strong = 0f; svc.pads.release() } catch (e: Exception) { }
    }

    private fun start() = synchronized(this) {
        if (running) return
        val svc = AgentService.instance ?: return
        running = true
        try { svc.pads.hold() } catch (e: Exception) { AgentLog.add("snowglobe: pad: ${e.message}") }
        thread = Thread({ loop() }, "snowglobe-input").apply { isDaemon = true; start() }
    }

    /**
     * Asks every wall to play [cue] now (from the pad, the Kinect or `POST /api/snowglobe/cue`). Refused when the same
     * cue came less than its gap ago, or a sleigh is already in the sky.
     */
    fun cue(cue: SnowGlobe.Cue, value: Int = 0): Boolean {
        val svc = AgentService.instance ?: return false
        val now = SystemClock.elapsedRealtime()
        if (now - last[cue.ordinal] < GAP_MS[cue.ordinal]) return false
        if (cue == SnowGlobe.Cue.SLEIGH && sleighFlying(svc.showMs())) return false
        last[cue.ordinal] = now
        svc.cluster.sceneCue(Scenes.SNOWGLOBE.id, cue.code.toLong(), value)
        AgentLog.add("snowglobe: cue ${cue.name.lowercase()} $value")
        return true
    }

    private fun sleighFlying(showMs: Long): Boolean {
        val s = snap ?: return false
        val tS = (showMs - s.t0Ms) / 1000.0
        val cued = SnowGlobe.cued(s.pace, s.t0Ms, tS)
        if (cued?.cue == SnowGlobe.Cue.SLEIGH) return true
        val occ = SnowGlobe.occasion(SnowGlobe.OCCASIONS.getOrElse(s.params.getOrElse(SnowGlobe.OCCASION) { 0 }) { "auto" }, showMs, java.util.TimeZone.getDefault())
        return SnowGlobe.moment(s.seed, occ, s.params.getOrElse(SnowGlobe.MOMENTS) { 0 }.coerceIn(0, 1), tS)?.moment == SnowGlobe.Moment.SLEIGH
    }

    // ---- The Kinect (its feed thread: short) ------------------------------------------------------

    private fun body(e: BodyEvent) {
        if (e.conf < 0.5f) return
        when (e.kind) {
            BodyEvent.Kind.JUMP -> if (e.value > 0.06f) cue(SnowGlobe.Cue.SHAKE, (400 + e.value * 2400).toInt().coerceIn(300, 1000))
            BodyEvent.Kind.HANDS_UP -> if (!cue(SnowGlobe.Cue.SLEIGH)) cue(SnowGlobe.Cue.SPARKLE)
            BodyEvent.Kind.CLAP -> cue(SnowGlobe.Cue.STAR)
            BodyEvent.Kind.THROW -> {
                // Room axes: x along the front wall (+ right), z towards it: 0 = the front wall, + = to the right.
                val v = e.vec ?: return
                cue(SnowGlobe.Cue.FIREWORK, turn(atan2(v[0].toDouble(), v[2].toDouble())))
            }
            else -> {}
        }
    }

    /** An azimuth as the cue's value: thousandths of a turn, 1..1000 (0 means "anywhere"). */
    private fun turn(az: Double): Int = (Math.floorMod(Math.round(az / (2 * PI) * 1000), 1000L).toInt()).coerceAtLeast(1)

    // ---- The pad ----------------------------------------------------------------------------------

    private fun loop() {
        val svc = AgentService.instance ?: return
        val pad = PadLink.Snap()
        var held = 0
        var r2 = false; var l2 = false
        val dev = FloatArray(48); val devAt = LongArray(48); var di = 0
        var lastKinectLease = 0L
        try {
            while (running) {
                SystemClock.sleep(16)
                val now = SystemClock.elapsedRealtime()
                // The Kinect: only a unit with one plugged in listens (the others would wake a feed that isn't there);
                // it idles without a reader, so keep it awake while the globe runs.
                if (now - lastKinectLease > 1000) {
                    lastKinectLease = now
                    try {
                        val kb = svc.kinect
                        if (kinect == null && kb.enabled && kb.state?.optBoolean("present") == true) synchronized(this) {
                            if (running && kinect == null) {
                                val l = BodyHub.Listener { _, events -> for (e in events) body(e) }
                                kb.body.listen(l)
                                kinect = l
                            }
                        }
                        if (kinect != null) kb.body.lease(2500)
                    } catch (e: Exception) { }
                }
                svc.pads.snapshot(pad)
                if (!pad.live || now - pad.atMs > 1500) { held = 0; continue }
                val r = pad.r
                // Edges: a press, not a hold.
                fun pressed(b: Ds4Report.Button): Boolean {
                    val bit = 1 shl b.ordinal
                    val on = r.held(b)
                    val was = held and bit != 0
                    held = if (on) held or bit else held and bit.inv()
                    return on && !was
                }
                if (pressed(Ds4Report.Button.TRIANGLE)) cue(SnowGlobe.Cue.SLEIGH)
                if (pressed(Ds4Report.Button.SQUARE)) cue(SnowGlobe.Cue.STAR, if (pad.calibrated) turn(-Math.toRadians(pad.yaw)) else 0)
                if (r.r2 > 0.7f && !r2) cue(SnowGlobe.Cue.FIREWORK, if (pad.calibrated) turn(-Math.toRadians(pad.yaw)) else 0)
                r2 = r.r2 > 0.4f && (r2 || r.r2 > 0.7f)
                if (r.l2 > 0.7f && !l2) cue(SnowGlobe.Cue.SPARKLE)
                l2 = r.l2 > 0.4f && (l2 || r.l2 > 0.7f)
                // A shake: the acceleration far from 1 g, again and again, within half a second.
                val a = sqrt(r.accel[0] * r.accel[0] + r.accel[1] * r.accel[1] + r.accel[2] * r.accel[2])
                dev[di] = abs(a - 1f); devAt[di] = now; di = (di + 1) % dev.size
                var energy = 0f; var peaks = 0
                for (k in dev.indices) if (now - devAt[k] < 600) { if (dev[k] > 0.6f) energy += dev[k]; if (dev[k] > 1.3f) peaks++ }
                if (peaks >= 3 && energy > 5f && cue(SnowGlobe.Cue.SHAKE, (300 + energy * 50).toInt().coerceIn(300, 1000))) {
                    dev.fill(0f)
                }
                feel(svc, now)
            }
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            AgentLog.add("snowglobe: input: ${e.message}")
        }
    }

    /** The lightbar and the motors follow what plays (every wall's cue, whoever asked). */
    private fun feel(svc: AgentService, now: Long) {
        val s = snap ?: return
        val tS = (svc.showMs() - s.t0Ms) / 1000.0
        val c = SnowGlobe.cued(s.pace, s.t0Ms, tS)
        var rgb = DEFAULT_RGB; var weak = 0f; var strong = 0f
        if (c != null) {
            val d = c.p * c.cue.durS
            when (c.cue) {
                SnowGlobe.Cue.SHAKE -> {
                    val k = (1 - d / 2.5).coerceIn(0.0, 1.0).toFloat()
                    strong = 0.75f * k * k * (c.value / 1000f).coerceIn(0.3f, 1f)
                    rgb = blend(DEFAULT_RGB, 0xFFFFFF, (1 - d / 4.0).coerceIn(0.0, 1.0).toFloat())
                }
                SnowGlobe.Cue.SLEIGH -> {
                    rgb = 0xFF2010
                    // The bells: little pulses as it comes in.
                    if (d < 3.0) weak = if ((d * 8).toInt() % 2 == 0) 0.18f else 0f
                }
                SnowGlobe.Cue.FIREWORK -> {
                    if (d < 0.18) weak = 0.45f
                    // The burst comes about two seconds up; its boom a little after.
                    if (d in 2.3..2.5) strong = 0.9f
                    rgb = if (d > 2.0 && d < 4.5) 0xFFC060 else DEFAULT_RGB
                }
                SnowGlobe.Cue.STAR -> rgb = blend(DEFAULT_RGB, 0xC0D8FF, kotlin.math.sin(PI * c.p).toFloat())
                SnowGlobe.Cue.SPARKLE -> rgb = blend(DEFAULT_RGB, 0xFFD040, kotlin.math.sin(PI * c.p).toFloat())
            }
        }
        svc.pads.lightRgb = rgb; svc.pads.weak = weak; svc.pads.strong = strong
    }

    private fun blend(a: Int, b: Int, k: Float): Int {
        fun ch(sh: Int) = ((a shr sh and 255) * (1 - k) + (b shr sh and 255) * k).toInt().coerceIn(0, 255) shl sh
        return ch(16) or ch(8) or ch(0)
    }

    /** The pad's own colour (PadLink's), given back when the globe stops. */
    private const val PAD_RGB = 0x3FD8E8

    /** Warm candlelight: the globe's colour on the pad. */
    private const val DEFAULT_RGB = 0xC86A14

    /** The least time between two of the same cue (ms), by [SnowGlobe.Cue] ordinal. */
    private val GAP_MS = longArrayOf(2500, 60_000, 3000, 900, 4000, 0)
}
