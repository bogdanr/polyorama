package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.photos.GalleryFeed
import io.github.bogdanr.polyorama.agent.photos.PhotoLoader
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.core.photos.ChangeSchedule
import io.github.bogdanr.polyorama.core.photos.Gallery
import io.github.bogdanr.polyorama.core.photos.Salon
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * "Galerie" (photo gallery plan v1 phase 2): photos from Immich in frames on the real wall. The
 * projected black is the wall, so only the frames are lit: no picture lights, no wall wash and no
 * museum labels (owner, 2026-10-16).
 *
 * Per wall: the salon hang ([Gallery.frames], mirrored on odd walls), photos from a [GalleryFeed]
 * (this wall's share of the collection), decoded by a [PhotoLoader] (RAM only, one upload per
 * frame). When frames change comes from the shared [ChangeSchedule] (seed + show clock): one frame
 * in the whole room at a time. A change: the frame's light dims, the new photo crosses over the
 * old one, the light comes back. A photo that isn't loaded in time keeps its frame dim until it is.
 *
 * One pass in this picture's pixels (y up): the frames (moulding, mat and photo in one shader,
 * one quad each). Photos are decoded at the biggest frame's size ([Gallery.largestPhotoPx]), so
 * the textures of a whole wall stay under ~10 MB.
 */
class GalleryDraw(private val ctx: Context) : SceneDraw {
    private val def = Scenes.GALLERY

    private var vao = 0
    private var frameProg = 0
    private val uf = HashMap<String, Int>()

    private var runKey = ""
    private var feed: GalleryFeed? = null
    private var loader: PhotoLoader? = null
    private var schedKey = ""
    private var schedule: ChangeSchedule? = null
    private var layoutKey = ""
    private var frames: List<Gallery.Frame> = emptyList()
    private var states: Array<FrameState> = emptyArray()
    private var wanted: List<String> = emptyList()
    private var message: Label? = null
    private var messageText = ""
    /** Texture names freed while no context was current: deleted on the next frame. */
    private val orphans = ArrayList<Int>()
    private var lastT = Double.NaN
    @Volatile private var animating = false

    private class FrameState {
        var shown: String? = null
        var prev: String? = null
        var fadeT0 = -1e9
        var light = Gallery.DIM_LEVEL
        var appear = 0.0
        var crop: Salon.Crop? = null
        var prevCrop: Salon.Crop? = null
    }

    private class Label(val tex: Int, val aspect: Float)

    /** 15 fps while something moves, 4 while the room is still (a frame of a 25 s cycle). */
    override val wantFps: Int get() = if (animating) 15 else 4

    override fun created() {
        // A new context: every old texture name is gone with the old one.
        loader?.release(glAlive = false)
        message = null; messageText = ""; orphans.clear()
        states.forEach { it.shown = null; it.prev = null; it.appear = 0.0 }
        wanted = emptyList()
        vao = Gfx.vao()
        frameProg = Gl.program(VS_RECT, FS_FRAME)
        for (n in listOf("u_res", "u_quad", "u_rect", "u_inset", "u_style", "u_light", "u_alpha", "u_mix", "u_crop0", "u_crop1",
            "u_tex0", "u_tex1")) uf[n] = glGetUniformLocation(frameProg, n)
    }

    override fun stopped() {
        val alive = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        feed?.close(); feed = null
        loader?.let { l -> orphans += l.release(alive).toList(); l.close() }
        loader = null
        val texes = listOfNotNull(message?.tex)
        message = null; messageText = ""
        if (alive) deleteAll(texes + orphans) else orphans += texes
        if (alive) orphans.clear()
        runKey = ""; schedKey = ""; layoutKey = ""; states = emptyArray(); wanted = emptyList()
        animating = false
        GalleryStats.clear()
    }

