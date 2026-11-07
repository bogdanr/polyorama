package io.github.bogdanr.polyorama.agent.adult

import android.opengl.GLES30.*
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneView
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.agent.kinect.BodyHub
import io.github.bogdanr.polyorama.core.adult.BodyRead
import io.github.bogdanr.polyorama.core.adult.IntimacyState
import io.github.bogdanr.polyorama.core.adult.Phase
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.agent.launcher.Design
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * The adult scenes (adult plan v2, phases 4-6) on the GPU, inside the scene surface like every
 * other scene: one opaque layer, paced, slower when the SoC is hot.
 *
 * The bodies are drawn on the wall where the body lab draws them ([WallBodies]: the tracker's
 * outline through the projector calibration, moved with the body's prediction; a simulated partner
 * through the same mapping) into a small wall-space grid. Two Gaussian passes turn it into smooth
 * fields ([AdultGl.fields]) that the full-wall shaders read through bilinear filtering, so the
 * light lands on the body with continuous, soft edges.
 *
 * - **Embers of touch**: each body a living heat image in its own hue (hot core, rim light, an
 *   aura), a taut trembling thread of light between them as they close in, a white-hot seam and a
 *   bloom when they touch, heat left by hands and by earlier touches.
 * - **Skin light**: light only on the bodies, mapped through the Kinect-projector calibration by a
 *   mesh per body: slow bands that stroke them, an oily sheen with glinting droplets, a lace that
 *   dissolves as the level rises, the partner's hand trail, a hot spot where they touch.
 * - **Crescendo**: slow folds of warm silk across all walls that breathe with the heartbeat,
 *   build -> peak (a warm surge over seconds, never a strobe) -> afterglow of falling embers.
 *
 * Side walls (no grid) draw from the shared [IntimacyState]: backdrop, glow, embers, blooms.
 * Locked, or the child rule on: black.
 */
class AdultDraw : SceneDraw {
    private val gl = AdultGl()
    private val rnd = Random(11)

    private var id: String? = null
    private var t0 = SystemClock.elapsedRealtime()
    private var lastDraw = 0L
    private var lastTouch = false
    private var lastTouches = 0
    private var surge = 0f

    // Headband and voice (adult-muse plan v1).
    /** Her beat phase this frame (moved on from the reading), -1 = none. */
    private var beatPh = -1f
    /** The partner's heat 0..1 (her pulse rise), eased; and the band's weight. */
    private var heat = 0f
    private var lastSparks = 0
    private var lastVoice = 0
    // Rings: wall x, y (px), start s, accent index.
    private val rings = ArrayList<FloatArray>()
    private val ringPts = FloatArray(2 * (RING_SEG + 1))

    // Blooms: wall x, y (canvas px, y down), start s. Heat marks: wall x, y (0..1), start s.
    private val blooms = ArrayList<FloatArray>()
    private val marks = ArrayList<FloatArray>()
    // Particles: x, y (canvas px), vx, vy, life, max life, ramp t, size.
    private val parts = FloatArray(MAX_PARTS * 8)
    private var nParts = 0
    // Hand trails per person (A, B): wall x, y (px), t.
    private val trails = arrayOf(ArrayList<FloatArray>(), ArrayList<FloatArray>())

    /** The bodies on this wall (hero wall only). */
    private val wb = WallBodies()
    /** The adult frame and tracker frame the grid and the fields were last built from: they are
     *  rebuilt only when a new one arrives (~15 Hz), not on every drawn frame. */
    private var built: AdultHub.Frame? = null
    private var builtTrack = -1L
    private var builtMarks = -1f
    private val pts = FloatArray(2 * (THREAD_SEG + 1))
    private val q = FloatArray(3)

    override fun created() { gl.created() }

    override fun stopped() { reset(); id = null }

    private fun reset() {
        t0 = SystemClock.elapsedRealtime()
        blooms.clear(); marks.clear(); nParts = 0; surge = 0f
        rings.clear(); heat = 0f; beatPh = -1f; lastSparks = -1; lastVoice = -1
        trails[0].clear(); trails[1].clear()
        lastTouch = false; lastTouches = 0; lastDraw = 0L
        built = null; builtTrack = -1L; builtMarks = -1f
    }

