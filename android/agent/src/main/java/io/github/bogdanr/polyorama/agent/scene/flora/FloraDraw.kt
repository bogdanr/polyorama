package io.github.bogdanr.polyorama.agent.scene.flora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneStats
import io.github.bogdanr.polyorama.agent.scene.SceneView
import io.github.bogdanr.polyorama.core.flora.FloraIndex
import io.github.bogdanr.polyorama.core.flora.FloraMix
import io.github.bogdanr.polyorama.core.flora.FloraScene
import io.github.bogdanr.polyorama.core.flora.Placed
import io.github.bogdanr.polyorama.core.flora.Sprite
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.scene.Wind
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The Jungle scene (plan flora-jungle-night v3, S2): photographic plant sprites on pure black.
 *
 * The plants are not drawn from geometry: each one is a rendered photograph of a real plant
 * (Blender + a scanned model, lit like the owner's reference ref4), cut out to its alpha bounds.
 * This renderer only moves them. A fine grid is bent by the shared [Wind] model, more at the
 * leaf tips than at the stem, so a plant sways like a plant and not like a card.
 *
 * Depth comes from three things, all cheap: the back tier is drawn smaller, darker and through a
 * high mip level (a free blur), the near tier is larger and darker again, and a warm ground glow
 * sits behind everything while a vignette multiplies the frame down to true black at the edges.
 * That is what makes the wall read as "surrounded by plants" instead of "a row of stickers".
 *
 * Sprites decode off the GL thread and upload one per frame, so the wall fades in over a second
 * instead of freezing while the first frame is prepared.
 */
class FloraDraw(private val ctx: Context) : SceneDraw {

    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var ibo = 0
    private var indexCount = 0
    private var glowProg = 0
    private var moundProg = 0
    private var uMoundCenter = 0
    private var uMoundRad = 0
    private var uMoundK = 0
    private var uGlow = 0
    private var uGlowCenter = 0
    private var uGlowRadius = 0
    private var uGlowK = 0
    private var uGlowAspect = 0
    private var vigProg = 0
    private var quadVao = 0
    private var uGlowBox = 0
    private var uMoundBox = 0
    private var uVigBox = 0

    private var uRes = 0
    private var uOrigin = 0
    private var uSize = 0
    private var uBase = 0
    private var uMirror = 0
    private var uSway = 0
    private var uSquash = 0
    private var uTime = 0
    private var uPhase = 0
    private var uTex = 0
    private var uLod = 0
    private var uBright = 0

    private val textures = HashMap<String, Int>()
    private val queue = ConcurrentLinkedQueue<Triple<Sprite, Bitmap, IntArray>>()
    /** Per sprite: its own index buffer with only the grid cells it can light, and its length. */
    private val cellIbo = HashMap<String, Pair<Int, Int>>()

    @Volatile private var sprites: List<Sprite> = emptyList()
    private var loadStarted = false

    /**
     * A decode is in flight. [stopped] drops the GL texture names, but [created] only runs on a
     * new GL surface; leaving the scene and coming back in the same context therefore left
     * [textures] empty with nothing to refill it, and the wall stayed blank at [BLANK_FPS]
     * (measured 04:07: 96.7 % black, objects 0, 5 fps while target was 20). [draw] re-decodes
     * when it finds the map empty, and this flag keeps it to one thread.
     */
    @Volatile private var decoding = false

    private var placed: List<Placed> = emptyList()
    private var placedKey = ""

    // Kinect rustle (owner 2026-10-19: no setting, on whenever a camera is present). The body
    // points are projected to wall px once per frame, then each plant is pushed away from the
    // nearest one. Scratch arrays, reused: no garbage on the GL thread.
    private val bodySnap = BodySnap()
    private val bodyPts = FloatArray(BodySnap.MAX * BodyFrame.Staples.POINTS * 3)
    private val bodyQ = FloatArray(3)
    private var bodyN = 0
    private var touchActive = false

    // The custom mix comes from a cluster setting; cached by its text so the GL thread does not
    // re-parse it every frame.
    private var customKey = ""
    private var customMix: List<String>? = null

    /** Frame rate this wall wants: calm barely moves, a gust needs every frame. */
    override var wantFps: Int = 10
        private set

    override fun created() {
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uOrigin = glGetUniformLocation(prog, "u_origin")
        uSize = glGetUniformLocation(prog, "u_size")
        uBase = glGetUniformLocation(prog, "u_base")
        uMirror = glGetUniformLocation(prog, "u_mirror")
        uSway = glGetUniformLocation(prog, "u_sway")
        uSquash = glGetUniformLocation(prog, "u_squash")
        uTime = glGetUniformLocation(prog, "u_time")
        uPhase = glGetUniformLocation(prog, "u_phase")
        uTex = glGetUniformLocation(prog, "u_tex")
        uLod = glGetUniformLocation(prog, "u_lod")
        uBright = glGetUniformLocation(prog, "u_bright")

        glowProg = Gl.program(BOX_VS, GLOW_FS)
        moundProg = Gl.program(BOX_VS, MOUND_FS)
        uGlowBox = glGetUniformLocation(glowProg, "u_box")
        uMoundBox = glGetUniformLocation(moundProg, "u_box")
        uMoundCenter = glGetUniformLocation(moundProg, "u_center")
        uMoundRad = glGetUniformLocation(moundProg, "u_rad")
        uMoundK = glGetUniformLocation(moundProg, "u_k")
        uGlow = glGetUniformLocation(glowProg, "u_glow")
        uGlowCenter = glGetUniformLocation(glowProg, "u_center")
        uGlowRadius = glGetUniformLocation(glowProg, "u_radius")
        uGlowK = glGetUniformLocation(glowProg, "u_k")
        uGlowAspect = glGetUniformLocation(glowProg, "u_aspect")
        vigProg = Gl.program(BOX_VS, VIG_FS)
        uVigBox = glGetUniformLocation(vigProg, "u_box")

        buildGrid()
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); quadVao = ids[0]

        // A new GL context (the scene was left and re-entered): the texture names are gone, so
        // decode again. The index is kept, only the images are re-read.
        textures.clear()
        if (!loadStarted) {
            loadStarted = true
            Thread(::load, "flora-load").apply { isDaemon = true }.start()
        } else if (sprites.isNotEmpty()) {
            Thread(::decode, "flora-load").apply { isDaemon = true }.start()
        }
    }

    /** Reads the index and decodes every sprite off the GL thread. */
    private fun load() {
        try {
            val text = ctx.assets.open(FloraIndex.FILE).bufferedReader().use { it.readText() }
            val list = FloraIndex.parse(text)
            if (list.isEmpty()) {
                SceneStats.err("flora: index empty")
                return
            }
            sprites = list
            decode()
        } catch (e: Exception) {
            SceneStats.err("flora: $e")
        }
    }

    /** Decodes every sprite into the upload queue (off the GL thread). */
    private fun decode() {
        decoding = true
        try {
            for (s in sprites) {
                try {
                    val bmp = ctx.assets.open("flora/" + s.file).use { BitmapFactory.decodeStream(it) }
                    if (bmp == null) {
                        SceneStats.err("flora: cannot decode ${s.file}")
                        continue
                    }
                    queue.add(Triple(s, bmp, litCells(bmp)))
                } catch (e: Exception) {
                    SceneStats.err("flora: ${s.file} $e")
                }
            }
        } finally {
            decoding = false
        }
    }

    /**
     * Re-decodes after [stopped] dropped the texture names without a new GL surface. Without
     * this the wall stays black until the surface is recreated (the scene was left and re-entered
     * in the same context, which happens whenever the lamp or the launcher takes the wall).
     */
    private fun ensureTextures() {
        if (textures.isNotEmpty() || sprites.isEmpty() || decoding) return
        Thread(::decode, "flora-load").apply { isDaemon = true }.start()
    }

    /**
     * The grid's triangles for the cells of [bmp] that can show anything (snappy plan v1: ~40 %
     * of each sprite's cells are fully transparent, and the GPU still sampled and discarded every
     * pixel of them; ~32 ms of Jungle's frame at 1080p on the HY450). A cell counts when any
     * texel within [MIP_REACH] of it has alpha: the deepest mip level the plants sample spreads
     * alpha that far, so the cells left out only ever discard (same picture). Off the GL thread.
     */
    private fun litCells(bmp: Bitmap): IntArray {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val n = GRID
        val idx = ArrayList<Int>(n * n * 6)
        for (y in 0 until n) for (x in 0 until n) {
            val x0 = (x * w / n - MIP_REACH).coerceAtLeast(0); val x1 = ((x + 1) * w / n + MIP_REACH).coerceAtMost(w - 1)
            val y0 = (y * h / n - MIP_REACH).coerceAtLeast(0); val y1 = ((y + 1) * h / n + MIP_REACH).coerceAtMost(h - 1)
            var lit = false
            var yy = y0
            while (!lit && yy <= y1) {
                var i = yy * w + x0
                val end = yy * w + x1
                while (i <= end) { if ((px[i] ushr 24) != 0) { lit = true; break }; i++ }
                yy++
            }
            if (!lit) continue
            val a = y * (n + 1) + x
            idx.add(a); idx.add(a + 1); idx.add(a + n + 1)
            idx.add(a + 1); idx.add(a + n + 2); idx.add(a + n + 1)
        }
        return idx.toIntArray()
    }

    /** A shared unit grid: 12x12 quads is enough for a smooth bend at 720p. */
    private fun buildGrid() {
        val n = GRID
        val verts = FloatArray((n + 1) * (n + 1) * 2)
        var k = 0
        for (y in 0..n) for (x in 0..n) {
            verts[k++] = x.toFloat() / n
            verts[k++] = y.toFloat() / n
        }
        val idx = IntArray(n * n * 6)
        k = 0
        for (y in 0 until n) for (x in 0 until n) {
            val a = y * (n + 1) + x
            idx[k++] = a; idx[k++] = a + 1; idx[k++] = a + n + 1
            idx[k++] = a + 1; idx[k++] = a + n + 2; idx[k++] = a + n + 1
        }
        val ids = IntArray(2)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glGenBuffers(1, ids, 0); ibo = ids[0]
        glBindVertexArray(vao)
        val fb = java.nio.ByteBuffer.allocateDirect(verts.size * 4)
            .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(verts).position(0)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, verts.size * 4, fb, GL_STATIC_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0)
        val ib = java.nio.ByteBuffer.allocateDirect(idx.size * 4)
            .order(java.nio.ByteOrder.nativeOrder()).asIntBuffer()
        ib.put(idx).position(0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
        glBufferData(GL_ELEMENT_ARRAY_BUFFER, idx.size * 4, ib, GL_STATIC_DRAW)
        glBindVertexArray(0)
        indexCount = idx.size
    }

    private fun upload() {
        while (true) {
            val (s, bmp, cells) = queue.poll() ?: break
            val ids = IntArray(1)
            glGenTextures(1, ids, 0)
            glBindTexture(GL_TEXTURE_2D, ids[0])
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
            glGenerateMipmap(GL_TEXTURE_2D)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            textures[s.id] = ids[0]
            bmp.recycle()
            cellIbo.remove(s.id)?.let { glDeleteBuffers(1, intArrayOf(it.first), 0) }
            if (cells.isNotEmpty()) {
                glGenBuffers(1, ids, 0)
                val ib = java.nio.ByteBuffer.allocateDirect(cells.size * 4).order(java.nio.ByteOrder.nativeOrder()).asIntBuffer()
                ib.put(cells).position(0)
                glBindVertexArray(0)
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ids[0])
                glBufferData(GL_ELEMENT_ARRAY_BUFFER, cells.size * 4, ib, GL_STATIC_DRAW)
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
                cellIbo[s.id] = ids[0] to cells.size
            }
        }
    }

    /** The mix for a preset index; `custom` reads the cluster setting `flora_jungle_mix`. */
    private fun presetMix(index: Int): List<String>? {
        if (index != FloraMix.CUSTOM) return FloraMix.of(index)
        val text = AgentService.instance?.settings?.effective("flora_jungle_mix") ?: ""
        if (text != customKey) {
            customKey = text
            customMix = FloraMix.parse(text).ifEmpty { null }
        }
        return customMix
    }

    /**
     * Projects the Kinect's people to wall px for the rustle. A no-op on a wall without a camera:
     * the owner's rule is that a Kinect is always on when it is present, with no setting.
     */
    private fun readBodies(w: Int, h: Int) {
        bodyN = 0
        touchActive = false
        val kb = AgentService.instance?.kinect ?: return
        if (!kb.enabled || kb.state?.optBoolean("present") != true) return
        val hub = kb.body
        hub.lease(2500) // keep the feed alive while the scene runs; it idles again 2.5 s after
        if (!hub.snapshot(bodySnap)) return
        val r = bodySnap.room
        val max = bodyPts.size / 3
        for (i in 0 until bodySnap.n) {
            val person = bodySnap.people[i]
            for (k in 0 until BodyFrame.Staples.POINTS) {
                if (!person.known(k)) continue
                val o = k * 3
                if (!r.toWallPx(person.pred[o], person.pred[o + 1], person.pred[o + 2], bodySnap.pitchDeg, w, h, bodyQ)) continue
                val b = bodyN * 3
                bodyPts[b] = bodyQ[0]; bodyPts[b + 1] = bodyQ[1]; bodyPts[b + 2] = bodyQ[2]
                bodyN++
                if (bodyN >= max) { touchActive = true; return }
            }
        }
        touchActive = bodyN > 0
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        upload()
        ensureTextures()
        val all = sprites
        if (all.isEmpty() || w <= 0 || h <= 0) return 0

        val p = s.params
        val mixIdx = p.getOrElse(0) { 0 }
        val densityIdx = p.getOrElse(1) { 2 }
        val windIdx = p.getOrElse(2) { 1 }
        val soloIdx = p.getOrElse(4) { 0 }

        val mix = if (soloIdx > 0) {
            val id = FloraMix.SHIPPED.getOrNull(soloIdx - 1)
            if (id != null) listOf(id) else presetMix(mixIdx)
        } else presetMix(mixIdx)

        val key = "${s.seed}|$w|$h|$densityIdx|$mixIdx|$soloIdx|${s.wall}"
        if (key != placedKey) {
            placedKey = key
            placed = FloraScene.layout(all, s.seed, s.wall, w, h, densityIdx + 1, mix)
            android.util.Log.i("flora", "${w}x$h params=$p placed=" +
                placed.joinToString(" ") { "${it.sprite.id}@${it.cx.toInt()},${it.baseY.toInt()}h${it.height.toInt()}d${it.depth}" })
        }

        val worldW = s.worldW(w.toDouble())
        val worldX = s.left(w.toDouble())
        val wind = Wind.wind(s.seed, windIdx, tS, worldX + w / 2.0, worldW)
        val gusting = Wind.gustActive(s.seed, windIdx, tS, worldX, worldX + w, worldW)
        readBodies(w, h)
        wantFps = when {
            gusting || touchActive -> 30
            windIdx == 0 -> 10
            else -> 20
        }

        glEnable(GL_BLEND)
        val glowOn = io.github.bogdanr.polyorama.agent.scene.GpuTimer.mark("jungle:glow")
        glBlendFunc(GL_ONE, GL_ONE) // warm glow behind the plants
        glUseProgram(glowProg)
        glUniform1f(uGlowAspect, w.toFloat() / h.toFloat())
        val glow = GLOWS[(p.getOrElse(3) { 0 }).coerceIn(0, GLOWS.size - 1)]
        glUniform3f(uGlow, glow[0], glow[1], glow[2])
        // One pool of light under each main plant, not a lit strip across the floor: the owner's
        // note on ref1 was that a bright ground band reads as a stage, not as a jungle.
        val heroes = placed.count { it.depth >= 0.3f }.coerceAtLeast(1)
        val poolK = 1f / (0.75f + 0.45f * heroes)
        for (pl in placed) {
            if (!glowOn) break
            if (pl.depth < 0.3f) continue
            val r = (pl.width * 0.30f) / h
            glUniform2f(uGlowCenter, pl.cx / w, 1f - pl.baseY / h)
            glUniform1f(uGlowRadius, r)
            // Dimmer than v3_14: the pools plus the moss summed into a lit floor. The reference
            // keeps the ground almost black and lets the leaves carry the light.
            glUniform1f(uGlowK, poolK * (0.55f + 0.45f * pl.depth) * 0.55f)
            // Only the pool's box: the shader is exactly 0 from its radius (snappy plan v1: one
            // full-screen quad per plant cost ~25 ms a frame at 1080p on the HY450).
            val cx = pl.cx / w; val cy = 1f - pl.baseY / h; val rx = r / (w.toFloat() / h)
            drawBox(glowProg, uGlowBox, cx - rx, cy - r, cx + rx, cy + r)
        }

        val plantsOn = io.github.bogdanr.polyorama.agent.scene.GpuTimer.mark("jungle:plants")
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA) // straight-alpha sprites

        glUseProgram(prog)
        glUniform2f(uRes, w.toFloat(), h.toFloat())
        glUniform1i(uTex, 0)
        glActiveTexture(GL_TEXTURE0)
        glBindVertexArray(vao)

        var drawn = 0
        for (pl in placed) {
            if (!plantsOn) break
            val tex = textures[pl.sprite.id] ?: continue
            // Depth reads through brightness and blur, not through size alone. The far plant was
            // at 0.60 brightness and a 2.1 mip level, which made it invisible behind the fillers
            // (v3_9: the left third was only ferns); 0.48 + 0.5*depth keeps it readable as a
            // plant while still clearly behind the heroes. Lowered from 0.62 (v3_20) because the
            // back tree's tan trunk read as a bright stick against the black wall.
            val bright = if (pl.depth < 0.3f) 0.36f + 0.42f * pl.depth else 1.0f - 0.28f * (pl.depth - 0.3f) / 0.7f
            val lod = (1f - pl.depth).coerceIn(0f, 1f) * 1.8f
            // The layout reserves SWAY of the sprite's width on both sides for wind and touch
            // (FloraScene.fit), so the renderer must never ask for more. The shader scales the
            // offset by up to 1.18 (flex + its 0.18 ripple), hence the divisor. Wind is sized
            // from the width, not the height, so a narrow tall plant and a wide clump swing the
            // same fraction of their own width and both stay inside the reserve.
            val cap = pl.width * FloraScene.SWAY / 1.18f
            val swayPx = cap * (0.25f + wind.toFloat()) / 1.25f
            val phase = ((pl.seed ushr 7) and 0xffff).toFloat() / 65535f * 6.2832f
            // Kinect rustle: push the plant away from the nearest hand/body point, strongest when
            // it is right at the leaves. It shares the sway reserve with the wind, so the sum is
            // clamped below; alone it can use the whole envelope.
            var tx = 0f
            var ty = 0f
            if (touchActive) {
                val px = pl.cx
                val py = pl.baseY - pl.height * 0.45f
                var best = Float.MAX_VALUE
                var bx = px
                for (j in 0 until bodyN) {
                    val dx = bodyPts[j * 3] - px
                    val dy = bodyPts[j * 3 + 1] - py
                    val d2 = dx * dx + dy * dy
                    if (d2 < best) { best = d2; bx = bodyPts[j * 3] }
                }
                val reach = pl.width * 0.85f
                val dist = kotlin.math.sqrt(best)
                if (dist < reach) {
                    val k = 1f - dist / reach
                    tx = (if (bx >= px) 1f else -1f) * pl.width * 0.12f * k * k
                    ty = -pl.height * 0.02f * k
                }
            }
            glBindTexture(GL_TEXTURE_2D, tex)
            glUniform2f(uOrigin, pl.cx, pl.baseY)
            glUniform2f(uSize, pl.width, pl.height)
            glUniform2f(uBase, pl.sprite.baseX, pl.sprite.baseY)
            glUniform1f(uMirror, if (pl.mirror) -1f else 1f)
            // The rustle alone pushes 0.12 of the width, twice the reserve: without this clamp a
            // leaf would leave the frame at maximum gust + touch.
            val sx = (swayPx * (if (Wind.dir(s.seed) > 0) 1f else -1f) + tx).coerceIn(-cap, cap)
            val sy = (-swayPx * 0.18f + ty).coerceIn(-cap, cap)
            glUniform2f(uSway, sx, sy)
            // A gust also presses the plant down a little: the leaves are pushed sideways and the
            // whole clump loses a percent of its height, which is what stops a sway from reading
            // as a rigid card rotating on its base.
            glUniform1f(uSquash, 0.018f * wind.toFloat())
            glUniform1f(uTime, tS.toFloat())
            glUniform1f(uPhase, phase)
            glUniform1f(uLod, lod)
            glUniform1f(uBright, bright)
            val cells = cellIbo[pl.sprite.id]
            if (cells != null) {
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, cells.first) // VAO state: rebound to the full grid below
                glDrawElements(GL_TRIANGLES, cells.second, GL_UNSIGNED_INT, 0)
            } else {
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
                glDrawElements(GL_TRIANGLES, indexCount, GL_UNSIGNED_INT, 0)
            }
            drawn++
        }
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
        glBindVertexArray(0)

        // A dark moss mound under each plant, drawn IN FRONT of the sprite bases. The downloaded
        // models are potted plants, so their stems are cut at the soil line; drawn behind the
        // sprites the mound could not hide that cut and a tan stump with roots showed on the wall
        // (v3_10, bottom right). In front, the mound covers the cut and grounds the plant, which
        // is where a real moss mound sits relative to the stems.
        val moundsOn = io.github.bogdanr.polyorama.agent.scene.GpuTimer.mark("jungle:mounds")
        glUseProgram(moundProg)
        for (pl in placed) {
            if (!moundsOn) break
            // Heroes, plus any tall back-layer plant: a mound over a fern would just darken the
            // fern it is meant to sit under, but the back trees need one to hide their cut trunk
            // (v3_20: the Pachira's tan stump showed at the bottom right).
            if (pl.depth < 0.3f && pl.height < 380f) continue
            glUniform2f(uMoundCenter, pl.cx / w, 1f - pl.baseY / h)
            // Tight and low: in front of the sprite it must cover the cut stem (about 10 % of the
            // plant's height) without swallowing the lowest leaves. At 0.55-0.85 opacity the pale
            // petioles still showed their flat cut as a hard horizontal line (v3_11), so the
            // centre is nearly opaque and only the rim fades.
            // Narrower than the plant and only a little wider than the cut stem: at 0.46 of the
            // width three heroes overlapped into one continuous green band across the floor, the
            // lit ground strip the owner rejected in ref1 (v3_14). Alpha stays high because the
            // mound is what hides the potted models' cut stems; it is the COLOUR that must be
            // near-black, not the opacity.
            // Wider and taller for a tall back-layer tree: its trunk is a thin tan column and the
            // tight hero mound only reached the very bottom of it, leaving the cut base showing as
            // a bright stick (v3_20). A broader mound covers the whole lower trunk.
            val back = pl.depth < 0.3f
            glUniform2f(uMoundRad,
                (pl.width * (if (back) 0.50f else 0.30f)) / w,
                (pl.height * (if (back) 0.20f else 0.10f)) / h)
            glUniform1f(uMoundK, 0.94f)
            // Only the mound's box: alpha is exactly 0 from its radii.
            val mx = pl.cx / w; val my = 1f - pl.baseY / h
            val rx = (pl.width * (if (back) 0.50f else 0.30f)) / w
            val ry = (pl.height * (if (back) 0.20f else 0.10f)) / h
            drawBox(moundProg, uMoundBox, mx - rx, my - ry, mx + rx, my + ry)
        }

        // Vignette: multiply the frame down to true black at the edges (dst * src). It is exactly 1
        // inside x 0.2..0.8, y 0.004..0.84 (VIG_FS), so only the border strips are drawn.
        glBlendFunc(GL_ZERO, GL_SRC_COLOR)
        drawBox(vigProg, uVigBox, 0f, 0f, 0.2f, 1f)
        drawBox(vigProg, uVigBox, 0.8f, 0f, 1f, 1f)
        drawBox(vigProg, uVigBox, 0.2f, 0f, 0.8f, 0.004f)
        drawBox(vigProg, uVigBox, 0.2f, 0.84f, 0.8f, 1f)
        glDisable(GL_BLEND)
        return drawn
    }

    /** A quad over [x0]..[x1] x [y0]..[y1] of the frame (0..1, y up), clamped to it. */
    private fun drawBox(progId: Int, uBox: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val a = x0.coerceIn(0f, 1f); val b = y0.coerceIn(0f, 1f); val c = x1.coerceIn(0f, 1f); val d = y1.coerceIn(0f, 1f)
        if (c <= a || d <= b) return
        glUseProgram(progId)
        glUniform4f(uBox, a, b, c, d)
        glBindVertexArray(quadVao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
    }

    private fun drawQuad(progId: Int) {
        glUseProgram(progId)
        glBindVertexArray(quadVao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glBindVertexArray(0)
    }

    override fun stopped() {
        // Give the textures back (snappy plan v1: only dropping the names leaked ~45 MB of GPU
        // memory per Jungle start, and a 1 GB HY300 then swapped). The decoded index stays, so
        // coming back to this scene does not re-read the assets.
        if (textures.isNotEmpty() && android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT) {
            val ids = textures.values.filter { it != 0 }.toIntArray()
            if (ids.isNotEmpty()) glDeleteTextures(ids.size, ids, 0)
        }
        textures.clear()
        if (cellIbo.isNotEmpty() && android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT) {
            val ids = cellIbo.values.map { it.first }.toIntArray()
            glDeleteBuffers(ids.size, ids, 0)
        }
        cellIbo.clear()
    }

    private companion object {
        const val GRID = 12
        /** Texels a sampled mip level can spread alpha: level 5 (32 texels) and its bilinear tap. */
        const val MIP_REACH = 40

        /** Glow colours (linear-ish RGB): warm torch, cool moonlight, green moss. */
        val GLOWS = arrayOf(
            floatArrayOf(0.075f, 0.085f, 0.030f),
            floatArrayOf(0.030f, 0.055f, 0.095f),
            floatArrayOf(0.032f, 0.090f, 0.030f),
        )

        const val VS = """#version 300 es
layout(location = 0) in vec2 a_uv;
uniform vec2 u_res;
uniform vec2 u_origin;
uniform vec2 u_size;
uniform vec2 u_base;
uniform float u_mirror;
uniform vec2 u_sway;
uniform float u_squash;
uniform float u_time;
uniform float u_phase;
out vec2 v_uv;
out float v_flex;
void main() {
    v_uv = a_uv;
    vec2 rel = (a_uv - u_base) * u_size;
    rel.x *= u_mirror;
    rel.y *= 1.0 - u_squash;
    float d = length(rel / max(u_size.y, 1.0));
    float flex = clamp(d, 0.0, 1.0);
    flex *= flex;
    float fl = sin(u_time * 2.1 + u_phase + a_uv.y * 5.0 + a_uv.x * 3.0) * 0.18;
    vec2 off = u_sway * (flex + fl * flex);
    vec2 p = u_origin + rel + off;
    v_flex = flex;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision mediump float;
in vec2 v_uv;
in float v_flex;
uniform sampler2D u_tex;
uniform float u_lod;
uniform float u_bright;
out vec4 o;
void main() {
    vec4 c = texture(u_tex, v_uv, u_lod);
    if (c.a < 0.004) discard;
    // A leaf that bends towards the light catches a little more of it.
    float k = u_bright * (1.0 + 0.22 * v_flex);
    // Light rising from the moss: the lowest leaves are lit from below and their undersides
    // glow, which is what gives the owner's reference its depth. Baked into the sprite, the
    // light is flat from the front, so a gentle bottom-up gain restores the sense of a glow
    // coming off the ground (v3_13 measured flat).
    k *= 1.0 + 0.30 * smoothstep(0.45, 1.0, v_uv.y);
    float l = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
    // Richer greens: the rendered sprites are slightly grey, and on a black wall the saturation
    // is what separates a real plant from a painted one. In the highlights, though, boosting
    // saturation pushes the Calathea's silver stripes past white and they lose their tone, so
    // the boost fades out as the pixel gets bright.
    float sat = mix(1.34, 1.06, smoothstep(0.42, 0.92, l));
    vec3 col = mix(vec3(l), c.rgb, sat) * k;
    // A pale new leaf renders almost neutral grey, and on a black wall a grey leaf reads as white
    // paint (v3_9: the Calathea's top-right leaf). Nudge it towards leaf green by pulling red and
    // blue down, rather than repainting it: a full tint towards a green target turned the
    // Calathea's silver striping and the Anthurium's pale veins into bright mint-green blotches
    // with hard edges (v3_17), which looked like spilled paint.
    float mx = max(col.r, max(col.g, col.b));
    float mn = min(col.r, min(col.g, col.b));
    float chroma = mx > 0.001 ? (mx - mn) / mx : 0.0;
    float grey = 1.0 - smoothstep(0.03, 0.20, chroma);
    // Only a nudge, and only where the pixel is not already bright: the exporter now normalises
    // every sprite to one photometric mean and rolls the highlights off, so a genuinely bright
    // pixel is a leaf's silver band and must keep its own colour. At 0.45 strength this repainted
    // the Calathea's silver mint green -- flat patches with hard edges, like spilled paint
    // (v3_17). The bright-pixel guard leaves silver alone and still pulls a dim grey new leaf
    // back towards green.
    float dim = 1.0 - smoothstep(0.30, 0.60, mx);
    col = mix(col, col * vec3(0.86, 1.0, 0.84), grey * dim * 0.30);
    // Filmic gamma: darkens the midtones and highlights, so leaves separate from one another and
    // from the black wall. This is the depth cue the owner missed ("lighting is unbelievably
    // flat"); the sprites are rendered flat from the front, so the curve supplies the falloff.
    // 1.15, not 1.22: the exporter now anchors p90 (not the mean), so the sprites carry a real
    // highlight range again and a heavier curve crushed it (v3_18: 0.4 % bright pixels against
    // ref4's 6.9 %).
    col = pow(max(col, 0.0), vec3(1.15));
    // Soft-knee highlight rolloff. Everything below 0.72 is exactly as rendered; above it the
    // curve compresses smoothly towards 1. A wet specular then stays a bright green-white with
    // detail in it instead of turning into a flat white blob (v3_8: the top-right leaf).
    vec3 hi = max(col - 0.72, 0.0);
    col = min(col, vec3(0.72)) + 0.28 * (1.0 - exp(-hi / 0.28));
    o = vec4(max(col, 0.0), c.a);
}"""

        /** [QUAD_VS] over part of the frame only: `u_box` = x0, y0, x1, y1 (0..1, y up); same `v_p`. */
        const val BOX_VS = """#version 300 es
uniform vec4 u_box;
out vec2 v_p;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_p = mix(u_box.xy, u_box.zw, q);
    gl_Position = vec4(v_p * 2.0 - 1.0, 0.0, 1.0);
}"""

        const val QUAD_VS = """#version 300 es
out vec2 v_p;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_p = q;
    gl_Position = vec4(q * 2.0 - 1.0, 0.0, 1.0);
}"""

        /** A pool of warm light rising from the ground under one plant. */
        const val GLOW_FS = """#version 300 es
precision mediump float;
in vec2 v_p;
uniform vec3 u_glow;
uniform vec2 u_center;
uniform float u_radius;
uniform float u_k;
uniform float u_aspect;
out vec4 o;
void main() {
    vec2 d = (v_p - u_center) * vec2(u_aspect, 1.0);
    float r = length(d) / max(u_radius, 0.001);
    // Cubed, not squared: a tight pool that dies out well before the next plant, so several
    // plants never sum into a lit band across the floor (owner, ref1: no lit ground strip).
    float k = 1.0 - smoothstep(0.0, 1.0, r);
    k = k * k * k * u_k;
    o = vec4(u_glow * k, 1.0);
}"""

        /**
         * A soft, near-black mound of moss under one plant. Alpha-blended (not additive), so it
         * darkens rather than lights: it hides the cut stem of a potted model and gives the plant
         * something to stand on, without the lit ground band the owner rejected in ref1.
         */
        const val MOUND_FS = """#version 300 es
precision mediump float;
in vec2 v_p;
uniform vec2 u_center;
uniform vec2 u_rad;
uniform float u_k;
out vec4 o;
void main() {
    vec2 d = (v_p - u_center) / max(u_rad, vec2(0.001));
    float r = length(d);
    // Fades from the centre out, so there is no hard rim anywhere: the owner's note on ref1 was
    // that the ground light must blend into the dark around every edge.
    float a = 1.0 - smoothstep(0.0, 1.0, r);
    a = a * a;
    // Dark moss, not lit ground: at 0.085 green the three mounds summed into a bright band across
    // the bottom of the wall (v3_14). The reference's moss reads at about 0.03 and is only visible
    // where a plant's own glow catches it.
    vec3 col = mix(vec3(0.003, 0.005, 0.002), vec3(0.020, 0.030, 0.012), a);
    o = vec4(col, a * u_k);
}"""

        /** Closed vignette: the frame reaches true black before any edge. */
        const val VIG_FS = """#version 300 es
precision mediump float;
in vec2 v_p;
out vec4 o;
void main() {
    float ex = smoothstep(0.0, 0.20, min(v_p.x, 1.0 - v_p.x));
    // Shorter at the bottom than at the top: the plants stand on the ground line and a deep
    // bottom fade cut their fronds off (v3_8/v3_9). 0.4 % is just enough to hide the sprite edge
    // while letting the moss mound reach the bottom of the wall, as in the owner's reference
    // (at 1.5 % the last 6 rows were pure black, v3_12).
    float ey = smoothstep(0.0, 0.004, v_p.y) * smoothstep(0.0, 0.16, 1.0 - v_p.y);
    o = vec4(vec3(ex * ey), 1.0);
}"""
    }
}
