package io.github.bogdanr.polyorama.agent.scene.flora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.scenes.R
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.scene.Gl
import io.github.bogdanr.polyorama.agent.scene.SceneDraw
import io.github.bogdanr.polyorama.agent.scene.SceneStats
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.agent.scene.SceneSnap
import io.github.bogdanr.polyorama.core.flora.FloraCatalog
import io.github.bogdanr.polyorama.core.flora.FloraMix
import io.github.bogdanr.polyorama.core.flora.FloraScene
import io.github.bogdanr.polyorama.core.flora.Placed
import io.github.bogdanr.polyorama.core.flora.Sprite
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.scene.Wind
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The Jungle scene (plans flora-jungle-night v3, flora-jungle v4): photographic plant sprites on
 * pure black, placed by [FloraScene] as one forest seen from this wall.
 *
 * The plants are not drawn from geometry: each one is a rendered photograph of a real plant
 * (Blender + a scanned model, lit like the owner's reference ref4), cut out to its alpha bounds.
 * This renderer only moves them. A fine grid is bent by the shared [Wind] model, more at the
 * leaf tips than at the stem, so a plant sways like a plant and not like a card.
 *
 * Depth comes from three things, all cheap: a far plant is smaller (its real height over its
 * distance), drawn through a high mip level (a free blur) and sunk into the night mist
 * ([FloraScene.haze]: dimmer and cooler), while a vignette multiplies the frame down to true black
 * at the edges.
 *
 * Sprites decode off the GL thread and upload one per frame, so the wall fades in over a second
 * instead of freezing while the first frame is prepared.
 *
 * The sprites are not in the APK (J13): [FloraStore] fetches them from the Polyorama bucket, the
 * Jungle mix at start and any other entry's packs when a wall first shows it. Until an entry's
 * packs are all here the wall says so in one quiet line, then the forest fades in.
 */
class FloraDraw(private val ctx: Context) : SceneDraw {

    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var ibo = 0
    private var indexCount = 0
    private var vigProg = 0
    private var quadVao = 0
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
    private var uHaze = 0
    private var uTint = 0
    private var uFade = 0
    private var uDay = 0
    private var uNoise = 0
    private var uPatch = 0
    private var uSunCol = 0
    private var uHazeCol = 0

    // The Forest by day (J12): a sky behind the trees, a sunlit moss floor, and the sun patches
    // that fall through the canopy (a tileable noise texture, also used by the sprites).
    private var skyProg = 0
    private var uSkyBox = 0; private var uSkyHz = 0; private var uSkyHaze = 0; private var uSkyTop = 0; private var uSkyFade = 0
    private var groundProg = 0
    private var uGrBox = 0; private var uGrRes = 0; private var uGrF = 0; private var uGrEye = 0; private var uGrHz = 0
    private var uGrView = 0; private var uGrTex = 0; private var uGrNoise = 0; private var uGrSun = 0; private var uGrHaze = 0; private var uGrFade = 0
    private var noiseTex = 0
    private var mossTex = 0
    @Volatile private var mossBmp: Bitmap? = null
    @Volatile private var mossLoading = false
    /** The daylight behind the plants: 0 at night, eases to 1 by day (never in one frame). */
    private var bgFade = 0f

    private val textures = HashMap<String, Int>()
    private val queue = ConcurrentLinkedQueue<Triple<Sprite, Bitmap, IntArray>>()
    /** Per sprite: its own index buffer with only the grid cells it can light, and its length. */
    private val cellIbo = HashMap<String, Pair<Int, Int>>()

    /** The catalog's sprites (the whole index, fetched or not, so every wall lays out the same forest). */
    private var sprites: List<Sprite> = emptyList()
    private var catalogId = ""

    /** The "bringing the plants" line while an entry's packs download (GL thread). */
    private var msgProg = 0
    private var uMsgBox = 0; private var uMsgTex = 0; private var uMsgAlpha = 0
    private var msgTex = 0
    private var msgKey = ""
    private var msgW = 0; private var msgH = 0
    private var msgSince = -1.0

    /**
     * Only the species the selected Plants entry can show are decoded (J12): the Forest by day's
     * 2048 px trees would otherwise sit in GPU memory under the jungle too. [wantKey] is the
     * entry they were chosen for; [asked] the sprite ids decoded or on their way (GL thread).
     */
    @Volatile private var wanted: Set<String> = emptySet()
    private var wantKey = -1
    private val asked = HashSet<String>()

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

    /**
     * A new layout never replaces the old one in a single frame (design: nothing changes state in
     * one frame). On a scene start the plants used to pop in as their textures arrived, and the
     * switch to the 720p surface ([SceneView]) laid them out a second time a moment later, so they
     * jumped (owner on p1, 2026-11-06: "the screen is flashing and objects move around"). Now the
     * old layout fades out, the new one waits until every texture it draws is loaded, then fades in.
     */
    private var next: List<Placed>? = null
    private var fade = 0f
    private var lastT = -1.0

    /** Amount `one`: what this wall showed last, so a new pick never repeats it (owner: "the same palm"). */
    private var soloKey = ""
    private var soloAvoid: String? = null
    private var soloLast: String? = null

    // Kinect rustle (owner 2026-10-19: no setting, on whenever a camera is present). The body
    // points are projected to wall px once per frame, then each plant is pushed away from the
    // nearest one. Scratch arrays, reused: no garbage on the GL thread.
    private val bodySnap = BodySnap()
    private val bodyPts = FloatArray(BodySnap.MAX * BodyFrame.Staples.POINTS * 3)
    private val bodyQ = FloatArray(3)
    private var bodyN = 0
    private var touchActive = false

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
        uHaze = glGetUniformLocation(prog, "u_haze")
        uTint = glGetUniformLocation(prog, "u_tint")
        uFade = glGetUniformLocation(prog, "u_fade")
        uDay = glGetUniformLocation(prog, "u_day")
        uNoise = glGetUniformLocation(prog, "u_noise")
        uPatch = glGetUniformLocation(prog, "u_patch")
        uSunCol = glGetUniformLocation(prog, "u_sunCol")
        uHazeCol = glGetUniformLocation(prog, "u_hazeCol")

        vigProg = Gl.program(BOX_VS, VIG_FS)
        uVigBox = glGetUniformLocation(vigProg, "u_box")

        skyProg = Gl.program(BOX_VS, DAY_SKY_FS)
        uSkyBox = glGetUniformLocation(skyProg, "u_box"); uSkyHz = glGetUniformLocation(skyProg, "u_hz")
        uSkyHaze = glGetUniformLocation(skyProg, "u_hazeCol"); uSkyTop = glGetUniformLocation(skyProg, "u_skyCol")
        uSkyFade = glGetUniformLocation(skyProg, "u_fade")
        groundProg = Gl.program(BOX_VS, DAY_GROUND_FS)
        uGrBox = glGetUniformLocation(groundProg, "u_box"); uGrRes = glGetUniformLocation(groundProg, "u_res")
        uGrF = glGetUniformLocation(groundProg, "u_f"); uGrEye = glGetUniformLocation(groundProg, "u_eye")
        uGrHz = glGetUniformLocation(groundProg, "u_hz"); uGrView = glGetUniformLocation(groundProg, "u_view")
        uGrTex = glGetUniformLocation(groundProg, "u_tex"); uGrNoise = glGetUniformLocation(groundProg, "u_noise")
        uGrSun = glGetUniformLocation(groundProg, "u_sunCol"); uGrHaze = glGetUniformLocation(groundProg, "u_hazeCol")
        uGrFade = glGetUniformLocation(groundProg, "u_fade")
        noiseTex = makeNoise()
        mossTex = 0

        buildGrid()
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); quadVao = ids[0]

        msgProg = Gl.program(BOX_VS, MSG_FS)
        uMsgBox = glGetUniformLocation(msgProg, "u_box"); uMsgTex = glGetUniformLocation(msgProg, "u_tex")
        uMsgAlpha = glGetUniformLocation(msgProg, "u_alpha")
        msgTex = 0; msgKey = ""

        // A new GL context (the scene was left and re-entered): the texture names are gone, so
        // decode again ([draw] asks for what the selected entry needs). The index is kept.
        textures.clear(); asked.clear(); wantKey = -1
    }

    /**
     * Takes the store's catalog when it changed (first fetch, or a publish): a new index means a
     * new forest, so the old textures and layout go.
     */
    private fun syncCatalog(store: FloraStore?) {
        val cat = store?.catalog ?: return
        if (cat.id == catalogId && cat.sprites == sprites) return
        catalogId = cat.id
        if (cat.sprites == sprites) return
        sprites = cat.sprites
        freeTextures()
        asked.clear(); wantKey = -1; placedKey = ""; next = null
    }

    /** Decodes [list] into the upload queue (off the GL thread), skipping what is no longer wanted. */
    private fun decode(list: List<Sprite>) {
        try {
            for (s in list) {
                if (s.species !in wanted) continue
                try {
                    val f = SceneHost.current.flora?.file(s.species, s.file) ?: continue
                    val bmp = BitmapFactory.decodeFile(f.path)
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
     * Keeps exactly the textures Plants entry [mixIdx] can show: frees the others, decodes what is
     * missing. Also re-decodes after [stopped] dropped the texture names without a new GL surface
     * (the scene was left and re-entered in the same context, which happens whenever the lamp or
     * the launcher takes the wall); without that the wall stayed black.
     */
    private fun ensureTextures(mixIdx: Int, store: FloraStore?) {
        val all = sprites
        store?.ensure(FloraMix.packs(mixIdx))
        if (all.isEmpty()) return
        if (mixIdx != wantKey) {
            wantKey = mixIdx
            val want = FloraMix.packs(mixIdx)
            wanted = want
            val drop = textures.keys.filter { id -> all.firstOrNull { it.id == id }?.species !in want }
            if (drop.isNotEmpty()) {
                glDeleteTextures(drop.size, drop.mapNotNull { textures.remove(it) }.toIntArray(), 0)
                drop.forEach { id -> cellIbo.remove(id)?.let { glDeleteBuffers(1, intArrayOf(it.first), 0) } }
            }
            asked.retainAll(textures.keys)
        }
        if (decoding) return
        // Only what is on this unit: a pack still downloading is asked for once it lands.
        val here = store?.installed ?: emptySet()
        val missing = all.filter { it.species in wanted && it.species in here && it.id !in asked }
        if (missing.isEmpty()) return
        asked += missing.map { it.id }
        decoding = true
        Thread({ try { decode(missing) } finally { decoding = false } }, "flora-load").apply { isDaemon = true }.start()
    }

    /**
     * The sun patches: a tileable value noise (three octaves), one channel, 128 px. The patches
     * are where it is above ~0.55: soft-edged blobs, a few per tile, as light through a canopy.
     */
    private fun makeNoise(): Int {
        val n = NOISE_PX
        val rnd = java.util.Random(0x5017L)
        val out = FloatArray(n * n)
        var amp = 1f
        for (cells in intArrayOf(8, 16, 32)) {
            val lat = FloatArray(cells * cells) { rnd.nextFloat() }
            val step = n / cells
            for (y in 0 until n) for (x in 0 until n) {
                val gx = x / step; val gy = y / step
                var fx = (x % step).toFloat() / step; var fy = (y % step).toFloat() / step
                fx = fx * fx * (3f - 2f * fx); fy = fy * fy * (3f - 2f * fy)
                fun v(i: Int, j: Int) = lat[(j % cells) * cells + (i % cells)]
                val a = v(gx, gy) + (v(gx + 1, gy) - v(gx, gy)) * fx
                val b = v(gx, gy + 1) + (v(gx + 1, gy + 1) - v(gx, gy + 1)) * fx
                out[y * n + x] += (a + (b - a) * fy) * amp
            }
            amp *= 0.7f
        }
        val lo = out.min(); val hi = out.max()
        val buf = java.nio.ByteBuffer.allocateDirect(n * n)
        for (v in out) buf.put(((v - lo) / (hi - lo) * 255f).toInt().coerceIn(0, 255).toByte())
        buf.position(0)
        val ids = IntArray(1)
        glGenTextures(1, ids, 0)
        glBindTexture(GL_TEXTURE_2D, ids[0])
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, n, n, 0, GL_RED, GL_UNSIGNED_BYTE, buf)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
        return ids[0]
    }

    /** The forest floor texture, decoded off the GL thread the first time the day needs it. */
    private fun ensureMoss() {
        val bmp = mossBmp
        if (bmp != null) {
            mossBmp = null
            val ids = IntArray(1)
            glGenTextures(1, ids, 0)
            glBindTexture(GL_TEXTURE_2D, ids[0])
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
            glGenerateMipmap(GL_TEXTURE_2D)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
            bmp.recycle()
            mossTex = ids[0]
            return
        }
        if (mossTex != 0 || mossLoading) return
        val store = SceneHost.current.flora ?: return
        if (FloraCatalog.FLOOR !in store.installed) return
        mossLoading = true
        Thread({
            try {
                mossBmp = BitmapFactory.decodeFile(store.file(FloraCatalog.FLOOR, FloraCatalog.FLOOR_FILE).path)
            } catch (e: Exception) {
                SceneStats.err("flora: ${FloraCatalog.FLOOR_FILE} $e")
            } finally {
                mossLoading = false
            }
        }, "flora-moss").apply { isDaemon = true }.start()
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
            if (s.species !in wanted || textures.containsKey(s.id)) { bmp.recycle(); continue }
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

    /**
     * Projects the Kinect's people to wall px for the rustle. A no-op on a wall without a camera:
     * the owner's rule is that a Kinect is always on when it is present, with no setting.
     */
    private fun readBodies(w: Int, h: Int) {
        bodyN = 0
        touchActive = false
        // The host keeps the camera's feed alive while the scene runs (it idles again 2.5 s after).
        if (!SceneHost.current.bodies(bodySnap)) return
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

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val mixIdx = p.getOrElse(0) { 0 }
        val store = SceneHost.current.flora
        syncCatalog(store)
        ensureTextures(mixIdx, store)
        upload()
        val all = sprites
        if (w <= 0 || h <= 0) return 0
        // Still downloading this entry's plants (J13): one quiet line instead of a black wall,
        // once it has taken longer than a moment.
        val packs = FloraMix.packs(mixIdx)
        if (store == null || all.isEmpty() || (placed.isEmpty() && store.missing(packs).isNotEmpty())) {
            if (msgSince < 0) msgSince = tS
            wantFps = 10
            val shown = tS - msgSince - MSG_DELAY_S
            if (shown <= 0) return 0
            val text = if (store == null || store.failed(packs)) ctx.getString(R.string.flora_fetch_failed)
                else ctx.getString(R.string.flora_fetching, ((store.progress(packs) * 100).toInt() / 5) * 5)
            drawMessage(text, w, h, (shown / MSG_FADE_S).toFloat().coerceIn(0f, 1f))
            return 1
        }
        msgSince = -1.0

        val amount = p.getOrElse(1) { FloraScene.FOREST }
        val windIdx = p.getOrElse(2) { 1 }

        // Every wall grows the same forest from the room's seed and looks at it in its own
        // direction (plan flora-jungle v4, P1), in the room's left-to-right order.
        val key = "${s.seed}|$w|$h|$amount|$mixIdx|${s.strip}/${s.strips}"
        if (key != placedKey) {
            placedKey = key
            // One plant: a new scene or setting picks again, away from what this wall showed last;
            // a surface resize (same scene, same settings) keeps the pick.
            val sk = "${s.seed}|$amount|$mixIdx|${s.strip}"
            if (amount == FloraScene.ONE && sk != soloKey) {
                soloKey = sk
                soloAvoid = soloLast
            }
            next = FloraScene.layout(all, s.seed, FloraScene.viewDeg(s.strip, s.strips), w, h, amount, FloraMix.of(mixIdx),
                avoid = if (amount == FloraScene.ONE) soloAvoid else null, stand = FloraMix.stand(mixIdx))
            if (amount == FloraScene.ONE) soloLast = next!!.singleOrNull()?.sprite?.id
            android.util.Log.i("flora", "${w}x$h params=$p placed=" +
                next!!.joinToString(" ") { "${it.sprite.id}@${it.cx.toInt()},${it.baseY.toInt()}h${it.height.toInt()}d${it.depth}" })
        }
        val dt = if (lastT < 0.0) 0f else (tS - lastT).toFloat().coerceIn(0f, 0.1f)
        lastT = tS
        val pending = next
        if (pending != null) {
            if (fade > 0f && placed.isNotEmpty()) {
                fade = (fade - dt / FADE_OUT_S).coerceAtLeast(0f)
            } else if (pending.all { textures.containsKey(it.sprite.id) }) {
                placed = pending
                next = null
                fade = 0f
            } else {
                placed = emptyList()
            }
        } else if (fade < 1f) {
            fade = (fade + dt / FADE_IN_S).coerceAtMost(1f)
        }

        val worldW = s.worldW(w.toDouble())
        val worldX = s.left(w.toDouble())
        val wind = Wind.wind(s.seed, windIdx, tS, worldX + w / 2.0, worldW)
        val gusting = Wind.gustActive(s.seed, windIdx, tS, worldX, worldX + w, worldW)
        readBodies(w, h)
        wantFps = when {
            gusting || touchActive || fade < 1f || next != null -> 30
            windIdx == 0 -> 10
            else -> 20
        }

        val stand = FloraMix.stand(mixIdx)
        val day = stand.day
        val tintDay = TINTS[(p.getOrElse(3) { 0 }).coerceIn(0, TINTS.size - 1)]
        val sunCol = floatArrayOf(DAY_SUN[0] * tintDay[0], DAY_SUN[1] * tintDay[1], DAY_SUN[2] * tintDay[2])
        bgFade = if (day) (bgFade + dt / FADE_IN_S).coerceAtMost(1f) else (bgFade - dt / FADE_IN_S).coerceAtLeast(0f)
        if (day) ensureMoss()
        if (bgFade > 0f) {
            // Forest by day: the bright haze between the trunks, lighter up towards the canopy
            // gaps, then the sunlit floor below the horizon, fading into the same haze far off
            // (so there is no line where they meet).
            val bg = bgFade * bgFade * (3f - 2f * bgFade)
            val hzY = 1f - stand.horizon
            glDisable(GL_BLEND)
            glUseProgram(skyProg)
            glUniform1f(uSkyHz, hzY)
            glUniform3f(uSkyHaze, DAY_HAZE[0], DAY_HAZE[1], DAY_HAZE[2]); glUniform3f(uSkyTop, DAY_SKY[0], DAY_SKY[1], DAY_SKY[2])
            glUniform1f(uSkyFade, bg)
            drawBox(skyProg, uSkyBox, 0f, if (mossTex != 0) hzY else 0f, 1f, 1f)
            if (mossTex != 0) {
                glUseProgram(groundProg)
                glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, mossTex)
                glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, noiseTex)
                glActiveTexture(GL_TEXTURE0)
                glUniform1i(uGrTex, 1); glUniform1i(uGrNoise, 2)
                glUniform2f(uGrRes, w.toFloat(), h.toFloat())
                glUniform1f(uGrF, FloraScene.focal(w, stand.fovDeg)); glUniform1f(uGrEye, FloraScene.EYE_M)
                glUniform1f(uGrHz, h * stand.horizon)
                // Each wall walks its own patch of ground (texture offset by its direction).
                val view = FloraScene.viewDeg(s.strip, s.strips)
                glUniform2f(uGrView, view * 0.37f, view * 0.11f)
                glUniform3f(uGrSun, sunCol[0], sunCol[1], sunCol[2]); glUniform3f(uGrHaze, DAY_HAZE[0], DAY_HAZE[1], DAY_HAZE[2])
                glUniform1f(uGrFade, bg)
                drawBox(groundProg, uGrBox, 0f, 0f, 1f, hzY)
            }
        }

        glEnable(GL_BLEND)
        // Jungle v4: no glow pools and no moss mounds. The pools were the studio look (the design
        // system has no glows) and the mounds hid the cut stems of v3's potted models; together
        // they cost ~105 ms a frame at 1080p on p1 (2026-11-06). `glow` now only tints the light.
        val tint = TINTS[(p.getOrElse(3) { 0 }).coerceIn(0, TINTS.size - 1)]
        val plantsOn = io.github.bogdanr.polyorama.agent.scene.GpuTimer.mark("jungle:plants")
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA) // straight-alpha sprites

        glUseProgram(prog)
        glUniform2f(uRes, w.toFloat(), h.toFloat())
        glUniform1i(uTex, 0)
        glUniform1f(uDay, if (day) 1f else 0f)
        if (day) {
            glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, noiseTex)
            glUniform1i(uNoise, 2)
            glUniform3f(uSunCol, sunCol[0], sunCol[1], sunCol[2]); glUniform3f(uHazeCol, DAY_HAZE[0], DAY_HAZE[1], DAY_HAZE[2])
        }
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
            // Jungle v4 (P3): the night mist dims and cools with distance, continuously, instead
            // of v3's two tiers (heroes vs. a dim back layer): the forest has every depth now.
            // By day the distance is a bright haze instead (aerial perspective), and the light is
            // the sprite's own daylight render with the sun patches on it.
            val haze = if (day) dayHaze(pl.depth) else FloraScene.haze(pl.depth)
            val bright = if (day) 1f else 1f - haze
            // Rocks, stumps and mushrooms do not move in the wind or under a hand (owner).
            val rigid = pl.sprite.species in FloraMix.RIGID
            val lod = (1f - pl.depth).coerceIn(0f, 1f) * 1.8f
            // The layout reserves SWAY of the sprite's width on both sides for wind and touch
            // (FloraScene.fit), so the renderer must never ask for more. The shader scales the
            // offset by up to 1.18 (flex + its 0.18 ripple), hence the divisor. Wind is sized
            // from the width, not the height, so a narrow tall plant and a wide clump swing the
            // same fraction of their own width and both stay inside the reserve.
            val cap = pl.width * FloraScene.SWAY / 1.18f
            val swayPx = if (rigid) 0f else cap * (0.25f + wind.toFloat()) / 1.25f
            val phase = ((pl.seed ushr 7) and 0xffff).toFloat() / 65535f * 6.2832f
            // Kinect rustle: push the plant away from the nearest hand/body point, strongest when
            // it is right at the leaves. It shares the sway reserve with the wind, so the sum is
            // clamped below; alone it can use the whole envelope.
            var tx = 0f
            var ty = 0f
            if (touchActive && !rigid) {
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
            glUniform1f(uSquash, if (rigid) 0f else 0.018f * wind.toFloat())
            if (day) {
                // Sun patches about PATCH_M across, fixed to the plant (they sway with it).
                val hm = pl.sprite.metres
                // Taller than wide: a high sun's light lies along a standing trunk.
                glUniform2f(uPatch, hm * pl.sprite.aspect / (PATCH_M * NOISE_CELLS), hm * 0.55f / (PATCH_M * NOISE_CELLS))
            }
            glUniform1f(uTime, tS.toFloat())
            glUniform1f(uPhase, phase)
            glUniform1f(uLod, lod)
            glUniform1f(uBright, bright)
            glUniform1f(uHaze, haze)
            glUniform1f(uFade, fade * fade * (3f - 2f * fade))
            glUniform3f(uTint, tint[0], tint[1], tint[2])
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

    /** [text] centred on the wall, Design BODY size in TEXT grey, faded in by [alpha]. */
    private fun drawMessage(text: String, w: Int, h: Int, alpha: Float) {
        val key = "$text|$w"
        if (key != msgKey || msgTex == 0) {
            msgKey = key
            if (msgTex != 0) glDeleteTextures(1, intArrayOf(msgTex), 0)
            val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
                textSize = Design.BODY * w / Design.W.toFloat()
                color = Design.TEXT
            }
            val wpx = (w * 0.7f).toInt()
            val l = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, wpx)
                .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).build()
            val bmp = Bitmap.createBitmap(wpx, l.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            l.draw(android.graphics.Canvas(bmp))
            val ids = IntArray(1)
            glGenTextures(1, ids, 0)
            glBindTexture(GL_TEXTURE_2D, ids[0])
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            msgW = bmp.width; msgH = bmp.height
            bmp.recycle()
            msgTex = ids[0]
        }
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // a Bitmap is premultiplied
        glUseProgram(msgProg)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, msgTex)
        glUniform1i(uMsgTex, 0)
        glUniform1f(uMsgAlpha, alpha * alpha * (3f - 2f * alpha))
        val x0 = (w - msgW) / 2f / w; val y0 = (h - msgH) / 2f / h
        drawBox(msgProg, uMsgBox, x0, y0, x0 + msgW.toFloat() / w, y0 + msgH.toFloat() / h)
        glDisable(GL_BLEND)
    }

    private fun freeTextures() {
        val gl = android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT
        if (gl && textures.isNotEmpty()) {
            val ids = textures.values.filter { it != 0 }.toIntArray()
            if (ids.isNotEmpty()) glDeleteTextures(ids.size, ids, 0)
        }
        textures.clear()
        if (gl && cellIbo.isNotEmpty()) glDeleteBuffers(cellIbo.size, cellIbo.values.map { it.first }.toIntArray(), 0)
        cellIbo.clear()
    }

    override fun stopped() {
        // The next start fades in from black with a fresh layout.
        placed = emptyList(); next = null; placedKey = ""; fade = 0f; lastT = -1.0; bgFade = 0f; msgSince = -1.0
        asked.clear(); wantKey = -1
        if (msgTex != 0 && android.opengl.EGL14.eglGetCurrentContext() != android.opengl.EGL14.EGL_NO_CONTEXT) glDeleteTextures(1, intArrayOf(msgTex), 0)
        msgTex = 0; msgKey = ""
        // Give the textures back (snappy plan v1: only dropping the names leaked ~45 MB of GPU
        // memory per Jungle start, and a 1 GB HY300 then swapped). The catalog's index stays.
        freeTextures()
    }

    private companion object {
        const val GRID = 12
        /** Layout change: the old plants fade out, then the new ones in (design `PAGE_MS` scale). */
        const val FADE_OUT_S = 0.3f
        const val FADE_IN_S = 0.6f
        /** Texels a sampled mip level can spread alpha: level 5 (32 texels) and its bilinear tap. */
        const val MIP_REACH = 40

        /** Forest by day: the sun (times the Glow tint), the haze between the trunks, the sky up in the canopy gaps. */
        val DAY_SUN = floatArrayOf(1.00f, 0.95f, 0.84f)
        val DAY_HAZE = floatArrayOf(0.50f, 0.58f, 0.54f)
        val DAY_SKY = floatArrayOf(0.68f, 0.76f, 0.78f)
        /** The sun-patch noise: its size in px, its coarsest lattice (blobs per tile side), a blob's size in metres. */
        const val NOISE_PX = 128
        const val NOISE_CELLS = 8f
        const val PATCH_M = 0.8f
        /** The download line: shown after [MSG_DELAY_S] (a quick fetch shows nothing), faded in over [MSG_FADE_S]. */
        const val MSG_DELAY_S = 1.5
        const val MSG_FADE_S = 0.4

        /** Aerial perspective by day: how much a plant at [depth] has sunk into the bright haze. */
        fun dayHaze(depth: Float): Float = 0.72f * Math.pow((1f - depth.coerceIn(0f, 1f)).toDouble(), 1.3).toFloat()

        /** Light tints of the `glow` setting: warm, cool moonlight, green. */
        val TINTS = arrayOf(
            floatArrayOf(1.05f, 1.0f, 0.90f),
            floatArrayOf(0.90f, 0.97f, 1.10f),
            floatArrayOf(0.94f, 1.05f, 0.92f),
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
uniform float u_haze;
uniform vec3 u_tint;
uniform float u_fade;
uniform float u_day;
uniform sampler2D u_noise;
uniform vec2 u_patch;
uniform highp float u_phase;
uniform vec3 u_sunCol;
uniform vec3 u_hazeCol;
out vec4 o;
void main() {
    vec4 c = texture(u_tex, v_uv, u_lod);
    if (c.a < 0.004) discard;
    if (u_day > 0.5) {
        // The Forest by day (J12): the sprite is a daylight render already; a light grade, the
        // sun patches through the canopy (fixed to the plant, so they sway with it), a soft
        // highlight roll-off, then the bright haze of distance.
        float ld = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
        vec3 cd = mix(vec3(ld), c.rgb, 1.12);
        float n = texture(u_noise, vec2(v_uv.x, 1.0 - v_uv.y) * u_patch + vec2(u_phase * 0.37, u_phase * 0.61)).r;
        float lit = smoothstep(0.54, 0.62, n);
        cd *= mix(vec3(0.80), u_sunCol * 1.28, lit);
        vec3 hd = max(cd - 0.80, 0.0);
        cd = min(cd, vec3(0.80)) + 0.20 * (1.0 - exp(-hd / 0.20));
        o = vec4(mix(cd, u_hazeCol, u_haze) * u_fade, c.a);
        return;
    }
    // A leaf that bends towards the light catches a little more of it.
    float k = u_bright * (1.0 + 0.22 * v_flex);
    // (v3 added a bottom-up gain here for its glow from below; the v4 night rig lights the
    // sprites from above, so they carry their own light.)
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
    // Night mist (plan flora-jungle v4, P3): a far plant loses its colour towards a cool grey,
    // the way distant foliage does in the dark; [u_bright] already dimmed it by the same amount.
    float lh = dot(col, vec3(0.2126, 0.7152, 0.0722));
    col = mix(col, lh * vec3(0.78, 0.90, 1.10), u_haze) * u_tint * u_fade;
    o = vec4(max(col, 0.0), c.a);
}"""

        /** [QUAD_VS] over part of the frame only: `u_box` = x0, y0, x1, y1 (0..1, y up); same `v_p`. */
        /** Forest by day: the haze between the trunks, lighter towards the canopy gaps above. */
        const val DAY_SKY_FS = """#version 300 es
precision mediump float;
in vec2 v_p;
uniform float u_hz;
uniform vec3 u_hazeCol;
uniform vec3 u_skyCol;
uniform float u_fade;
out vec4 o;
void main() {
    float t = smoothstep(u_hz, 1.0, v_p.y);
    o = vec4(mix(u_hazeCol, u_skyCol, t) * u_fade, 1.0);
}"""

        /**
         * Forest by day: the floor in perspective (a photographed CC0 forest floor, greened towards
         * moss), sun patches on it from the same noise as the plants, and far off it sinks into
         * exactly the haze the sky starts with, so the horizon has no line.
         */
        const val DAY_GROUND_FS = """#version 300 es
precision highp float;
in vec2 v_p;
uniform vec2 u_res;
uniform float u_f;
uniform float u_eye;
uniform float u_hz;
uniform vec2 u_view;
uniform sampler2D u_tex;
uniform sampler2D u_noise;
uniform vec3 u_sunCol;
uniform vec3 u_hazeCol;
uniform float u_fade;
out vec4 o;
void main() {
    float yb = max((1.0 - v_p.y) * u_res.y - u_hz, 0.5);
    float d = u_f * u_eye / yb;
    vec2 g = vec2((v_p.x - 0.5) * u_res.x * d / u_f, d) + u_view;
    vec3 tex = texture(u_tex, g / 2.2).rgb;
    vec3 moss = mix(tex, tex * vec3(0.72, 1.12, 0.55), 0.55);
    float lit = smoothstep(0.54, 0.62, texture(u_noise, g / 6.0).r);
    vec3 col = moss * mix(vec3(0.58), u_sunCol * 1.45, lit);
    col = mix(col, u_hazeCol, smoothstep(2.5, 24.0, d));
    o = vec4(col * u_fade, 1.0);
}"""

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

        /** Closed vignette: the frame reaches true black before any edge. */
        const val MSG_FS = """#version 300 es
precision mediump float;
uniform highp vec4 u_box; // highp as in BOX_VS: a precision mismatch fails the link on Mali
uniform sampler2D u_tex;
uniform float u_alpha;
in vec2 v_p;
out vec4 o;
void main() {
    vec2 uv = (v_p - u_box.xy) / (u_box.zw - u_box.xy);
    o = texture(u_tex, vec2(uv.x, 1.0 - uv.y)) * u_alpha;
}"""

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