    private fun deleteAll(t: List<Int>) {
        if (t.isNotEmpty()) glDeleteTextures(t.size, t.toIntArray(), 0)
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val svc = AgentService.instance ?: return 0
        if (orphans.isNotEmpty()) { deleteAll(orphans); orphans.clear() }
        val p = s.params
        val slot = def.option(p, "collection")
        val count = Gallery.frameCount(def.option(p, "frames"))
        val interval = Gallery.clusterIntervalMs(def.option(p, "pace"), s.walls)
        GalleryStats.stepMs = interval
        val style = def.settings[def.index("frame")].options.indexOf(def.option(p, "frame"))
        val bright = Gallery.brightness(def.option(p, "brightness"))

        val rk = "${s.seed}|${s.t0Ms}|$slot|${s.wall}|${s.walls}"
        if (rk != runKey) {
            if (runKey.isNotEmpty()) io.github.bogdanr.polyorama.agent.AgentLog.add("gallery: restart, run $runKey -> $rk")
            stopped()
            runKey = rk
            feed = GalleryFeed(svc.immich, slot, s.seed, s.t0Ms, s.wall, s.walls)
            loader = PhotoLoader(svc.immich.client)
        }
        val sk = "$rk|$count|$interval"
        if (sk != schedKey) {
            schedKey = sk
            schedule = ChangeSchedule(s.seed, s.t0Ms, interval, IntArray(s.walls.coerceAtLeast(1)) { count })
            states = Array(count) { FrameState() }
        }
        val lk = "$count|${s.wall % 2}|$w|$h"
        if (lk != layoutKey) {
            layoutKey = lk
            frames = Gallery.frames(count, s.wall % 2 == 1, w, h)
            states.forEach { it.crop = null; it.prevCrop = null }
            // Any frame may get any photo: decode for the biggest one (a crop needs some slack).
            loader?.maxLongPx = (Gallery.largestPhotoPx(count, w, h) * 1.15f).roundToInt().coerceAtLeast(128)
        }
        val f = feed ?: return 0
        val ld = loader ?: return 0
        val sch = schedule ?: return 0
        ld.uploadOne()

        val dt = if (lastT.isNaN()) 0.0 else (tS - lastT).coerceIn(0.0, 1.0)
        lastT = tS
        val nowMs = s.t0Ms + (tS * 1000).toLong()
        val wall = s.wall.coerceIn(0, s.walls.coerceAtLeast(1) - 1)

        // Which photo every frame should show now, and the one the next change brings here.
        val changes = sch.changesBy(nowMs)
        val idx = LongArray(count) { sch.playIndex(wall, it, changes) }
        val next = sch.next(nowMs)?.takeIf { it.wall == wall }
        val nextIdx = next?.let { sch.playIndex(wall, it.frame, changes + 1) }
        f.need(if (nextIdx != null) idx + nextIdx else idx)
        val targets = idx.map { f.idAt(it) }
        val nextId = nextIdx?.let { f.idAt(it) }

        val want = ArrayList<String>(count * 2 + 1)
        targets.forEach { if (it != null) want += it }
        states.forEach { st -> st.shown?.let { want += it }; st.prev?.let { want += it } }
        nextId?.let { want += it }
        val dedup = want.distinct()
        if (dedup != wanted) { wanted = dedup; ld.want(dedup) }
        if (nextId != null && !ld.ready(nextId)) ld.urgent(nextId)

        var moving = false
        val untilNextS = next?.let { (it.atMs - nowMs) / 1000.0 }
        for (i in 0 until count) {
            val st = states[i]
            val tgt = targets[i]
            if (tgt != null && tgt != st.shown && ld.ready(tgt)) {
                if (st.shown == null) { st.prev = null; st.appear = 0.0 } else { st.prev = st.shown; st.prevCrop = st.crop }
                if (st.prev != null) GalleryStats.swaps++
                st.shown = tgt; st.crop = null; st.fadeT0 = tS
            }
            val mix = if (st.prev == null) 1.0 else smooth((tS - st.fadeT0) / Gallery.XFADE_S)
            if (st.prev != null && mix >= 1.0) { st.prev = null; st.prevCrop = null }
            val dimLead = next != null && next.frame == i && untilNextS != null && untilNextS < Gallery.DIM_LEAD_S
            val waiting = tgt != null && tgt != st.shown && st.shown != null
            val lightT = if (dimLead || waiting || (st.prev != null && mix < 0.55)) Gallery.DIM_LEVEL else 1.0
            st.light += (lightT - st.light) * min(1.0, dt / Gallery.LIGHT_TAU_S)
            if (st.shown != null) st.appear = min(1.0, st.appear + dt / Gallery.APPEAR_S)
            if (abs(lightT - st.light) > 0.004 || (st.shown != null && st.appear < 1.0) || st.prev != null ||
                (next?.frame == i && untilNextS != null && untilNextS < Gallery.DIM_LEAD_S + 0.6)) moving = true
        }
        animating = moving

        val anyShown = states.any { it.shown != null }
        GalleryStats.update(f, ld, states.count { it.shown != null }, count)
        if (!anyShown) {
            val msg = messageFor(f, svc) ?: return 0
            return drawMessage(msg, s, w, h, style, bright)
        }

        glEnable(GL_BLEND)
        glBindVertexArray(vao)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        var n = 0
        for (i in 0 until count) {
            val st = states[i]
            val shown = st.shown ?: continue
            val fr = frames.getOrNull(i) ?: continue
            val cur = ld.get(shown) ?: continue
            if (cur.tex == 0) continue
            val crop = st.crop ?: Salon.crop(cur.aspect, fr.photoAspect, cur.faces).also { st.crop = it }
            val prevP = st.prev?.let { ld.get(it) }?.takeIf { it.tex != 0 }
            val prevCrop = if (prevP != null) (st.prevCrop ?: Salon.crop(prevP.aspect, fr.photoAspect, prevP.faces).also { st.prevCrop = it }) else crop
            val mix = if (prevP == null) 1.0 else smooth((tS - st.fadeT0) / Gallery.XFADE_S)
            val light = st.light.coerceIn(Gallery.DIM_LEVEL, 1.0).toFloat()
            drawFrame(fr, w, h, style, light * bright, st.appear.toFloat(), mix.toFloat(), prevP?.tex ?: cur.tex, prevCrop, cur.tex, crop)
            n++
        }
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return n
    }