    private fun bodyHub(): BodyHub? = try { AgentService.instance?.kinect?.body } catch (e: UninitializedPropertyAccessException) { null }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val def = s.def ?: return 0
        if (def.id != id) { reset(); id = def.id }
        val hub = AgentService.instance?.adultOrNull ?: return 0
        if (!hub.unlocked) return 0
        val st = hub.state
        if (st.kid) { reset(); return 0 }
        if (w <= 0 || h <= 0) return 0
        val nowE = SystemClock.elapsedRealtime()
        val dt = if (lastDraw == 0L) 0.033f else min(0.1f, (nowE - lastDraw) / 1000f)
        lastDraw = nowE
        val t = (nowE - t0) / 1000f
        val world = tS.toFloat()
        val f = hub.frame?.takeIf { nowE - it.atMs < 1500 }
        val palId = def.option(s.params, "palette")
        val bright = when (def.option(s.params, "brightness")) { "high" -> 1f; "normal" -> 0.75f; else -> 0.5f }
        // Her beat, moved on from the reading's time; the partner's body in her heat.
        beatPh = if (st.beatPhase >= 0f) ((st.beatPhase + (nowE - hub.stateAtMs) / 1000f * st.bpm / 60f) % 1f) else -1f
        heat += (st.rise / maxOf(0.01f, st.bio) * (if (st.bio > 0f) 1f else 0f) - heat) * (1f - exp(-dt / 3f))
        val partner = if (st.bio > 0f) when (st.wearer) { 1 -> 1; 2 -> 0; else -> -1 } else -1 // the row NOT wearing it
        val base = Palettes.byId(palId)
        val pal = if (partner < 0) base else Palettes.withHeat(base, partner, heat, st.bio)
        gl.ramp(palId, pal, if (partner < 0) palId else "$palId:$partner:${(heat * 48).toInt()}:${(st.bio * 12).toInt()}")

        val markLife = if (def.id == "embers") when (def.option(s.params, "marks")) { "off" -> 0f; "night" -> 90 * 60f; else -> 3 * 60f } else 0f
        marks.removeAll { markLife <= 0f || t - it[2] > markLife }

        // The bodies on this wall (hero wall only), rebuilt on a new adult or tracker frame. Marks
        // fade over minutes: with a still pair (no new frames) they are refreshed every few seconds.
        if (f != null) {
            val track = wb.snapshot(bodyHub(), nowE)
            val fresh = f !== built || track != builtTrack
            if (fresh || t - builtMarks > 3f) {
                if (fresh) wb.build(f, w, h)
                paintHeat(t, markLife, def.id == "skin" || def.id == "embers", fresh)
                gl.fields(wb.commit(), wb.gw, wb.gh)
                built = f; builtTrack = track; builtMarks = t
            }
        }

        // Touch onset: a bloom and a heat mark, where the two bodies meet on this wall.
        if (st.touch && !lastTouch) {
            val seen = f != null && wb.touchX >= 0f
            val bx = if (seen) wb.touchX else w / 2f
            val by = if (seen) wb.touchY else h * 0.75f
            blooms += floatArrayOf(bx, by, t)
            if (seen) marks += floatArrayOf(bx / w, by / h, t)
            else if (st.touchU >= 0f) marks += floatArrayOf(st.touchU, st.touchV, t)
            if (marks.size > 80) marks.removeAt(0)
        } else if (!st.touch && st.touches > lastTouches && f == null) {
            blooms += floatArrayOf(w / 2f, h * 0.8f, t) // a member saw a touch we missed between pushes
        }
        lastTouch = st.touch
        lastTouches = st.touches
        blooms.removeAll { t - it[2] > BLOOM_S }
        // A clench: a crisp ring on each body (a soft bloom on walls without them). A voice: a ring
        // at that person's head. Counters from the reading; the first frame only takes them in.
        if (lastSparks >= 0 && st.sparks > lastSparks) {
            var any = false
            if (f != null) for (b in wb.bodies) if (b.on) { rings += floatArrayOf(b.cx, b.cy, t, 2f); any = true }
            if (!any) blooms += floatArrayOf(w / 2f, h * 0.7f, t)
        }
        if (lastVoice >= 0 && st.voiceBlooms > lastVoice && st.voiceSide in 1..2 && f != null) {
            val b = wb.bodies[st.voiceSide - 1]
            if (b.on) rings += floatArrayOf(b.cx, b.cy - 0.55f * b.ppm, t, 1f)
        }
        lastSparks = st.sparks; lastVoice = st.voiceBlooms
        rings.removeAll { t - it[2] > RING_S }
        if (rings.size > 24) rings.removeAt(0)

