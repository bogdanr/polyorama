package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.scene.varmints.Appearance
import io.github.bogdanr.polyorama.core.scene.varmints.Creep
import io.github.bogdanr.polyorama.core.scene.varmints.Habitat
import io.github.bogdanr.polyorama.core.scene.varmints.Plan
import io.github.bogdanr.polyorama.core.scene.varmints.Sprite
import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSchedule
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSprites
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * City Varmints v2 (plan `2026-10-19-polyorama-city-varmints-v2`, V2): photorealistic creatures
 * as textured quads on pure black.
 *
 * The schedule ([VarmintsSchedule]) is the same pure f(seed, time) the walls already agree on: each
 * wall draws its slice of the world strip, so a creature walks from one wall onto the next with no
 * message. What changed from v1 is only the picture: instead of a white SDF silhouette, each
 * creature is a sprite rendered once in Blender from a real 3D scan (`assets/varmints/`), lit on
 * black. A species without art simply does not appear yet — that is how the roster rolls out one
 * species at a time.
 *
 * Real size, not design size: a sprite carries its real width and height in metres, and the wall
 * is [PX_PER_M] px per metre (a 2 m design wall). A rat is therefore a rat on any wall. (The
 * "close to the lamp" giants were dropped, owner 2026-10-29: blown up, a photo stops looking
 * like anything.)
 *
 * Alive, not a sticker (owner, 2026-10-28: "they just slide across the screen, the rat even goes
 * backwards"). The scans have no rig, so the body moves in the shader: a profile walker swings its
 * legs with the distance covered, bounds, sways its tail, and while it stops it lifts its head and
 * twitches its nose; a sprite seen from above or the front turns to its heading, and a flyer beats
 * its wings by foreshortening them. The schedule supplies the stop-and-go rhythm ([Appearance.move]).
 */
class VarmintsDraw(private val ctx: Context) : SceneDraw {
    /** The creatures on screen anywhere in the room (wall widths): the phone follows them. */
    @Volatile private var lastInterest = EMPTY_INTEREST
    override val interest: DoubleArray get() = lastInterest

    private val def = Scenes.VARMINTS

    private var prog = 0
    private var lineProg = 0
    private var vao = 0
    private val uf = HashMap<String, Int>()
    private val ul = HashMap<String, Int>()

    private var sprites: List<Sprite> = emptyList()
    private var bySpecies: Map<String, Sprite> = emptyMap()
    /** file -> GL texture (0 = failed to decode; never retried). */
    private val textures = HashMap<String, Int>()
    /** file -> where the body is across each of [ROWS] rows of the picture (centre, half width). */
    private val bodies = HashMap<String, FloatArray>()
    private var loaded = false

    /** Back to front: a big creature covers the small ones, not the other way round. */
    private class Quad(
        val x: Double, val y: Double, val wPx: Double, val hPx: Double,
        val flip: Double, val rot: Double, val alpha: Double, val lod: Float,
        val tex: Int, val frame: Int, val frames: Int,
        val ax: Float, val ay: Float,
        /** Body motion for the shader; all zero for a sprite that only moves as a whole. */
        val headLeft: Float = 0f, val legs: Float = 0f, val legPh: Float = 0f,
        val tailA: Float = 0f, val tailPh: Float = 0f, val tailB: Float = 0f, val tailPhB: Float = 0f,
        val head: Float = 0f,
        /** [MODE_STILL], [MODE_PROFILE], [MODE_CRAWLER], [MODE_FLYER] or [MODE_WASP]. */
        val mode: Int = MODE_STILL,
        /** The body across each row of the picture: (centre, half width) in u, [ROWS] pairs. */
        val rows: FloatArray = CENTRED,
        /** Crawler: leg waves along the body, sideways body undulation (u) and its phase. */
        val waves: Float = 2f, val undulate: Float = 0f, val undPh: Float = 0f,
    )

    /** 30 fps while a creature is on this wall (wing beats and gallops alias at 20), 10 when empty. */
    @Volatile private var busy = false
    override val wantFps: Int get() = if (busy) 30 else 10

    override fun created() {
        // A new context: every old texture name is gone with it.
        textures.clear()
        bodies.clear()
        loaded = false
        prog = Gl.program(VS, FS)
        for (n in listOf("u_res", "u_anchor", "u_af", "u_size", "u_flip", "u_rot", "u_alpha", "u_lod", "u_frame",
                "u_frames", "u_tex", "u_pad", "u_headLeft", "u_legs", "u_tail", "u_head", "u_mode", "u_rows", "u_gait"))
            uf[n] = glGetUniformLocation(prog, n)
        lineProg = Gl.program(VS_LINE, FS_LINE)
        for (n in listOf("u_res", "u_rect", "u_alpha")) ul[n] = glGetUniformLocation(lineProg, n)
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
    }

    override fun stopped() {
        val alive = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        val texes = textures.values.filter { it > 0 }
        textures.clear()
        bodies.clear()
        loaded = false
        if (alive && texes.isNotEmpty()) glDeleteTextures(texes.size, texes.toIntArray(), 0)
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        if (!loaded) loadIndex()
        busy = false
        if (sprites.isEmpty()) return 0
        val p = s.params
        val density = def.option(p, "density")
        val creep = Varmints.creepCap(def.option(p, "creep"))
        val spiders = def.option(p, "spiders") == "on"
        val sizeMul = when (def.option(p, "size")) { "large" -> 1.4; "giant" -> 2.0; else -> 1.0 }
        val bright = when (def.option(p, "brightness")) { "low" -> 0.60; "high" -> 1.0; else -> 0.85 }

        // Only species that actually have art may appear: the roster rolls out one at a time, and a
        // species without a sprite would otherwise eat a slot and leave the wall empty.
        val allowed = VarmintsSprites.withArt(Varmints.allowed(creep, spiders), sprites)
        val worldW = s.worldW(Varmints.WALL_W)
        val left = s.left(Varmints.WALL_W)
        val sliceW = s.span * Varmints.WALL_W
        val all = VarmintsSchedule.appearances(s.seed, tS, worldW, density, allowed, sizeMul)
        lastInterest = all.filter { it.alpha > 0.05 && bySpecies[it.sp.id] != null }.map { it.x / Varmints.WALL_W }.toDoubleArray()

        val sx = (w / sliceW).toFloat()
        val sy = h / Varmints.WALL_H.toFloat()
        val quads = ArrayList<Quad>(all.size)
        for (a in all) {
            if (a.alpha <= 0.002) continue
            if (a.x < left - SLACK || a.x > left + sliceW + SLACK) continue
            val sp = bySpecies[a.sp.id] ?: continue
            val tex = texture(sp.file)
            if (tex <= 0) continue
            val mag = sizeMul
            val wPx = sp.widthM * PX_PER_M * mag
            val hPx = sp.heightM * PX_PER_M * mag
            val q = when {
                sp.view == "side" -> profile(a, sp, wPx, hPx, tS)
                a.sp.habitat == Habitat.AIR -> dorsal(a, sp, wPx, hPx, tS)
                else -> crawler(a, sp, wPx, hPx, tS, bodies[sp.file])
            }
            quads += Quad(q.x - left, q.y, q.wPx, q.hPx, q.flip, q.rot, a.alpha * bright * q.alpha, 0f, tex,
                q.frame, sp.frames, q.ax, q.ay, q.headLeft, q.legs, q.legPh, q.tailA, q.tailPh, q.tailB,
                q.tailPhB, q.head, q.mode, q.rows, q.waves, q.undulate, q.undPh)
        }
        if (quads.isEmpty()) return 0
        busy = true
        quads.sortBy { it.wPx }

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        glBindVertexArray(vao)
        var n = 0
        // Threads first: a silk line behind the body it holds.
        for (a in all) {
            if (a.thread <= 0.0 || a.alpha <= 0.002) continue
            if (a.x < left - SLACK || a.x > left + sliceW + SLACK) continue
            val sp = bySpecies[a.sp.id] ?: continue
            val mag = sizeMul
            val top = a.y - sp.anchorY * sp.heightM * PX_PER_M * mag
            val len = a.thread * a.size * mag
            if (len <= 1.0) continue
            drawLine(((a.x - left) * sx).toFloat(), (top * sy).toFloat(), (len * sy).toFloat(),
                (a.alpha * bright * 0.55).toFloat(), w, h)
        }
        glUseProgram(prog)
        glUniform2f(uf.getValue("u_res"), w.toFloat(), h.toFloat())
        glActiveTexture(GL_TEXTURE0)
        glUniform1i(uf.getValue("u_tex"), 0)
        for (q in quads) {
            glBindTexture(GL_TEXTURE_2D, q.tex)
            glUniform2f(uf.getValue("u_anchor"), (q.x * sx).toFloat(), (q.y * sy).toFloat())
            glUniform2f(uf.getValue("u_af"), q.ax, q.ay)
            glUniform2f(uf.getValue("u_size"), (q.wPx * sx).toFloat(), (q.hPx * sy).toFloat())
            glUniform1f(uf.getValue("u_flip"), q.flip.toFloat())
            glUniform1f(uf.getValue("u_rot"), q.rot.toFloat())
            glUniform1f(uf.getValue("u_alpha"), q.alpha.toFloat())
            glUniform1f(uf.getValue("u_lod"), q.lod)
            glUniform1f(uf.getValue("u_frame"), q.frame.toFloat())
            glUniform1f(uf.getValue("u_frames"), q.frames.toFloat())
            glUniform2f(uf.getValue("u_pad"), PAD_X, PAD_Y)
            glUniform1f(uf.getValue("u_headLeft"), q.headLeft)
            glUniform2f(uf.getValue("u_legs"), q.legs, q.legPh)
            glUniform4f(uf.getValue("u_tail"), q.tailA, q.tailPh, q.tailB, q.tailPhB)
            glUniform1f(uf.getValue("u_head"), q.head)
            glUniform1i(uf.getValue("u_mode"), q.mode)
            glUniform2fv(uf.getValue("u_rows"), ROWS, q.rows, 0)
            glUniform3f(uf.getValue("u_gait"), q.waves, q.undulate, q.undPh)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            n++
        }
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return n
    }

    /**
     * A profile walker (a rat along the skirting): mirrored to its direction of travel, legs swung
     * from the distance covered so feet stay planted, a bound (bob, stretch, lean) at speed, the
     * tail trailing behind, and while it stands still a sniff: head up, nose twitching, breathing.
     */
    private fun profile(a: Appearance, sp: Sprite, wPx: Double, hPx: Double, tS: Double): Quad {
        val move = a.move.coerceIn(0.0, 1.0)
        val stride = a.sp.stride.coerceAtLeast(0.2)
        val ph = a.dist / stride * 2.0 * PI
        // Screen facing: the direction of travel, corrected for which way the picture looks.
        val flip = a.flip * sp.facing
        val sniff = (1.0 - move) * min(1.0, a.stillS / 0.25)
        val breathe = 0.012 * sin(tS * 2.0 * PI * 1.4 + a.phase) * (1.0 - move)
        val stretch = 0.045 * sin(ph) * move
        // The bound: up once per stride, nose dipping as the hind legs land.
        val y = a.y - hPx * 0.07 * (0.5 - 0.5 * cos(ph)) * move
        val rot = a.rot + 0.035 * sin(ph + 0.6) * move * a.flip
        // Head up for a slow look round, with a fast nose tremor on top.
        val look = 0.5 + 0.5 * sin(tS * 1.1 + a.phase)
        val head = sniff * (0.16 * look * look + 0.035 * sin(tS * 2.0 * PI * 7.0 + a.phase))
        return Quad(a.x, y, wPx * (1.0 + stretch), hPx * (1.0 - 0.7 * stretch + breathe), flip, rot, 1.0, 0f, 0,
            sp.frameAt(a.dist), sp.frames, sp.anchorX.toFloat(), sp.anchorY.toFloat(),
            headLeft = if (sp.facing < 0) 1f else 0f,
            legs = (0.032 * move).toFloat(), legPh = (ph % (2.0 * PI)).toFloat(),
            // A slow idle sway always, plus a trailing whip at speed.
            tailA = 0.07f, tailPh = ((tS * 2.0 * PI * 0.55 + a.phase) % (2.0 * PI)).toFloat(),
            tailB = (0.09 * move).toFloat(), tailPhB = (ph % (2.0 * PI)).toFloat(),
            head = head.toFloat(), mode = MODE_PROFILE)
    }

    /**
     * A crawler seen from above (a cockroach, a spider on the wall). It turns to its heading like
     * any dorsal sprite; on top of that its legs swing fore and aft with the distance covered in an
     * alternating gait (front and hind legs of one side with the middle leg of the other), its body
     * sways a little as it scuttles, and while it stops its antennae (or palps) twitch in bursts.
     * Only what lies outside the body band ([body], measured from the picture) moves, so the
     * shell stays rigid and the legs move against it.
     */
    private fun crawler(a: Appearance, sp: Sprite, wPx: Double, hPx: Double, tS: Double, body: FloatArray?): Quad {
        val move = a.move.coerceIn(0.0, 1.0)
        val stride = a.sp.stride.coerceAtLeast(0.2)
        val ph = a.dist / stride * 2.0 * PI
        val still = (1.0 - move) * min(1.0, a.stillS / 0.2)
        // Bursts of feeling around, with a fast flick on top, never quite at rest.
        val burst = max(0.0, sin(tS * 1.3 + a.phase)).pow(3)
        val ant = still * (0.006 + 0.03 * burst)
        val turn = if (sp.facing < 0) PI else 0.0
        // A centipede does not sway as one stiff piece: a wave runs down its body, slower than its
        // legs, while ripples of many legs run along both sides (owner, 2026-10-29: "doesn't move
        // very realistic"). Six-legged and eight-legged crawlers sway as a whole.
        val myriapod = a.sp.plan == Plan.MYRIAPOD
        val sway = if (myriapod) 0.0 else 0.05 * sin(ph) * move
        return Quad(a.x, a.y, wPx, hPx, 1.0, a.heading - PI / 2 + turn + a.rot + sway, 1.0, 0f, 0,
            sp.frameAt(a.dist), sp.frames, 0.5f, 0.5f,
            headLeft = if (sp.facing < 0) 0f else 1f,
            legs = if (sp.frames > 1) 0f else ((if (myriapod) 0.012 else 0.035) * move).toFloat(),
            legPh = (ph % (2.0 * PI)).toFloat(),
            // How far beyond the shell a leg reaches; past that it is an antenna (a centipede's legs
            // reach far, so only its head end counts).
            tailA = if (a.sp.antenna > 0.0 && !myriapod) 0.10f else 1f,
            tailPh = ((tS * 2.0 * PI * 4.5 + a.phase) % (2.0 * PI)).toFloat(),
            head = ant.toFloat(), mode = MODE_CRAWLER, rows = body ?: CENTRED,
            waves = if (myriapod) 7f else 2f,
            undulate = if (myriapod) (0.07 * move).toFloat() else 0f,
            undPh = ((ph * 0.3) % (2.0 * PI)).toFloat())
    }

    /**
     * A flyer seen from above or the front (a moth on the wall): it turns to its heading about its
     * centre, and beats its wings by foreshortening them toward the body (wings up = narrow and a
     * little darker) while the body keeps its width, rising on each downstroke; landed, it rests
     * with its wings open and only now and then shivers them.
     */
    private fun dorsal(a: Appearance, sp: Sprite, wPx: Double, hPx: Double, tS: Double): Quad {
        var wing = 1.0
        var x = a.x
        var y = a.y
        var shade = 1.0
        val turn = if (sp.facing < 0) PI else 0.0
        if (a.sp.plan == Plan.FLY) {
            // A wasp's wings beat far faster than any frame rate: they are never seen folding, only
            // as a pale haze either side of the body while it is in the air. The darting and
            // hovering is the schedule's ([Motion.hover]); here only a faint tremble on top.
            val fly = 1.0 - a.landed
            x += wPx * 0.012 * fly * sin(tS * 2.0 * PI * 7.3 + a.phase)
            y += hPx * 0.012 * fly * sin(tS * 2.0 * PI * 9.1 + 2.0 * a.phase)
            return Quad(x, y, wPx, hPx, 1.0, a.heading - PI / 2 + turn + a.rot, 1.0, 0f, 0,
                sp.frameAt(a.dist), sp.frames, 0.5f, 0.5f,
                headLeft = if (sp.facing < 0) 0f else 1f,
                legs = fly.toFloat(), tailPh = ((tS * 2.0 * PI * 6.7 + a.phase) % (2.0 * PI)).toFloat(),
                mode = MODE_WASP)
        } else if (a.sp.habitat == Habitat.AIR) {
            val flap = min(1.0, a.move * 4.0)
            val beat = tS * 2.0 * PI * (WING_HZ * (0.9 + 0.2 * a.phase / (2.0 * PI))) + a.phase
            val elev = 0.55 + 0.85 * sin(beat)
            val open = cos(elev).coerceIn(MIN_OPEN, 1.0)
            val shiver = max(0.0, sin(tS * 0.9 + a.phase)).pow(8) * (0.5 + 0.5 * sin(tS * 2.0 * PI * 2.2))
            val k = flap * (1.0 - open) + (1.0 - flap) * 0.12 * shiver
            wing = 1.0 - k
            shade = 1.0 - 0.25 * k
            y -= hPx * 0.06 * sin(beat) * flap
        }
        // Wings tilted away from the light read darker: [Quad.alpha] carries the shade here.
        // The picture's head is up (or down: turn it round) and the heading is measured from +x.
        // Only the wings fold toward the body; the body keeps its width.
        return Quad(x, y, wPx, hPx, 1.0, a.heading - PI / 2 + turn + a.rot, shade, 0f, 0,
            sp.frameAt(a.dist), sp.frames, 0.5f, 0.5f,
            legs = wing.toFloat(), mode = MODE_FLYER)
    }

    private fun drawLine(x: Float, yTop: Float, len: Float, alpha: Float, w: Int, h: Int) {
        glUseProgram(lineProg)
        glUniform2f(ul.getValue("u_res"), w.toFloat(), h.toFloat())
        glUniform4f(ul.getValue("u_rect"), x - 0.75f, yTop - len, 1.5f, len)
        glUniform1f(ul.getValue("u_alpha"), alpha)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    // ---- Assets ---------------------------------------------------------------------------------

    private fun loadIndex() {
        loaded = true
        sprites = try {
            val text = ctx.assets.open("varmints/index.txt").bufferedReader().use { it.readText() }
            VarmintsSprites.parse(text) { line, raw -> SceneHost.current.log("varmints: bad index line $line: $raw") }
        } catch (e: Exception) {
            SceneHost.current.log("varmints: no sprite index (${e.message})")
            emptyList()
        }
        bySpecies = sprites.groupBy { it.species }.mapValues { it.value.first() }
        if (sprites.isNotEmpty()) SceneHost.current.log("varmints: ${sprites.size} sprites, ${bySpecies.size} species")
    }

    /** Uploads [file] once; 0 when it cannot be decoded (a missing species must not stop the rest). */
    private fun texture(file: String): Int {
        textures[file]?.let { return it }
        val bmp: Bitmap? = try {
            ctx.assets.open("varmints/$file").use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        }
        if (bmp == null) {
            SceneHost.current.log("varmints: cannot decode $file")
            textures[file] = 0
            return 0
        }
        bodies[file] = bodyRows(bmp, sprites.firstOrNull { it.file == file }?.frames ?: 1)
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        bmp.recycle()
        textures[file] = id
        return id
    }

    /**
     * Where the body is across a top-view picture, row by row: in each of [ROWS] bands down the
     * first frame, the widest solid run (legs and antennae are thin, the body is not), as (centre,
     * half width) in u. A curled centipede's body wanders across the picture, so one band for the
     * whole picture would call half of it legs. A band with nothing solid takes its neighbour's.
     */
    private fun bodyRows(bmp: Bitmap, frames: Int): FloatArray {
        val w = bmp.width / frames.coerceAtLeast(1)
        val row = IntArray(w)
        val out = FloatArray(2 * ROWS) { if (it % 2 == 0) 0.5f else -1f }
        for (k in 0 until ROWS) {
            var best = 0; var bestAt = 0
            for (sub in 0..2) {
                val y = ((k + (sub + 0.5) / 3.0) / ROWS * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                bmp.getPixels(row, 0, w, 0, y, w, 1)
                var run = 0
                for (x in 0 until w) {
                    run = if ((row[x] ushr 24) > 128) run + 1 else 0
                    if (run > best) { best = run; bestAt = x - run + 1 }
                }
            }
            if (best > 1) {
                out[2 * k] = (bestAt + 0.5f * best) / w
                out[2 * k + 1] = 0.5f * best / w
            }
        }
        // Fill the empty bands (antenna tips, the space past the legs) from the nearest body.
        for (pass in 0 until ROWS) for (k in 0 until ROWS) if (out[2 * k + 1] < 0f) {
            val n = listOf(k - 1, k + 1).firstOrNull { it in 0 until ROWS && out[2 * it + 1] >= 0f } ?: continue
            out[2 * k] = out[2 * n]; out[2 * k + 1] = out[2 * n + 1]
        }
        for (k in 0 until ROWS) if (out[2 * k + 1] < 0f) { out[2 * k] = 0.5f; out[2 * k + 1] = 0.15f }
        return out
    }

    private companion object {
        const val MODE_STILL = 0
        const val MODE_PROFILE = 1
        const val MODE_CRAWLER = 2
        const val MODE_FLYER = 3
        const val MODE_WASP = 4

        /** Bands down a picture for the body's position ([bodyRows]); the shader's u_rows length. */
        const val ROWS = 16

        /** A body down the middle, [FLYER_BODY] wide either side: a moth with its wings spread. */
        val CENTRED = FloatArray(2 * ROWS) { if (it % 2 == 0) 0.5f else FLYER_BODY }

        /** Narrowest wing (fraction of its spread) at the top of the beat; less reads as a stretch. */
        const val MIN_OPEN = 0.35

        /** Half width of a flyer's body across its picture (wings spread, centred). */
        const val FLYER_BODY = 0.05f

        /**
         * Design px per metre: the scenes' 1280 px wall stands for a 2 m wall (the 3 m preview put
         * the rat at 95 px on 1920 px, i.e. ~640 px/m). A sprite's real size then reads true.
         */
        const val PX_PER_M = Varmints.PX_PER_M

        /** Half the widest creature plus its tail, in wall px. */
        const val SLACK = 320.0

        /** Room around the sprite for the head lift and the tail sway, as a fraction of its size. */
        const val PAD_X = 0.04f
        const val PAD_Y = 0.30f

        /** A large moth's wing beat: slow enough to read on the wall at 30 fps. */
        const val WING_HZ = 4.0

        const val VS = """#version 300 es
uniform vec2 u_res;
uniform vec2 u_anchor; // anchor point in this picture's px (y down)
uniform vec2 u_af;     // anchor fraction of the sprite (0..1 from the top-left)
uniform vec2 u_size;   // sprite px
uniform float u_flip;  // +1 faces right, -1 mirrored
uniform float u_rot;   // radians, y up
uniform vec2 u_pad;    // extra room around the sprite for the body motion (fraction)
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    c = c * (1.0 + 2.0 * u_pad) - u_pad;
    // Corner in sprite space, origin at the anchor (0..1 from the top-left).
    vec2 q = (c - u_af) * u_size; // origin at the anchor, y down
    q.x *= u_flip;
    float s = sin(u_rot), co = cos(u_rot);
    // Rotate in y-up space: negate y on the way in and out.
    vec2 r = vec2(co * q.x + s * q.y, -s * q.x + co * q.y);
    vec2 px = u_anchor + r;
    v_uv = c;
    // Mali's compiler rejects a mixed vec4(vec2, float, float) constructor
    // ("S0008: Argument unused in constructor"), so build the NDC per component.
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
uniform sampler2D u_tex;
uniform float u_alpha;
uniform float u_lod;
uniform float u_frame;
uniform float u_frames;
uniform float u_headLeft; // 1: the head is at 0 along the body axis (nose-left / head-up picture)
uniform vec2 u_legs;      // amplitude, gait phase
uniform vec4 u_tail;      // idle amplitude, phase, gait amplitude, phase (crawler: y = antenna phase)
uniform float u_head;     // head lift (+ nose twitch) / antenna twitch, fraction of the picture
uniform int u_mode;       // 0 still, 1 profile walker, 2 crawler from above, 3 flyer (u_legs.x = wing open), 4 wasp
uniform vec2 u_rows[16];  // the body across each row band of the picture (centre, half width)
uniform vec3 u_gait;      // crawler: leg waves along the body, body undulation (u), its phase
in vec2 v_uv;
out vec4 o;
void main() {
    vec2 uv = v_uv;
    // Where the body is across this row of the picture.
    float fy = clamp(v_uv.y * 16.0 - 0.5, 0.0, 15.0);
    int r0 = int(fy);
    vec2 body = mix(u_rows[r0], u_rows[min(r0 + 1, 15)], fy - float(r0));
    float haze = 0.0;
    if (u_mode == 2) {
        // 0 at the head, 1 at the tail, whichever way the picture looks.
        float hy = mix(1.0 - uv.y, uv.y, u_headLeft);
        // A wave running down the body, head to tail (a centipede; 0 for the others).
        uv.x += u_gait.y * sin(6.2832 * 1.3 * hy - u_gait.z);
        float off = uv.x - body.x;
        float side = sign(off);
        // Outside the shell, growing toward the feet (the hips stay put).
        float out_ = smoothstep(0.0, 0.12, abs(off) - body.y);
        // Waves of legs run down each side, the two sides half a cycle apart. With two waves
        // (an insect, a spider) that is the alternating gait: front + hind of one side go with
        // the other side's middle; with many, the ripple of a centipede.
        // Antennae: at the head end, or further from the shell than a leg reaches (u_tail.x).
        float ant = max(1.0 - smoothstep(0.02, 0.08, hy), smoothstep(u_tail.x, u_tail.x + 0.05, abs(off) - body.y));
        uv.y += u_legs.x * out_ * (1.0 - ant) * sin(u_legs.y + 3.14159 * side - 6.2832 * u_gait.x * hy);
        // Antennae (or palps): each flicks on its own.
        uv.x += u_head * out_ * ant * sin(u_tail.y + 1.7 * side + 6.0 * hy);
    } else if (u_mode == 3) {
        // Wings fold toward the body: u_legs.x is how open they are (1 = spread).
        float off = uv.x - body.x;
        float beyond = abs(off) - body.y;
        if (beyond > 0.0) uv.x = body.x + sign(off) * (body.y + beyond / u_legs.x);
    } else if (u_mode == 4) {
        // Wings too fast to see: a pale haze either side of the thorax, flickering (u_legs.x = in
        // the air, 0..1). It lies behind the body, so it only shows where the picture is empty.
        float hy = mix(1.0 - uv.y, uv.y, u_headLeft);
        vec2 q = vec2((abs(uv.x - 0.5) - 0.33) / 0.17, (hy - 0.46) / 0.26);
        float d = length(q);
        haze = u_legs.x * (0.30 + 0.07 * sin(u_tail.y)) * (1.0 - smoothstep(0.55, 1.0, d));
    } else if (u_mode == 1) {
        // 0 at the nose, 1 at the tail tip, whichever way the picture looks.
        float hx = mix(1.0 - uv.x, uv.x, u_headLeft);
        // Legs: shear the bottom band back and forth; front and hind pairs half a stride apart.
        float band = smoothstep(0.62, 0.86, uv.y) * (1.0 - smoothstep(0.48, 0.56, hx));
        uv.x += u_legs.x * band * sin(u_legs.y - hx * 15.0);
        // Tail: a wave that grows toward the tip.
        float tt = clamp((hx - 0.53) / 0.47, 0.0, 1.0);
        uv.y += tt * tt * (u_tail.x * sin(u_tail.y - tt * 3.5) + u_tail.z * sin(u_tail.w - tt * 5.0));
        // Head: sampling from lower down lifts the picture's front.
        float hw = 1.0 - smoothstep(0.0, 0.34, hx);
        uv.y += u_head * hw * hw;
    }
    vec4 c = vec4(0.0);
    if (uv.x >= 0.0 && uv.x <= 1.0 && uv.y >= 0.0 && uv.y <= 1.0)
        c = texture(u_tex, vec2((u_frame + uv.x) / u_frames, uv.y), u_lod);
    // Premultiplied: the haze adds a little grey light where the body does not cover it.
    o = (c + vec4(0.62, 0.60, 0.55, 1.0) * haze * (1.0 - c.a)) * u_alpha;
}"""

        // A thin vertical silk line: one solid quad in px (y down).
        const val VS_LINE = """#version 300 es
uniform vec2 u_res;
uniform vec4 u_rect; // x, y (top), w, h
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vec2 px = u_rect.xy + c * u_rect.zw;
    v_uv = c;
    vec2 ndc = px / u_res * 2.0 - 1.0;
    gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);
}"""

        const val FS_LINE = """#version 300 es
precision mediump float;
uniform float u_alpha;
in vec2 v_uv;
out vec4 o;
void main() {
    float edge = smoothstep(0.0, 0.35, v_uv.x) * smoothstep(1.0, 0.65, v_uv.x);
    o = vec4(vec3(0.72, 0.72, 0.70) * u_alpha * edge, u_alpha * edge);
}"""
    }
}