    // ---- Passes ---------------------------------------------------------------------------------

    private fun drawFrame(fr: Gallery.Frame, w: Int, h: Int, style: Int, light: Float, alpha: Float, mix: Float,
                          tex0: Int, crop0: Salon.Crop, tex1: Int, crop1: Salon.Crop) {
        val o = fr.outer
        glUseProgram(frameProg)
        glUniform2f(uf.getValue("u_res"), w.toFloat(), h.toFloat())
        glUniform4f(uf.getValue("u_quad"), o.x.toFloat(), o.y.toFloat(), o.w.toFloat(), o.h.toFloat())
        glUniform4f(uf.getValue("u_rect"), o.x.toFloat(), o.y.toFloat(), o.w.toFloat(), o.h.toFloat())
        glUniform2f(uf.getValue("u_inset"), fr.mould.toFloat(), fr.mat.toFloat())
        glUniform1i(uf.getValue("u_style"), style)
        glUniform1f(uf.getValue("u_light"), light)
        glUniform1f(uf.getValue("u_alpha"), alpha)
        glUniform1f(uf.getValue("u_mix"), mix)
        glUniform4f(uf.getValue("u_crop0"), crop0.u0, crop0.v0, crop0.u1, crop0.v1)
        glUniform4f(uf.getValue("u_crop1"), crop1.u0, crop1.v0, crop1.u1, crop1.v1)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, tex0)
        glUniform1i(uf.getValue("u_tex0"), 0)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, tex1)
        glUniform1i(uf.getValue("u_tex1"), 1)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glActiveTexture(GL_TEXTURE0)
    }

    // ---- Messages (plan v1 D10, v3 C4) ----------------------------------------------------------

    private fun messageFor(f: GalleryFeed, svc: AgentService): String? = when (f.status) {
        GalleryFeed.Status.LOADING, GalleryFeed.Status.READY -> null // frames fade in as photos arrive
        GalleryFeed.Status.NOT_CONFIGURED -> ctx.getString(R.string.gallery_msg_setup, svc.ipv4()?.let { "http://$it:8400/" } ?: "")
        GalleryFeed.Status.NO_COLLECTION -> ctx.getString(R.string.gallery_msg_no_collection, slotNumber(f.slot))
        GalleryFeed.Status.EMPTY -> ctx.getString(R.string.gallery_msg_empty, f.collectionName ?: f.slot)
        GalleryFeed.Status.OFFLINE -> ctx.getString(R.string.gallery_msg_offline)
    }

    /** One frame on the hero wall carries the message; the other walls stay dark. */
    private fun drawMessage(text: String, s: SceneView.Snap, w: Int, h: Int, style: Int, bright: Float): Int {
        if (s.wall != SkyLayout.heroWall(s.walls)) return 0
        val fr = Gallery.messageFrame(w, h)
        if (text != messageText || message == null) {
            message?.let { deleteAll(listOf(it.tex)) }
            message = messageTexture(text, fr.photoAspect)
            messageText = text
        }
        val m = message ?: return 0
        val full = Salon.Crop(0f, 0f, 1f, 1f)
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glBindVertexArray(vao)
        drawFrame(fr, w, h, style, bright, 1f, 1f, m.tex, full, m.tex, full)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return 1
    }

    private fun messageTexture(text: String, aspect: Float): Label {
        val bw = 960
        val bh = (bw / aspect).roundToInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(16, 15, 14))
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(226, 220, 208); textSize = 46f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        val lay = StaticLayout.Builder.obtain(text, 0, text.length, tp, bw - 140).setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(10f, 1f).build()
        c.translate(70f, (bh - lay.height) / 2f)
        lay.draw(c)
        return Label(upload(bmp), aspect)
    }

    private fun upload(bmp: Bitmap): Int {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        bmp.recycle()
        return id
    }

    private fun slotNumber(slot: String) = slot.removePrefix("c").toIntOrNull() ?: 0

    private fun smooth(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }

    private companion object {
        // A quad over u_quad (x, y, w, h in px, y up).
        const val VS_RECT = """#version 300 es
uniform vec2 u_res;
uniform vec4 u_quad;
out vec2 v_uv;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_uv = q;
    vec2 px = u_quad.xy + q * u_quad.zw;
    gl_Position = vec4(px / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        // Moulding (by style), mat with a white bevel and the photo (old -> new by u_mix).
        const val FS_FRAME = """#version 300 es
precision highp float;
uniform vec4 u_rect;
uniform vec2 u_inset;
uniform int u_style;
uniform float u_light;
uniform float u_alpha;
uniform float u_mix;
uniform vec4 u_crop0;
uniform vec4 u_crop1;
uniform sampler2D u_tex0;
uniform sampler2D u_tex1;
in vec2 v_uv;
out vec4 o;

vec3 moulding(float along, float e, float t, float side) {
    vec3 base;
    float spec = 0.0;
    if (u_style == 1) { // oak: grain running along the moulding
        float g = sin(e * 1.4 + sin(along * 0.021) * 2.2 + sin(along * 0.0061 + e * 0.3) * 3.0);
        float fine = 0.5 + 0.5 * sin(e * 6.3 + along * 0.05);
        base = mix(vec3(0.33, 0.21, 0.11), vec3(0.56, 0.39, 0.22), 0.5 + 0.5 * g) * (0.9 + 0.1 * fine);
        spec = 0.05;
    } else if (u_style == 2) { // white, modern
        base = vec3(0.86, 0.85, 0.83);
        spec = 0.04;
    } else if (u_style == 3) { // gold, classic: a bead row in the middle of the profile
        base = vec3(0.78, 0.60, 0.27);
        float bead = smoothstep(0.30, 0.38, t) * (1.0 - smoothstep(0.58, 0.66, t));
        base *= 1.0 - 0.25 * bead * (0.5 + 0.5 * cos(along * 0.55));
        spec = 0.30;
    } else { // gallery black
        base = vec3(0.065, 0.062, 0.06);
        spec = 0.16;
    }
    // A rounded profile lit from above: brightest across the crown, dark at the sight edge.
    float crown = sin(t * 3.14159);
    float lip = smoothstep(0.82, 1.0, t);
    vec3 c = base * side * (0.55 + 0.45 * crown) * (1.0 - 0.4 * lip);
    c += vec3(1.0, 0.92, 0.8) * spec * pow(crown, 10.0) * side;
    return c;
}

void main() {
    vec2 p = gl_FragCoord.xy - u_rect.xy;
    vec2 sz = u_rect.zw;
    vec3 c;
    float dl = p.x, db = p.y, dr = sz.x - p.x, dt = sz.y - p.y;
    float e = min(min(dl, db), min(dr, dt));
    float m = u_inset.x;
    float mat = u_inset.y;
    float lit = 0.92 + 0.08 * (p.y / sz.y);
    if (e < m) {
        float along = (e == dt || e == db) ? p.x : p.y;
        float side = e == dt ? 1.12 : e == db ? 0.58 : e == dl ? 0.92 : 0.76;
        c = moulding(along, e, e / m, side);
    } else if (e < m + mat) {
        vec3 mc = u_style == 1 ? vec3(0.90, 0.87, 0.80) : u_style == 3 ? vec3(0.89, 0.85, 0.75) : vec3(0.93, 0.92, 0.89);
        float em = e - m;
        float shadow = 1.0 - 0.38 * exp(-em / 3.0);
        float bevel = (m + mat - e) < 2.2 ? 1.07 : 1.0;
        c = mc * shadow * bevel * lit * 0.9;
    } else {
        vec2 inner = sz - 2.0 * vec2(m + mat);
        vec2 uv = (p - vec2(m + mat)) / inner;
        vec2 t0 = vec2(mix(u_crop0.x, u_crop0.z, uv.x), mix(u_crop0.y, u_crop0.w, 1.0 - uv.y));
        vec2 t1 = vec2(mix(u_crop1.x, u_crop1.z, uv.x), mix(u_crop1.y, u_crop1.w, 1.0 - uv.y));
        vec3 a = texture(u_tex0, t0).rgb;
        vec3 b = texture(u_tex1, t1).rgb;
        c = mix(a, b, u_mix) * (0.9 + 0.1 * uv.y);
        c *= 1.0 - 0.28 * exp(-(e - m - mat) / 2.0);
    }
    c *= u_light;
    o = vec4(c * u_alpha, u_alpha);
}"""
    }
}

/** What `GET /api/scene` reports about the gallery on this unit (GL thread writes). */
object GalleryStats {
    @Volatile var status = ""
    @Volatile var slot = ""
    @Volatile var photos = 0
    @Volatile var shown = 0
    @Volatile var frames = 0
    @Volatile var loaded = 0
    @Volatile var textureMb = 0L
    @Volatile var error: String? = null
    /** Photos replaced on this wall since the scene started (the pace a viewer sees). */
    @Volatile var swaps = 0
    @Volatile var stepMs = 0L

    fun update(f: GalleryFeed, l: PhotoLoader, shown: Int, frames: Int) {
        status = f.status.name.lowercase(); slot = f.slot; photos = f.photos
        this.shown = shown; this.frames = frames
        loaded = l.loadedCount; textureMb = l.usedBytes / 1_048_576
        error = f.lastError ?: l.lastError
    }

    fun clear() { status = ""; slot = ""; photos = 0; shown = 0; frames = 0; loaded = 0; textureMb = 0; error = null; swaps = 0; stepMs = 0 }

    fun json(): List<Pair<String, Any?>> = listOf(
        "status" to status, "collection" to slot, "photos" to photos, "frames" to frames, "shown" to shown,
        "loaded" to loaded, "texture_mb" to textureMb, "error" to error, "swaps" to swaps, "cluster_step_ms" to stepMs,
    )
}