        Gl.bindTarget()

        val lv = st.level
        val beatBack = beatEnv(st, t, 0.18f * (0.4f + 0.6f * lv))
        val back = when (def.id) {
            "crescendo" -> bright * (0.75f + 0.35f * lv)
            "skin" -> if (f != null) 0f else bright * 0.22f * (0.4f + lv)
            else -> bright * (if (f != null) 0.18f + 0.30f * lv else 0.35f + 0.40f * lv)
        }
        // The peak: a slow warm surge (seconds, never a flash).
        val peakSurge = def.id == "crescendo" || def.id == "embers" || (def.id == "skin" && f == null)
        val want = if (peakSurge && st.phase == Phase.PEAK) 0.30f else 0f
        surge += (want - surge) * (1f - exp(-dt / 2.5f))
        if (back > 0.002f || surge > 0.002f) {
            gl.backdrop(w, h) { p ->
                glUniform1f(gl.u(p, "u_t"), world)
                glUniform1f(gl.u(p, "u_lv"), lv)
                glUniform1f(gl.u(p, "u_amt"), back)
                glUniform1f(gl.u(p, "u_beat"), beatBack)
                glUniform1f(gl.u(p, "u_surge"), surge * bright)
                glUniform1f(gl.u(p, "u_x0"), s.x0.toFloat())
                glUniform1f(gl.u(p, "u_span"), s.span.toFloat())
                glUniform1f(gl.u(p, "u_aspect"), w.toFloat() / h)
            }
        }

