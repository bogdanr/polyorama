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
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.photos.GalleryFeed
import io.github.bogdanr.polyorama.agent.photos.PhotoLoader
import io.github.bogdanr.polyorama.core.gallery.ArtItem
import io.github.bogdanr.polyorama.core.gallery.ArtLook
import io.github.bogdanr.polyorama.core.photos.ChangeSchedule
import io.github.bogdanr.polyorama.core.photos.Gallery
import io.github.bogdanr.polyorama.core.photos.Hang
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import io.github.bogdanr.polyorama.core.photos.Salon
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The gallery showing an art collection (art gallery plan): museum hang, one work per column
 * ([Gallery.artFrame]), each in the collection's frame and passepartout, never cropped, with its
 * label beside it (or under it when the column is narrow).
 *
 * The label is plain white text straight on the wall (the projected black): artist, title in an
 * italic serif and year, then a few lines of description, dimmer. It is as small as
 * stays readable from the room, so the work comes first. Each label is drawn once into a texture.
 *
 * The look and the texts come from [io.github.bogdanr.polyorama.agent.gallery.ArtStore.shown]
 * every frame, so an edit in the web UI shows on the walls while it is made; the works played
 * (and their order) stay those of the run's pack until it is saved.
 *
 * Changes come from the same shared [ChangeSchedule] as photos (one work at a time in the room).
 * A work fades out completely, then the next one fades in: frames differ in size, so they can't
 * cross over in place. Images come from the offline cache ([io.github.bogdanr.polyorama.agent.gallery.ArtCache]).
 */
class ArtDraw(private val ctx: Context, private val host: GalleryDraw) {
    private val def = Scenes.GALLERY
    private var labelProg = 0
    private val ul = HashMap<String, Int>()

    private var runKey = ""
    private var feed: GalleryFeed? = null
    private var loader: PhotoLoader? = null
    private var schedKey = ""
    private var schedule: ChangeSchedule? = null
    private var states: Array<Slot> = emptyArray()
    private var wanted: List<String> = emptyList()
    private val labels = HashMap<String, Label>()
    private val orphans = ArrayList<Int>()
    private var lastT = Double.NaN
    private var runStartMs = 0L
    private var widthCm = 0
    private var widthAtMs = 0L
    private var bottomCm = 0
    /** This picture's height on the wall: measured (room), else the room's `picture_h_cm`. */
    private var pictureHcm = 150.0
    @Volatile private var animating = false

    private class Slot {
        var shown: String? = null
        var prev: String? = null
        var fadeT0 = -1e9
    }

    /** A label texture: [w] x [h] px, drawn 1:1 (no scaling, crisp text). */
    private class Label(val tex: Int, val w: Int, val h: Int, val key: String)

    val wantFps: Int get() = if (animating) 15 else 4

    fun created() {
        loader?.release(glAlive = false)
        labels.clear(); orphans.clear(); wanted = emptyList()
        states.forEach { it.shown = null; it.prev = null }
        labelProg = Gl.program(GalleryDraw.VS_RECT, FS_LABEL)
        for (n in listOf("u_res", "u_quad", "u_tex", "u_alpha")) ul[n] = glGetUniformLocation(labelProg, n)
    }

    fun stopped() {
        if (runKey.isEmpty() && feed == null) return
        val alive = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        feed?.close(); feed = null
        loader?.let { l -> orphans += l.release(alive).toList(); l.close() }
        loader = null
        orphans += labels.values.map { it.tex }
        labels.clear()
        intro?.let { orphans += it.tex }
        intro = null
        if (alive) { deleteAll(orphans); orphans.clear() }
        runKey = ""; schedKey = ""; states = emptyArray(); wanted = emptyList()
        animating = false
        GalleryStats.clear()
    }

    private fun deleteAll(t: List<Int>) { if (t.isNotEmpty()) glDeleteTextures(t.size, t.toIntArray(), 0) }

    fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int, vao: Int): Int {
        val svc = AgentService.instance ?: return 0
        if (orphans.isNotEmpty()) { deleteAll(orphans); orphans.clear() }
        val p = s.params
        val slot = def.option(p, "collection")
        val rk = "${s.seed}|${s.t0Ms}|$slot|${s.wall}|${s.walls}"
        if (rk != runKey) {
            if (runKey.isNotEmpty()) AgentLog.add("gallery: art restart, run $runKey -> $rk")
            stopped()
            runKey = rk
            runStartMs = SystemClock.elapsedRealtime()
            val f = GalleryFeed(svc.immich, svc.art, slot, s.seed, s.t0Ms, s.wall, s.walls).also { it.lang = SceneText.lang(ctx) }
            feed = f
            loader = PhotoLoader(svc.immich.client, fetch = { key ->
                val item = f.pack?.item(key) ?: throw java.io.IOException("not in the collection")
                svc.art.cache.get(item)
            })
        }
        val f = feed ?: return 0
        val ld = loader ?: return 0
        // The texts' language can change while the collection runs: the labels follow (their key holds it).
        f.lang = def.option(p, "lang").takeIf { it == "en" || it == "ro" } ?: SceneText.lang(ctx)
        val pack = f.pack
        if (pack == null) {
            GalleryStats.update(f, ld, 0, 0)
            val msg = host.messageFor(f, svc) ?: return 0
            return host.drawMessage(msg, s, w, h, 0, Gallery.brightness(def.option(p, "brightness")))
        }
        // Look and texts as edited right now (live preview, or a save the feed hasn't dealt yet).
        val shown = svc.art.shown(pack.id) ?: pack
        val look = shown.look
        val count = look.perWall.coerceIn(1, ArtLook.MAX_PER_WALL)
        val interval = Gallery.clusterStepMs(Gallery.artIntervalMs(def.option(p, "pace"), look.paceS), s.walls)
        GalleryStats.stepMs = interval
        val sk = "$rk|$count|$interval|${pack.sha}"
        if (sk != schedKey) {
            schedKey = sk
            schedule = ChangeSchedule(s.seed, s.t0Ms, interval, IntArray(s.walls.coerceAtLeast(1)) { count })
            states = Array(count) { Slot() }
        }
        val sch = schedule ?: return 0
        ld.maxLongPx = (Gallery.largestArtPx(count, w, h, (look.height ?: shown.autoHeight(pictureHcm)).toFloat()) * 1.1f).roundToInt().coerceAtLeast(256)
        ld.uploadOne()

        val dt = if (lastT.isNaN()) 0.0 else (tS - lastT).coerceIn(0.0, 1.0)
        lastT = tS
        val nowMs = s.t0Ms + (tS * 1000).toLong()
        val wall = s.wall.coerceIn(0, s.walls.coerceAtLeast(1) - 1)
        val changes = sch.changesBy(nowMs)
        val idx = LongArray(count) { sch.playIndex(wall, it, changes) }
        val next = sch.next(nowMs)?.takeIf { it.wall == wall }
        val targets = idx.map { f.idAt(it) }
        val nextId = next?.let { f.idAt(sch.playIndex(wall, it.frame, changes + 1)) }

        val want = ArrayList<String>(count * 2 + 1)
        targets.forEach { if (it != null) want += it }
        states.forEach { st -> st.shown?.let { want += it }; st.prev?.let { want += it } }
        nextId?.let { want += it }
        val dedup = want.distinct()
        if (dedup != wanted) { wanted = dedup; ld.want(dedup); dropLabels(dedup.toSet()) }
        if (nextId != null && !ld.ready(nextId)) ld.urgent(nextId)

        // The room text: the collection's title and introduction on the hero wall when it starts,
        // before its first works come (museum v2). Works keep loading meanwhile.
        val introLeftMs = INTRO_MS - (nowMs - s.t0Ms)
        if (look.intro && introLeftMs > 0 && s.wall == SkyLayout.heroWall(s.walls) && states.none { it.shown != null }) {
            animating = true
            return drawIntro(shown, f.lang, w, h, vao, ((nowMs - s.t0Ms) / 1000.0), introLeftMs / 1000.0,
                Gallery.brightness(def.option(p, "brightness")))
        }

        var moving = false
        for (i in 0 until count) {
            val st = states[i]
            val tgt = targets[i]
            if (tgt != null && tgt != st.shown && ld.ready(tgt)) {
                st.prev = st.shown
                st.shown = tgt
                // A first work fades straight in (its fade-out half has nothing to fade).
                st.fadeT0 = if (st.prev == null) tS - Gallery.ART_FADE_S / 2 else tS
                if (st.prev != null) GalleryStats.swaps++
            }
            val u = (tS - st.fadeT0) / Gallery.ART_FADE_S
            if (st.prev != null && u >= 0.5) st.prev = null
            if (u < 1.0) moving = true
        }
        animating = moving
        GalleryStats.update(f, ld, states.count { it.shown != null }, count)

        if (states.none { it.shown != null }) {
            // Nothing could be shown yet: say why once it is clear it isn't just loading.
            val waited = SystemClock.elapsedRealtime() - runStartMs > 12_000
            if (!waited || ld.lastError == null) return 0
            val msg = ctx.getString(R.string.gallery_msg_art_offline, pack.title(f.lang))
            return host.drawMessage(msg, s, w, h, 0, Gallery.brightness(def.option(p, "brightness")))
        }

        val real = def.option(p, "size") == "real"
        if (SystemClock.elapsedRealtime() - widthAtMs > 10_000) {
            widthAtMs = SystemClock.elapsedRealtime()
            val spot = try { svc.roomOrNull?.mySpot() } catch (e: Exception) { null }
            widthCm = spot?.widthCm ?: 0
            bottomCm = spot?.bottomCm ?: 0
            pictureHcm = if (widthCm > 0) widthCm.toDouble() * h / w
                else svc.settings.effective("picture_h_cm")?.toDoubleOrNull() ?: 150.0
        }
        // The museum's centre line (145 cm), when the room knows where this picture sits.
        val eyeLine = if (widthCm > 0 && bottomCm > 0) {
            ((Hang.MUSEUM_CENTRE_CM - bottomCm) / (widthCm.toFloat() * h / w)).takeIf { it in 0.1f..0.9f }
        } else null
        val (toe, sat) = TONE[look.tone] ?: TONE.getValue("museum")
        val bright = (Gallery.brightness(def.option(p, "brightness")) * look.brightness).toFloat().coerceIn(0.2f, 1.25f)

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        glBindVertexArray(vao)
        var n = 0
        var newLabel = false
        for (i in 0 until count) {
            val st = states[i]
            val u = (tS - st.fadeT0) / Gallery.ART_FADE_S
            val (id, alpha) = when {
                st.prev != null -> st.prev!! to (1.0 - smooth(u * 2))
                st.shown != null -> st.shown!! to smooth((u - 0.5) * 2)
                else -> continue
            }
            if (alpha <= 0.002) continue
            val photo = ld.get(id)?.takeIf { it.tex != 0 } ?: continue
            val item = shown.item(id) ?: pack.item(id) ?: continue
            val il = item.frame // a `period` frame resolved for this work
            val af = Gallery.artFrame(count, i, photo.aspect, il.mouldShown.toFloat(), il.matShown.toFloat(), il.label, il.labelSize.toFloat(), w, h,
                if (real) item.sizeCm?.first ?: 0.0 else 0.0, if (real) pictureHcm * w / h else 0.0,
                (il.height ?: shown.autoHeight(pictureHcm)).toFloat(),
                il.slipShown.toFloat(), eyeLine)
            val full = Salon.Crop(0f, 0f, 1f, 1f)
            val gain = gain(look.tone, photo.lumaMean, photo.lumaP95)
            host.drawFrame(af.frame, w, h, il.styleIndex, bright, alpha.toFloat(), 1f, photo.tex, full, photo.tex, full,
                frameColor = il.frameColor, matColor = il.matColor, slipStyle = il.slipIndex, gain0 = gain, gain1 = gain, toe = toe, sat = sat,
                fade = (il.fadeShown * minOf(af.frame.photo.w, af.frame.photo.h)).toFloat())
            n++
            val box = af.label ?: continue
            var lab = labels[id]
            val lk = "${box.w}|${af.labelBelow}|${af.scale}|${il.labelSize}|${f.lang}|${shown.sha}"
            if (lab == null || lab.key != lk) {
                if (newLabel) continue // one label texture per frame, like photo uploads
                lab?.let { orphans += it.tex }
                lab = labelTexture(item, f.lang, box.w, if (af.labelBelow) box.h else af.frame.outer.h, af.scale * il.labelSize.toFloat(), lk)
                labels[id] = lab
                newLabel = true
            }
            val y = if (af.labelBelow) box.top - lab.h else box.y
            drawLabel(lab, box.x, y, w, h, (alpha * bright.coerceAtMost(1f)).toFloat())
        }
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        if (newLabel) animating = true
        return n
    }

    /**
     * Exposure for a work with luma [mean] and 95th percentile [p95]: toward a common level, at
     * most ±0.5 EV (a night scene stays a night scene; `vivid` ±0.7), never pushing highlights out.
     */
    private fun gain(tone: String, mean: Float, p95: Float): Float {
        if (tone == "natural") return 1f
        val (target, range) = if (tone == "vivid") 0.4f to 1.62f else 0.36f to 1.41f
        var g = (target / mean.coerceAtLeast(0.02f)).coerceIn(1f / range, range)
        if (g > 1f) g = g.coerceAtMost(maxOf(1f, 0.97f / p95.coerceAtLeast(0.05f)))
        return g
    }

    // ---- The room text ----------------------------------------------------------------------------

    private var intro: Label? = null

    /** Title and introduction centred on the wall, fading in and out; the works follow. */
    private fun drawIntro(pack: io.github.bogdanr.polyorama.core.gallery.ArtPack, lang: String, w: Int, h: Int, vao: Int,
                          sinceS: Double, leftS: Double, bright: Float): Int {
        val k = minOf(w / Salon.WALL_W, h / Salon.WALL_H)
        val key = "intro|${pack.sha}|$lang|$w|$h"
        if (intro?.key != key) {
            intro?.let { orphans += it.tex }
            intro = introTexture(pack, lang, (Salon.WALL_W * 0.5f * k).roundToInt(), k, key)
        }
        val t = intro ?: return 0
        val a = (smooth(sinceS / 1.5) * smooth(leftS / 2.0)).toFloat()
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        glBindVertexArray(vao)
        drawLabel(t, (w - t.w) / 2, ((h - t.h) * 0.55f).roundToInt(), w, h, a * bright.coerceAtMost(1f))
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return 1
    }

    private fun introTexture(pack: io.github.bogdanr.polyorama.core.gallery.ArtPack, lang: String, width: Int, k: Float, key: String): Label {
        val pTitle = paint(Fonts.serifItalic(ctx), 46f * k, 1f)
        val pBody = paint(if (16f * k >= 19f) Fonts.light(ctx) else Fonts.regular(ctx), 17f * k, 1f)
        val pCur = paint(Fonts.regular(ctx), 12.5f * k, 1f).apply { letterSpacing = 0.12f }
        fun lay(text: String, p: TextPaint, lines: Int) = StaticLayout.Builder.obtain(text, 0, text.length, p, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(p.textSize * 0.3f, 1f).setMaxLines(lines)
            .setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build()
        val parts = listOfNotNull(
            lay(pack.title(lang), pTitle, 2),
            pack.curator.takeIf { it.isNotBlank() }?.let { lay(it.uppercase(), pCur, 1) },
            pack.descriptionText(lang).takeIf { it.isNotBlank() }?.let { lay(it, pBody, 6) },
        )
        val gap = 22f * k
        val hpx = (parts.sumOf { it.height } + gap * (parts.size - 1)).roundToInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(width, hpx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        var y = 0f
        for ((i, l) in parts.withIndex()) {
            if (i > 0) y += gap
            c.save(); c.translate(0f, y); l.draw(c); c.restore()
            y += l.height
        }
        return Label(upload(bmp), width, hpx, key)
    }

    private fun dropLabels(keep: Set<String>) {
        val it = labels.entries.iterator()
        while (it.hasNext()) { val e = it.next(); if (e.key !in keep) { orphans += e.value.tex; it.remove() } }
    }

    private fun drawLabel(l: Label, x: Int, y: Int, w: Int, h: Int, alpha: Float) {
        glUseProgram(labelProg)
        glUniform2f(ul.getValue("u_res"), w.toFloat(), h.toFloat())
        glUniform4f(ul.getValue("u_quad"), x.toFloat(), y.toFloat(), l.w.toFloat(), l.h.toFloat())
        glUniform1f(ul.getValue("u_alpha"), alpha)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, l.tex)
        glUniform1i(ul.getValue("u_tex"), 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }

    // ---- The label ------------------------------------------------------------------------------

    /**
     * The label of [item], [width] px wide and at most [maxH] px high, text sizes for [scale] px
     * per wall unit (a 720-unit-high wall). White on transparent: the wall is the background.
     */
    private fun labelTexture(item: ArtItem, lang: String, width: Int, maxH: Int, scale: Float, key: String): Label {
        val wpx = width.coerceAtLeast(40)
        val body = BODY * scale
        val title = TITLE * scale
        // Thin strokes break up on a dim, low-resolution picture: light weight only when large.
        val sans = if (body >= 19f) Fonts.light(ctx) else Fonts.regular(ctx)
        val pTitle = paint(Fonts.serifItalic(ctx), title, 1f)
        val pMeta = paint(Fonts.regular(ctx), body * 0.86f, 1f).apply { letterSpacing = 0.1f }
        // The description a step back from artist and title (owner, 2026-10-29): dimmer, not
        // smaller (smaller has too few pixels at 720p).
        val pBody = paint(sans, body, DESC_WHITE)

        // Museum order (owner, 2026-10-27): ARTIST, *Title*, date, then the text. No credit or size.
        val dated = listOf(item.titleText(lang), item.year).filter { it.isNotBlank() }.joinToString(", ")
        val parts = ArrayList<Pair<StaticLayout, Float>>()
        fun add(text: String, p: TextPaint, maxLines: Int, gapBefore: Float) {
            if (text.isBlank()) return
            val lay = StaticLayout.Builder.obtain(text, 0, text.length, p, wpx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(p.textSize * 0.22f, 1f)
                .setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build()
            parts += lay to if (parts.isEmpty()) 0f else gapBefore
        }
        add(item.artist.uppercase(), pMeta, 2, 0f)
        add(dated, pTitle, 3, body * 0.3f)
        add(item.descriptionText(lang), pBody, 7, body * 0.9f)
        // Too tall for the space: drop from the end (the description first) until it fits.
        while (parts.size > 1 && parts.sumOf { (it.first.height + it.second).toDouble() } > maxH) parts.removeAt(parts.size - 1)
        val hpx = parts.sumOf { (it.first.height + it.second).toDouble() }.roundToInt().coerceIn(1, max(1, maxH))
        val bmp = Bitmap.createBitmap(wpx, hpx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        var y = 0f
        for ((lay, gap) in parts) {
            y += gap
            c.save(); c.translate(0f, y); lay.draw(c); c.restore()
            y += lay.height
        }
        return Label(upload(bmp), wpx, hpx, key)
    }

    private fun paint(tf: Typeface, size: Float, white: Float) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = tf; textSize = size
        val v = (255 * white).roundToInt().coerceIn(0, 255)
        color = Color.rgb(v, v, v)
    }

    private fun upload(bmp: Bitmap): Int {
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        bmp.recycle()
        return id
    }

    private fun smooth(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }

    /** The label fonts, bundled (OFL, `assets/web/fonts/`; the web UI's preview uses the same files). */
    object Fonts {
        @Volatile private var cache: Map<String, Typeface> = emptyMap()
        private fun get(ctx: Context, file: String, fallback: Typeface): Typeface = cache[file] ?: synchronized(this) {
            cache[file] ?: (try { Typeface.createFromAsset(ctx.assets, "web/fonts/$file") } catch (e: Exception) { fallback })
                .also { cache = cache + (file to it) }
        }
        fun serifItalic(ctx: Context) = get(ctx, "CormorantGaramond-MediumItalic.ttf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
        fun regular(ctx: Context) = get(ctx, "Jost-Regular.ttf", Typeface.create("sans-serif", Typeface.NORMAL))
        fun light(ctx: Context) = get(ctx, "Jost-Light.ttf", Typeface.create("sans-serif-light", Typeface.NORMAL))
    }

    private companion object {
        /** The room text stays this long on the hero wall when a collection starts. */
        const val INTRO_MS = 20_000L
        /** Shadow lift and saturation per tone (core ArtLook.TONES). */
        val TONE = mapOf("museum" to (0.85f to 1f), "natural" to (1f to 1f), "vivid" to (0.8f to 1.12f))
        /** Text sizes in wall units (the wall is 720 high): ~2% of the wall for the body. */
        const val BODY = 14.5f
        const val TITLE = 21f
        /** The description's brightness (the web preview uses the same). */
        const val DESC_WHITE = 0.7f

        // A label quad, premultiplied white text (the bitmap's alpha carries the glyphs).
        const val FS_LABEL = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform float u_alpha;
in vec2 v_uv;
out vec4 o;
void main() {
    o = texture(u_tex, vec2(v_uv.x, 1.0 - v_uv.y)) * u_alpha;
}"""
    }
}