        gl.beginGlow(h)
        when (def.id) {
            "embers" -> embers(def, s, st, f, pal, bright, t, dt, w, h)
            "skin" -> skin(def, s, st, f, pal, bright, t, dt, w, h)
            else -> crescendo(st, pal, bright, t, dt, w, h)
        }
        drawRings(t, bright)
        teaseRing(st, w, h)
        gl.flushGlow(w, h)
        gl.vignette(w, h)
        return 1
    }

    // ---- The grid (wall space): r = A, g = B, b = hand heat on the other's body, a = heat marks ---

    /**
     * Fills the b and a channels of [wb]'s grid (r and g = the bodies, from [WallBodies.build]):
     * each partner's hands over the last seconds glowing on the OTHER's body, and the heat marks.
     */
    private fun paintHeat(t: Float, markLife: Float, hands: Boolean, fresh: Boolean) {
        val g = wb.bytes; val gw = wb.gw; val gh = wb.gh; val sc = wb.sc
        for (i in 0 until gw * gh) { g[i * 4 + 2] = 0; g[i * 4 + 3] = 0 }
        if (hands) for (li in 0..1) {
            val b = wb.bodies[li]
            val tr = trails[li]
            if (!b.on) { tr.clear(); continue }
            if (fresh) for (k in 0..1) if (b.handOk[k]) tr += floatArrayOf(b.hands[k * 2], b.hands[k * 2 + 1], t)
            while (tr.isNotEmpty() && t - tr[0][2] > TRAIL_S) tr.removeAt(0)
            while (tr.size > TRAIL_MAX) tr.removeAt(0)
            val other = 1 - li
            if (!wb.bodies[other].on) continue
            // A hand's reach on the skin: ~9 cm, in grid cells at that body's scale.
            val rad = max(2f, 0.09f * wb.bodies[other].ppm * sc)
            val ri = rad.toInt() + 1
            for (q in tr) {
                val k = 1f - (t - q[2]) / TRAIL_S
                val cx = q[0] * sc; val cy = q[1] * sc
                for (dy in -ri..ri) for (dx in -ri..ri) {
                    val x = (cx + dx).toInt(); val y = (cy + dy).toInt()
                    if (x !in 0 until gw || y !in 0 until gh) continue
                    val o = (y * gw + x) * 4
                    val cover = g[o + other].toInt() and 255
                    if (cover < 80) continue
                    val fall = 1f - hypot(dx.toFloat(), dy.toFloat()) / rad
                    if (fall > 0f) g[o + 2] = maxByte(g[o + 2], k * fall * cover / 255f)
                }
            }
        }
        // Heat marks: soft discs (~6 % of the wall) that fade over their life.
        if (markLife > 0f) {
            val rad = gw * 0.06f
            val ri = rad.toInt() + 1
            for (m in marks) {
                val k = 1f - (t - m[2]) / markLife
                val cx = m[0] * gw; val cy = m[1] * gh
                for (dy in -ri..ri) for (dx in -ri..ri) {
                    val x = (cx + dx).toInt(); val y = (cy + dy).toInt()
                    if (x !in 0 until gw || y !in 0 until gh) continue
                    val fall = 1f - hypot(dx.toFloat(), dy.toFloat()) / rad
                    if (fall > 0f) { val o = (y * gw + x) * 4 + 3; g[o] = maxByte(g[o], k * fall) }
                }
            }
        }
    }

    private fun maxByte(cur: Byte, v: Float): Byte {
        val k = (v * 255f).toInt().coerceIn(0, 255)
        return if (k > (cur.toInt() and 255)) k.toByte() else cur
    }

    // ---- Embers of touch ------------------------------------------------------------------------

    private fun embers(def: SceneDef, s: SceneSnap, st: IntimacyState, f: AdultHub.Frame?, pal: Palettes.Pair, bright: Float, t: Float, dt: Float, w: Int, h: Int) {
        val lv = st.level
        if (f == null) {
            sideGlow(st, pal, bright, t, w, h)
            sideMarks(pal, bright, t, w, h, if (def.option(s.params, "marks") == "night") 90 * 60f else 3 * 60f)
            particles(st, pal, bright, dt, w, h, rising = true, rate = 2f + 26f * lv + 3f * st.touches)
            blooms(pal, bright, t, w)
            return
        }
        val r = f.read
        // The bodies: one pass over the whole wall (the fields are in wall space), additive.
        val p = gl.progEmbers
        glUseProgram(p)
        gl.bindTex(p, "u_n", 0, gl.narrow)
        gl.bindTex(p, "u_w", 1, gl.wide)
        gl.bindTex(p, "u_ramp", 2, gl.rampTex)
        glUniform1f(gl.u(p, "u_t"), t)
        glUniform1f(gl.u(p, "u_lv"), lv)
        glUniform1f(gl.u(p, "u_bright"), bright)
        glUniform1f(gl.u(p, "u_beat"), beatEnv(st, t, 0.12f + 0.10f * lv))
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        gl.quad(p, 0f, 0f, w.toFloat(), h.toFloat(), w, h)
        glDisable(GL_BLEND)
        if (def.option(s.params, "thread") == "on") thread(st, r, pal, bright, t)
        touchGlow(st, pal, bright, t)
        blooms(pal, bright, t, w)
        particles(st, pal, bright, dt, w, h, rising = true, rate = 1f + 10f * lv)
    }

    /** The taut thread between the closest points of their outlines; trembles more as it tightens. */
    private fun thread(st: IntimacyState, r: BodyRead, pal: Palettes.Pair, bright: Float, t: Float) {
        val a = r.nearA ?: return; val b = r.nearB ?: return
        if (st.touch || st.tension < 0.05f) return
        if (!wb.bodies[0].on || !wb.bodies[1].on) return
        // The closest image points, on the wall through the same mapping as the bodies.
        if (!wb.imageToWall((a[0] + 0.5f) / r.w, (a[1] + 0.5f) / r.h, wb.bodies[0].depth, q)) return
        val x0 = q[0]; val y0 = q[1]
        if (!wb.imageToWall((b[0] + 0.5f) / r.w, (b[1] + 0.5f) / r.h, wb.bodies[1].depth, q)) return
        val x1 = q[0]; val y1 = q[1]
        val len = hypot(x1 - x0, y1 - y0).coerceAtLeast(1f)
        val nx = -(y1 - y0) / len; val ny = (x1 - x0) / len
        val k = st.tension
        val amp = (4f + 10f * k) * sin(t * 2f * PI.toFloat() * (3f + 6f * k)) + 3f * sin(t * 23f)
        val sag = len * 0.12f * (1f - k) // slack when far, taut when close
        val mx = (x0 + x1) / 2f + nx * (amp + sag); val my = (y0 + y1) / 2f + ny * (amp + sag)
        for (i in 0..THREAD_SEG) {
            val u = i / THREAD_SEG.toFloat()
            pts[i * 2] = (1 - u) * (1 - u) * x0 + 2 * (1 - u) * u * mx + u * u * x1
            pts[i * 2 + 1] = (1 - u) * (1 - u) * y0 + 2 * (1 - u) * u * my + u * u * y1
        }
        gl.ribbon(pts, THREAD_SEG + 1, 30f, pal.a.at(0.55f + 0.4f * k), 0.22f * k * bright)
        gl.ribbon(pts, THREAD_SEG + 1, 11f, pal.a.at(0.75f + 0.2f * k), 0.45f * k * bright)
        gl.ribbon(pts, THREAD_SEG + 1, 3.5f, pal.a.at(0.95f + 0.05f * k), 0.95f * k * bright)
        // Sparks running both ways along it.
        for (i in 0 until 4) {
            val u = ((t * (0.35f + 0.4f * k) + i / 4f) % 1f).let { if (i % 2 == 0) it else 1f - it }
            val qx = (1 - u) * (1 - u) * x0 + 2 * (1 - u) * u * mx + u * u * x1
            val qy = (1 - u) * (1 - u) * y0 + 2 * (1 - u) * u * my + u * u * y1
            gl.disc(qx, qy, 16f + 20f * k, pal.a.at(0.97f), 0.85f * k * bright)
        }
    }

    /** While they hold each other: a glow where their bodies meet on the wall, pulsing with the heartbeat. */
    private fun touchGlow(st: IntimacyState, pal: Palettes.Pair, bright: Float, t: Float) {
        if (!st.touch || wb.touchX < 0f) return
        val grow = min(1f, st.touchAgeS / 20f)
        val rad = (110f + 180f * grow) * (0.9f + 0.2f * beatEnv(st, t, 1f))
        gl.disc(wb.touchX, wb.touchY, rad, pal.a.at(0.8f + 0.2f * st.level), 0.8f * bright)
    }

    private fun blooms(pal: Palettes.Pair, bright: Float, t: Float, w: Int) {
        for (b in blooms) {
            val k = (t - b[2]) / BLOOM_S
            gl.disc(b[0], b[1], 60f + w * 0.7f * smooth(k), pal.b.at(0.85f - 0.3f * k), 0.9f * bright * (1f - k).pow(1.6f))
        }
    }

    /** Side walls: the marks as low warm patches along the floor, so the room gets hotter. */
    private fun sideMarks(pal: Palettes.Pair, bright: Float, t: Float, w: Int, h: Int, life: Float) {
        for (m in marks) {
            val k = 1f - (t - m[2]) / life
            if (k <= 0f) continue
            gl.disc(m[0] * w, h * (0.4f + 0.5f * m[1]), 90f + 70f * k, pal.a.at(0.45f + 0.2f * k), 0.45f * bright * k)
        }
    }

    // ---- Skin light -----------------------------------------------------------------------------

    private fun skin(def: SceneDef, s: SceneSnap, st: IntimacyState, f: AdultHub.Frame?, pal: Palettes.Pair, bright: Float, t: Float, dt: Float, w: Int, h: Int) {
        if (f == null) {
            // Side walls stay dark: a faint breathing glow, so the light belongs to the bodies.
            sideGlow(st, pal, bright * 0.45f, t, w, h)
            blooms(pal, bright * 0.6f, t, w)
            return
        }
        val lv = st.level
        val lace = def.option(s.params, "lace")
        val sheen = def.option(s.params, "sheen")
        val p = gl.progSkin
        glUseProgram(p)
        gl.bindTex(p, "u_n", 0, gl.narrow)
        gl.bindTex(p, "u_ramp", 2, gl.rampTex)
        glUniform1f(gl.u(p, "u_t"), t)
        glUniform1f(gl.u(p, "u_lv"), lv)
        glUniform1f(gl.u(p, "u_bright"), bright)
        glUniform1f(gl.u(p, "u_beat"), beatEnv(st, t, 1f))
        // The lace is whole at rest and burns away in patches as the level rises (gone at 0.8).
        glUniform1f(gl.u(p, "u_lace"), if (lace == "off") 0f else (1f - lv / 0.8f).coerceIn(0f, 1f))
        glUniform1f(gl.u(p, "u_net"), if (lace == "net") 1f else 0f)
        glUniform1f(gl.u(p, "u_sheen"), when (sheen) { "wet" -> 0.40f; "soft" -> 0.20f; else -> 0f })
        glUniform1f(gl.u(p, "u_drop"), when (sheen) { "wet" -> 0.05f + 0.20f * lv; "soft" -> 0.02f + 0.08f * lv; else -> 0f })
        val touching = st.touch && wb.touchX >= 0f
        glUniform3f(gl.u(p, "u_touch"), if (touching) wb.touchX / w else -1f, if (touching) wb.touchY / h else -1f, if (touching) 1f else 0f)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        for (i in 0..1) {
            val b = wb.bodies[i]
            if (!b.on) continue
            glUseProgram(p)
            glUniform4f(gl.u(p, "u_chan"), if (i == 0) 1f else 0f, if (i == 1) 1f else 0f, 0f, 0f)
            glUniform1f(gl.u(p, "u_row"), if (i == 0) 0.25f else 0.75f)
            glUniform3f(gl.u(p, "u_body"), b.cx, b.cy, b.ppm.coerceAtLeast(20f))
            gl.quad(p, 0f, 0f, w.toFloat(), h.toFloat(), w, h)
        }
        glDisable(GL_BLEND)
        blooms(pal, bright * 0.5f, t, w)
    }

    // ---- Crescendo ------------------------------------------------------------------------------

    private fun crescendo(st: IntimacyState, pal: Palettes.Pair, bright: Float, t: Float, dt: Float, w: Int, h: Int) {
        val lv = st.level
        // The heartbeat as a low warm swell from the floor, always there, even at rest.
        val env = beatEnv(st, t, 0.35f)
        gl.disc(w / 2f, h * 1.1f, w * (0.65f + 0.25f * lv), pal.a.at(0.45f + 0.4f * lv), bright * (0.35f + 0.45f * lv) * env)
        val after = st.phase == Phase.AFTERGLOW
        particles(st, pal, bright, dt, w, h, rising = !after, rate = if (after) 18f else 4f + 22f * lv)
        blooms(pal, bright * 0.7f, t, w)
    }

    // ---- Shared pieces --------------------------------------------------------------------------

    /** A wall without the grid: a breathing glow from below that warms with the level. */
    private fun sideGlow(st: IntimacyState, pal: Palettes.Pair, bright: Float, t: Float, w: Int, h: Int) {
        val lv = st.level
        val env = beatEnv(st, t, 0.2f)
        gl.disc(w / 2f, h * 1.05f, w * (0.6f + 0.35f * lv), pal.a.at(0.35f + 0.5f * lv),
            bright * (0.18f + 0.45f * lv + 0.3f * st.tension) * env)
        if (st.touch) gl.disc(w / 2f, h * 0.9f, w * 0.4f, pal.b.at(0.8f), 0.6f * bright * env)
    }

    /** Embers: rising (warming up) or drifting down (afterglow); soft glowing points. */
    private fun particles(st: IntimacyState, pal: Palettes.Pair, bright: Float, dt: Float, w: Int, h: Int, rising: Boolean, rate: Float) {
        var spawn = rate * dt
        while (spawn > 0f && nParts < MAX_PARTS) {
            if (spawn < 1f && rnd.nextFloat() > spawn) break
            spawn -= 1f
            val o = nParts * 8
            parts[o] = rnd.nextFloat() * w
            parts[o + 1] = if (rising) h + 10f else -10f + rnd.nextFloat() * h * 0.3f
            parts[o + 2] = (rnd.nextFloat() - 0.5f) * 14f
            parts[o + 3] = if (rising) -(18f + rnd.nextFloat() * 40f) * (0.7f + st.level) else 10f + rnd.nextFloat() * 14f
            val life = 4f + rnd.nextFloat() * 6f
            parts[o + 4] = life; parts[o + 5] = life
            parts[o + 6] = 0.55f + 0.42f * rnd.nextFloat()
            parts[o + 7] = 1.5f + rnd.nextFloat() * 3.5f
            nParts++
        }
        var i = 0
        while (i < nParts) {
            val o = i * 8
            parts[o + 4] -= dt
            if (parts[o + 4] <= 0f || parts[o + 1] < -20f || parts[o + 1] > h + 20f) {
                System.arraycopy(parts, (nParts - 1) * 8, parts, o, 8)
                nParts--
                continue
            }
            parts[o] += (parts[o + 2] + 9f * sin(parts[o + 1] / 60f)) * dt
            parts[o + 1] += parts[o + 3] * dt
            val k = parts[o + 4] / parts[o + 5]
            val a = bright * sin(PI.toFloat() * k)
            gl.disc(parts[o], parts[o + 1], parts[o + 7] * 3f, pal.a.at(parts[o + 6]), a)
            i++
        }
    }

    /** Expanding crisp rings (clench sparks, voice), eased out over [RING_S]. */
    private fun drawRings(t: Float, bright: Float) {
        for (r in rings) {
            val k = ((t - r[2]) / RING_S).coerceIn(0f, 1f)
            val e = 1f - (1f - k) * (1f - k) // ease-out
            val rad = 40f + 170f * e
            for (i in 0..RING_SEG) {
                val a = i * 2f * PI.toFloat() / RING_SEG
                ringPts[i * 2] = r[0] + rad * cos(a); ringPts[i * 2 + 1] = r[1] + rad * sin(a)
            }
            gl.ribbon(ringPts, RING_SEG + 1, 3f, Design.accent(r[3].toInt()), bright * (1f - k))
        }
    }

    /** Tease (the owner's toggle): a small, quiet arc in the corner filling as she nears the threshold. */
    private fun teaseRing(st: IntimacyState, w: Int, h: Int) {
        if (st.teaseNear <= 0.02f && st.teaseHold <= 0.02f) return
        val k = w / Design.W
        val rad = 30f * k
        val cx = w - Design.SAFE * k - rad; val cy = h - Design.SAFE * k - rad
        val n = (RING_SEG * st.teaseNear.coerceIn(0f, 1f)).toInt().coerceAtLeast(2)
        for (i in 0..n) {
            val a = -PI.toFloat() / 2f + i * 2f * PI.toFloat() / RING_SEG
            ringPts[i * 2] = cx + rad * cos(a); ringPts[i * 2 + 1] = cy + rad * sin(a)
        }
        val col = if (st.teaseHold > 0.5f) Design.accent(4) else Design.FAINT
        gl.ribbon(ringPts, n + 1, 2f * k, col, 0.8f)
    }

    /** Heartbeat envelope 1 - [depth] .. 1: lub at the beat, dub a fifth of the period later. */
    private fun beatEnv(st: IntimacyState, t: Float, depth: Float): Float {
        val period = 60f / st.bpm.coerceIn(40f, 140f)
        val ph = if (beatPh >= 0f) beatPh else (t % period) / period
        val lub = exp(-ph * 12f)
        val dub = if (ph >= 0.22f) 0.7f * exp(-(ph - 0.22f) * 12f) else 0f
        return 1f - depth + depth * min(1f, lub + dub)
    }

    private fun smooth(k: Float) = k * k * (3f - 2f * k)

    companion object {
        const val MAX_PARTS = 320
        const val BLOOM_S = 4f
        const val TRAIL_S = 4f
        /** Hand points kept per person (4 s of frames, two hands). */
        const val TRAIL_MAX = 140
        const val THREAD_SEG = 24
        const val RING_SEG = 48
        const val RING_S = 1.4f
    }
}

/** The heat palettes (art direction 1): black -> oxblood -> crimson -> magenta -> amber -> near-white. */
object Palettes {
    open class Ramp(private vararg val stops: Int) {
        open fun at(k: Float): Int {
            val x = k.coerceIn(0f, 1f) * (stops.size - 1)
            val i = min(stops.size - 2, x.toInt())
            val f = x - i
            val a = stops[i]; val b = stops[i + 1]
            fun ch(s: Int) = ((((a shr s) and 255) * (1 - f) + ((b shr s) and 255) * f).toInt() and 255) shl s
            return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
        }
    }

    /** Person A's ramp and person B's (a companion hue, so two bodies read as two). */
    class Pair(val a: Ramp, val b: Ramp)

    private val EMBER = Ramp(0x000000, 0x3A0505, 0x8C0A14, 0xD81B60, 0xFF8F3A, 0xFFF0D8)
    private val ROSE = Ramp(0x000000, 0x2B0718, 0x7A1040, 0xE0457B, 0xFFB199, 0xFFF1EA)
    private val VIOLET = Ramp(0x000000, 0x12052B, 0x4A0F7A, 0xB026C9, 0xFF6FAE, 0xFFE8F4)
    private val GOLD = Ramp(0x000000, 0x2A1300, 0x7A3A00, 0xD47A12, 0xFFC35A, 0xFFF6DC)
    /** Warm white candlelight (~2200 K): flattering on skin, the least "coloured". */
    private val CANDLE = Ramp(0x000000, 0x2A1206, 0x7A4420, 0xD08A52, 0xFFC99A, 0xFFF4E8)

    /** A heat ramp in one accent: black, deepening, the accent, then toward white (no grey). */
    private fun accentRamp(c: Int): Ramp {
        fun sc(k: Float) = (((c shr 16 and 255) * k).toInt().coerceIn(0, 255) shl 16) or
            (((c shr 8 and 255) * k).toInt().coerceIn(0, 255) shl 8) or ((c and 255) * k).toInt().coerceIn(0, 255)
        fun toWhite(k: Float) = ((((c shr 16 and 255) + (255 - (c shr 16 and 255)) * k).toInt()) shl 16) or
            ((((c shr 8 and 255) + (255 - (c shr 8 and 255)) * k).toInt()) shl 8) or ((c and 255) + (255 - (c and 255)) * k).toInt()
        return Ramp(0x000000, sc(0.22f), sc(0.55f), c and 0xFFFFFF, toWhite(0.45f), toWhite(0.85f))
    }
    private val HEAT_CALM by lazy { accentRamp(io.github.bogdanr.polyorama.agent.launcher.Design.accent(4)) }
    private val HEAT_RISE by lazy { accentRamp(io.github.bogdanr.polyorama.agent.launcher.Design.accent(1)) }
    private val HEAT_HIGH by lazy { accentRamp(io.github.bogdanr.polyorama.agent.launcher.Design.accent(2)) }

    /** Two ramps mixed: [k] 0 = [x], 1 = [y]. */
    private class Mix2(val x: Ramp, val y: Ramp, val k: Float) : Ramp() {
        override fun at(k: Float): Int {
            val a = x.at(k); val b = y.at(k); val f = this.k.coerceIn(0f, 1f)
            fun ch(s: Int) = ((((a shr s) and 255) * (1 - f) + ((b shr s) and 255) * f).toInt() and 255) shl s
            return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
        }
    }

    /** [base] with person [row] (0 = A, 1 = B) lit in her heat: violet calm, amber rising, magenta high; mixed in by [weight]. */
    fun withHeat(base: Pair, row: Int, heat: Float, weight: Float): Pair {
        val h = heat.coerceIn(0f, 1f)
        val heatRamp = if (h < 0.5f) Mix2(HEAT_CALM, HEAT_RISE, h / 0.5f) else Mix2(HEAT_RISE, HEAT_HIGH, (h - 0.5f) / 0.5f)
        val orig = if (row == 0) base.a else base.b
        val lit = Mix2(orig, heatRamp, weight.coerceIn(0f, 1f))
        return if (row == 0) Pair(lit, base.b) else Pair(base.a, lit)
    }

    fun byId(id: String): Pair = when (id) {
        "rose" -> Pair(ROSE, VIOLET)
        "violet" -> Pair(VIOLET, ROSE)
        "gold" -> Pair(GOLD, EMBER)
        "candle" -> Pair(CANDLE, GOLD)
        else -> Pair(EMBER, ROSE)
    }
}
