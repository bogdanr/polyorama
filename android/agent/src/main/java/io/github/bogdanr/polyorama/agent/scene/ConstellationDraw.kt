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
import io.github.bogdanr.polyorama.agent.journey.JourneyFeed
import io.github.bogdanr.polyorama.agent.photos.PhotoLoader
import io.github.bogdanr.polyorama.agent.scene.gfx.Gfx
import io.github.bogdanr.polyorama.agent.scene.gfx.Glsl
import io.github.bogdanr.polyorama.core.journey.FlightPath
import io.github.bogdanr.polyorama.core.journey.Journey
import io.github.bogdanr.polyorama.core.journey.JourneySync
import io.github.bogdanr.polyorama.core.journey.Kind
import io.github.bogdanr.polyorama.core.journey.Slot
import io.github.bogdanr.polyorama.core.photos.Salon
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * "Constelatia" (life journey plan v4, 2.2): a life in photos, flown through the stars to one song.
 *
 * Everything is a pure function of the song position (from the hero's [JourneySync]; the show
 * clock is shared, so every wall computes the same moment) and of the timeline ([Slot]s: the
 * hero's live ones, else this wall's own copy of the base plan, which is the same on every wall).
 *
 *  - The middle wall: the flight ([FlightPath], one star field centred on it across all walls),
 *    each photo approaching as a star, opening, a slow push-in on the faces, closing back into a
 *    star (S3, S7). The name of someone new under their first photo.
 *  - The side walls (S5): the year's galaxy (star density by how full the year was, tiny photo
 *    stars of the photos left out drifting back), the years passing as huge faint numerals, the
 *    opened photos going back into the sky as warm stars, a star with a face for each person, and
 *    at the big moment the other photos of that day blooming around the middle.
 *  - The ending (S6): the camera keeps pulling back, every star of the journey on every wall, the
 *    people's stars gather on the middle wall into a small constellation, then their names.
 *  - One wall only: the side layer is drawn faint behind the photo.
 */
class ConstellationDraw(private val ctx: Context) : SceneDraw {
    private val def = Scenes.CONSTELLATION

    private var vao = 0
    private var flyProg = 0
    private var quadProg = 0
    private val uf = HashMap<String, Int>()
    private val uq = HashMap<String, Int>()

    private var runKey = ""
    private var feed: JourneyFeed? = null
    /** Photos for the middle wall (and the bloom on the sides). */
    private var photos: PhotoLoader? = null
    /** Tiny thumbnails for the year's galaxy. */
    private var thumbs: PhotoLoader? = null
    /** People's faces for their stars. */
    private var faces: PhotoLoader? = null
    private var wantedP: List<String> = emptyList()
    private var wantedT: List<String> = emptyList()
    private var wantedF: List<String> = emptyList()

    /** The timeline this wall draws and what is derived from it (rebuilt when it changes). */
    private var slots: List<Slot> = emptyList()
    private var journey: Journey? = null
    private var years: List<Pair<Int, Long>> = emptyList()
    private var firsts: List<Pair<String, Long>> = emptyList()

    private class Label(val tex: Int, val w: Int, val h: Int)
    private val labels = LinkedHashMap<String, Label>(16, 0.75f, true)
    /** Texture names freed while no context was current: deleted on the next frame. */
    private val orphans = ArrayList<Int>()

    override fun created() {
        // A new context: every old texture name went with the old one.
        photos?.release(glAlive = false); thumbs?.release(glAlive = false); faces?.release(glAlive = false)
        labels.clear(); orphans.clear()
        wantedP = emptyList(); wantedT = emptyList(); wantedF = emptyList()
        vao = Gfx.vao()
        flyProg = Gl.program(Glsl.VS_FULL, FS_FLY)
        for (n in listOf("u_res", "u_strip", "u_z", "u_density", "u_gain", "u_pull")) uf[n] = glGetUniformLocation(flyProg, n)
        quadProg = Gl.program(VS_QUAD, FS_QUAD)
        for (n in listOf("u_res", "u_quad", "u_mode", "u_alpha", "u_tint", "u_uv", "u_tex")) uq[n] = glGetUniformLocation(quadProg, n)
    }

    override fun stopped() {
        val alive = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        val t0 = runKey.substringBefore('|').toLongOrNull()
        for (l in listOfNotNull(photos, thumbs, faces)) { orphans += l.release(alive).toList(); l.close() }
        photos = null; thumbs = null; faces = null
        orphans += labels.values.map { it.tex }
        labels.clear()
        if (alive && orphans.isNotEmpty()) { glDeleteTextures(orphans.size, orphans.toIntArray(), 0); orphans.clear() }
        feed = null; runKey = ""; slots = emptyList(); journey = null; years = emptyList(); firsts = emptyList()
        wantedP = emptyList(); wantedT = emptyList(); wantedF = emptyList()
        if (t0 != null) AgentService.instance?.journey?.ended(t0)
        ConstellationStats.clear()
    }

    // ---- Text -------------------------------------------------------------------------------------

    /** A white text texture (alpha in the texture), cached by [key]; at most [LABELS] kept. */
    private fun label(text: String, sizePx: Float, light: Boolean = true, maxW: Int = 1600): Label {
        val key = "$sizePx|$light|$text"
        labels[key]?.let { return it }
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = sizePx
            typeface = Typeface.create(if (light) "sans-serif-light" else "sans-serif", Typeface.NORMAL)
        }
        val lay = StaticLayout.Builder.obtain(text, 0, text.length, tp, maxW).setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(sizePx * 0.2f, 1f).build()
        var wMax = 1f
        for (i in 0 until lay.lineCount) wMax = maxOf(wMax, lay.getLineWidth(i))
        val bw = (wMax + sizePx).roundToInt().coerceIn(2, 2048)
        val bh = (lay.height + sizePx * 0.5f).roundToInt().coerceIn(2, 2048)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate((bw - maxW) / 2f, sizePx * 0.25f)
        lay.draw(c)
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindTexture(GL_TEXTURE_2D, 0)
        bmp.recycle()
        val l = Label(id, bw, bh)
        labels[key] = l
        while (labels.size > LABELS) {
            val e = labels.entries.iterator().next()
            glDeleteTextures(1, intArrayOf(e.value.tex), 0)
            labels.remove(e.key)
        }
        return l
    }

    // ---- Timeline-derived facts ---------------------------------------------------------------------

    /** Rebuilds what the walls derive from the timeline: when each year starts, who appears when. */
    private fun rebuild(j: Journey?, sl: List<Slot>) {
        journey = j; slots = sl
        if (j == null) { years = emptyList(); firsts = emptyList(); return }
        val ys = ArrayList<Pair<Int, Long>>()
        val fs = ArrayList<Pair<String, Long>>()
        val seen = HashSet<String>()
        for (s in sl) {
            val m = j.moments.getOrNull(s.moment) ?: continue
            val y = yearOf(m.photo.timeMs)
            if (ys.isEmpty() || ys.last().first != y) ys += y to s.openMs
            for (p in m.newPeople) if (seen.add(p)) fs += p to s.openMs
        }
        // People of the story never shown as "new" (the song was too short) still get their star.
        val last = sl.lastOrNull()?.endMs ?: 0L
        for (p in feed?.story?.people.orEmpty()) if (seen.add(p)) fs += p to last
        years = ys; firsts = fs
    }

    private fun yearOf(ms: Long): Int =
        java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }.get(java.util.Calendar.YEAR)

    /** A stable 0..1 number for ([a], [k]): the same on every wall. */
    private fun rnd(a: Long, k: Int): Float {
        var z = a * -0x61c8864680b583ebL + k * 0x5851f42d4c957f2dL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        return ((z ushr 40) and 0xFFFFFF).toFloat() / 16777216f
    }

    private fun smooth(x: Double): Float { val t = x.coerceIn(0.0, 1.0); return (t * t * (3 - 2 * t)).toFloat() }

    // ---- Frame ------------------------------------------------------------------------------------

    @Volatile private var moving = false
    /** The scene's own rate while the camera flies, a calm 15 fps while waiting or paused. */
    override val wantFps: Int get() = if (moving) 0 else 15

    private var count = 0
    private var resW = 0f
    private var resH = 0f

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val svc = AgentService.instance ?: return 0
        val js = svc.journey
        if (orphans.isNotEmpty()) { glDeleteTextures(orphans.size, orphans.toIntArray(), 0); orphans.clear() }
        val prm = s.params
        val slotName = def.option(prm, "story")
        val sideMode = def.option(prm, "sides")
        val gain = when (def.option(prm, "brightness")) { "low" -> 0.6f; "high" -> 1.3f; else -> 1f }
        val rk = "${s.t0Ms}|${s.seed}|$slotName"
        if (rk != runKey) {
            if (runKey.isNotEmpty()) stopped()
            runKey = rk
            val c = svc.immich.client
            photos = PhotoLoader(c, 40L shl 20)
            thumbs = PhotoLoader(c, 6L shl 20, spare = 0, source = PhotoLoader.Source.THUMBNAIL).apply { maxLongPx = 192 }
            faces = PhotoLoader(c, 3L shl 20, spare = 0, source = PhotoLoader.Source.PERSON).apply { maxLongPx = 192 }
        }
        val f = feed ?: js.feed(s.t0Ms, s.seed, slotName)?.also { feed = it }
        val showMs = s.t0Ms + (tS * 1000).toLong()
        val sync = js.syncFor(s.t0Ms)
        val songMs = sync?.songMs?.takeIf { it > 0 } ?: f?.story?.songMs ?: 0L
        if (songMs > 0) f?.song(songMs)
        val built = f?.built
        val j = built?.journey
        val sl = sync?.slots ?: built?.plan?.slots ?: emptyList()
        if (j !== journey || (sl !== slots && sl != slots)) rebuild(j, sl)
        val pos = if (j == null) null else sync?.songPos(showMs)

        val heroWall = if (s.walls <= 1) 0 else SkyLayout.heroWall(s.walls)
        val single = s.walls <= 1
        val isHero = s.wall == heroWall
        val sideWalls = if (single) listOf(0) else (0 until s.walls).filter { it != heroWall }
        val sideA = when (sideMode) { "off" -> 0f; "full" -> 1f; else -> 0.65f } * (if (single) 0.3f else 1f)
        val ending = sl.lastOrNull()?.endMs ?: Long.MAX_VALUE

        // The camera: a slow drift while waiting for the song, the flight, then the pull back (S6).
        val waitS = ((sync?.songT0 ?: showMs) - s.t0Ms).coerceAtLeast(0L) / 1000.0
        var z = FlightPath.DRIFT * minOf(waitS, tS.coerceAtLeast(0.0))
        var pull = 0.0
        if (pos != null && pos > 0) {
            if (pos <= ending) z += FlightPath.z(sl, pos)
            else {
                pull = ((pos - ending) / 1000.0 / PULL_S).coerceIn(0.0, 1.0)
                z += FlightPath.z(sl, ending) - PULL_DIST * FlightPath.ease(pull)
            }
        }
        moving = pos != null && sync?.paused != true

        // Year being shown (and the one before it, fading out), from the timeline: every wall agrees.
        var yi = -1
        if (pos != null) for (k in years.indices) { if (years[k].second <= pos) yi = k else break }
        val year = years.getOrNull(yi)
        val prevYear = years.getOrNull(yi - 1)

        resW = w.toFloat(); resH = h.toFloat()
        count = 0
        Gl.bindTarget()

        // 1. The star field, one for the whole strip, centred on the middle wall.
        val fullness = if (j != null && year != null && !isHero) {
            val most = j.perYear.values.maxOrNull()?.coerceAtLeast(1) ?: 1
            (j.perYear[year.first] ?: 0).toFloat() / most
        } else 0f
        glDisable(GL_BLEND)
        glUseProgram(flyProg)
        glUniform2f(uf.getValue("u_res"), resW, resH)
        glUniform3f(uf.getValue("u_strip"), s.x0.toFloat(), s.span.toFloat(), s.total.toFloat())
        glUniform1f(uf.getValue("u_z"), (z / FlightPath.DEPTH).toFloat())
        glUniform1f(uf.getValue("u_density"), 0.30f + 0.30f * fullness * sideA)
        glUniform1f(uf.getValue("u_gain"), gain)
        glUniform1f(uf.getValue("u_pull"), pull.toFloat())
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        count++

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied; alpha 0 = additive glow
        glUseProgram(quadProg)
        glUniform2f(uq.getValue("u_res"), resW, resH)
        glUniform1i(uq.getValue("u_tex"), 0)
        glActiveTexture(GL_TEXTURE0)

        val cur = if (pos != null) current(sl, pos) else -1
        loads(j, sl, cur, pos, year?.first)

        if (j != null && pos != null) {
            // 2. The side layer (S5): on the side walls, faint behind the photo on a single wall.
            if (sideA > 0f && (s.wall in sideWalls)) {
                sideLayer(j, sl, pos, s.wall, sideWalls, sideA * gain, year, prevYear, ending, tS)
            }
            // 3. Bloom of the big day around the middle wall.
            if (sideA > 0f && !single) bloom(j, sl, pos, s.wall, heroWall, sideA * gain)
            // 4. The middle wall: the photo opening out of its star.
            if (isHero && cur >= 0 && pos <= ending) photo(j, sl[cur], pos, gain)
            // 5. The ending: every star of the journey everywhere, the people's constellation.
            if (pos > ending) endingLayer(j, sl, pos, s.wall, isHero, sideWalls, ending, gain, tS)
        }

        // Messages on the middle wall: what is missing (2.3) or that we are waiting for the song.
        if (isHero) message(f, sync, pos, tS)

        glBindVertexArray(0)
        glDisable(GL_BLEND)
        ConstellationStats.posMs = pos ?: -1L
        ConstellationStats.slot = cur
        ConstellationStats.slots = sl.size
        ConstellationStats.loaded = (photos?.loadedCount ?: 0) + (thumbs?.loadedCount ?: 0) + (faces?.loadedCount ?: 0)
        ConstellationStats.status = f?.status?.name ?: "NO_STORY"
        return count
    }

    /** The slot on screen at [pos] (approaching, open or closing), -1 if none. */
    private fun current(sl: List<Slot>, pos: Long): Int {
        var i = -1
        for (k in sl.indices) {
            val st = sl[k].openMs - approachMs(sl[k])
            if (st <= pos) i = k else break
        }
        return if (i >= 0 && pos < sl[i].endMs) i else -1
    }

    private fun approachMs(s: Slot) = minOf(s.flightMs, APPROACH_MS)

    /** Tells the loaders what is needed next (only when it changes) and uploads one of each. */
    private fun loads(j: Journey?, sl: List<Slot>, cur: Int, pos: Long?, year: Int?) {
        val pl = photos ?: return
        if (j != null) {
            val from = when {
                cur >= 0 -> cur
                pos == null -> 0
                else -> sl.indexOfFirst { it.openMs - approachMs(it) > pos }.let { if (it < 0) sl.size else it }
            }
            val want = ArrayList<String>(4 + BLOOM)
            for (k in from until minOf(sl.size, from + AHEAD)) j.moments.getOrNull(sl[k].moment)?.let { want += it.photo.id }
            val big = sl.firstOrNull { it.kind == Kind.BIG }
            if (big != null && pos != null && pos > big.openMs - 20_000 && pos < big.endMs + 2_000) want += j.bloom.take(BLOOM)
            if (want != wantedP) { wantedP = want; pl.want(want); want.firstOrNull()?.let { pl.urgent(it) } }
            val tw = if (year == null) emptyList() else j.sides[year].orEmpty().take(THUMBS)
            if (tw != wantedT) { wantedT = tw; thumbs?.want(tw) }
        }
        val fw = feed?.story?.people.orEmpty()
        if (fw != wantedF) { wantedF = fw; faces?.want(fw) }
        pl.uploadOne(); thumbs?.uploadOne(); faces?.uploadOne()
    }

    // ---- Drawing helpers --------------------------------------------------------------------------

    private fun quad(mode: Int, x: Float, y: Float, qw: Float, qh: Float, alpha: Float, tex: Int = 0,
                     tint: FloatArray = WHITE, uv: Salon.Crop = FULL) {
        if (alpha <= 0.003f || qw <= 0f || qh <= 0f) return
        glUniform1i(uq.getValue("u_mode"), mode)
        glUniform4f(uq.getValue("u_quad"), x, y, qw, qh)
        glUniform1f(uq.getValue("u_alpha"), alpha.coerceAtMost(1.5f))
        glUniform3f(uq.getValue("u_tint"), tint[0], tint[1], tint[2])
        glUniform4f(uq.getValue("u_uv"), uv.u0, uv.v0, uv.u1, uv.v1)
        glBindTexture(GL_TEXTURE_2D, tex)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        count++
    }

    /** A soft star of radius [r] px (additive). */
    private fun glow(cx: Float, cy: Float, r: Float, alpha: Float, tint: FloatArray) = quad(2, cx - r, cy - r, 2 * r, 2 * r, alpha, 0, tint)

    private fun text(l: Label, cx: Float, cy: Float, alpha: Float, tint: FloatArray = WHITE) =
        quad(3, cx - l.w / 2f, cy - l.h / 2f, l.w.toFloat(), l.h.toFloat(), alpha, l.tex, tint)

    /** A person's star: their face in a disc with a soft ring (a plain star until the face loads). */
    private fun face(pid: String, x: Float, y: Float, sz: Float, alpha: Float) {
        val p = faces?.get(pid)
        if (p == null || p.tex == 0) { glow(x, y, sz * 0.5f, alpha * 0.7f, STAR); return }
        val a = p.aspect
        val uv = if (a >= 1f) { val m = (1f - 1f / a) / 2; Salon.Crop(m, 0f, 1f - m, 1f) } else { val m = (1f - a) / 2; Salon.Crop(0f, m, 1f, 1f - m) }
        glow(x, y, sz * 0.9f, alpha * 0.25f, STAR)
        quad(1, x - sz / 2, y - sz / 2, sz, sz, alpha, p.tex, STAR, uv)
    }

    /** Centre of all faces (image coordinates, y down), or a bit above the middle. */
    private fun faceCentre(fs: List<Salon.Box>): Pair<Float, Float> {
        if (fs.isEmpty()) return 0.5f to 0.42f
        return ((fs.minOf { it.x1 } + fs.maxOf { it.x2 }) / 2) to ((fs.minOf { it.y1 } + fs.maxOf { it.y2 }) / 2)
    }

    // ---- The middle wall ----------------------------------------------------------------------------

    /** The photo of [sl]: a star approaching, opening, a slow push-in on the faces, closing (S3/S7). */
    private fun photo(j: Journey, sl: Slot, pos: Long, gain: Float) {
        val m = j.moments.getOrNull(sl.moment) ?: return
        val pl = photos ?: return
        val big = sl.kind == Kind.BIG
        val cx = resW / 2
        val cy = resH / 2
        val appr = approachMs(sl).coerceAtLeast(1L)
        val openLen = minOf(OPEN_MS, maxOf(200L, sl.holdMs / 3))
        val closeLen = minOf(CLOSE_MS, maxOf(150L, sl.holdMs / 4))
        val open = when {
            pos < sl.openMs -> 0f
            pos < sl.openMs + openLen -> smooth((pos - sl.openMs).toDouble() / openLen)
            pos < sl.endMs - closeLen -> 1f
            else -> 1f - smooth((pos - (sl.endMs - closeLen)).toDouble() / closeLen)
        }
        val starIn = if (pos < sl.openMs) smooth((pos - (sl.openMs - appr)).toDouble() / appr) else 1f
        val tone = if (big) GOLD else STAR
        glow(cx, cy, resH * (0.025f + 0.05f * starIn), starIn * (1f - open) * gain, tone)

        val p = pl.get(m.photo.id)
        if (p == null || p.tex == 0) { if (pos >= sl.openMs - appr) pl.urgent(m.photo.id); return }
        if (open <= 0f) return
        // Owner 2026-10-18: the open photo fills the largest circle that fits the wall, cropped
        // square around the faces (the star it came from, grown to the whole wall).
        val fw = minOf(resW, resH)
        val fh = fw
        val sc = 0.04f + 0.96f * open
        val holdT = ((pos - sl.openMs).toDouble() / sl.holdMs.coerceAtLeast(1L)).coerceIn(0.0, 1.0)
        val k = 1f + PUSH * (holdT * (2 - holdT)).toFloat() // fast at first, settling
        // A square window of the image (in uv), shrinking with the push-in.
        val a = p.aspect.coerceAtLeast(0.01f)
        val ww = (if (a >= 1f) 1f / a else 1f) / k
        val wh = (if (a >= 1f) 1f else a) / k
        val (fx, fy) = faceCentre(p.faces)
        val u0 = (fx - ww / 2).coerceIn(0f, 1f - ww)
        val v0 = (fy - wh / 2).coerceIn(0f, 1f - wh)
        if (big) glow(cx, cy, fw * 0.75f * sc, 0.22f * open * gain, GOLD)
        val tint = if (big) floatArrayOf(gain * 1.03f, gain, gain * 0.95f) else floatArrayOf(gain, gain, gain)
        quad(4, cx - fw * sc / 2, cy - fh * sc / 2, fw * sc, fh * sc, open, p.tex, tint, Salon.Crop(u0, v0, u0 + ww, v0 + wh))

        // Someone new: their name under their first photo.
        if (m.newPeople.isNotEmpty()) {
            val names = m.newPeople.mapNotNull { feed?.names?.get(it) }.filter { it.isNotBlank() }
            if (names.isNotEmpty()) {
                val na = open * smooth((pos - sl.openMs - openLen - 300).toDouble() / 600)
                val l = label(names.joinToString(", "), resH * 0.05f, maxW = (resW * 0.8f).toInt())
                // Over the bottom of the circle (it fills the wall's height: no room above it).
                text(l, cx, cy - fh * sc * 0.38f, na * 0.9f * gain)
            }
        }
    }

    // ---- The side walls (S5) ----------------------------------------------------------------------

    private fun gather(pos: Long, ending: Long): Float =
        if (pos <= ending) 0f else smooth((pos - ending - GATHER_DELAY_MS).toDouble() / GATHER_MS)

    private fun sideLayer(j: Journey, sl: List<Slot>, pos: Long, wall: Int, sideWalls: List<Int>, a: Float,
                          year: Pair<Int, Long>?, prevYear: Pair<Int, Long>?, ending: Long, tS: Double) {
        val n = sideWalls.size
        val fadeIn = if (year != null) smooth((pos - year.second) / 1500.0) else 0f
        // The years passing as huge faint numerals.
        if (year != null) text(label(year.first.toString(), resH * 0.42f), resW / 2, resH / 2, 0.07f * a * fadeIn, PALE)
        if (prevYear != null && fadeIn < 1f) text(label(prevYear.first.toString(), resH * 0.42f), resW / 2, resH / 2, 0.07f * a * (1f - fadeIn), PALE)
        // The year's galaxy: tiny photos left out, drifting outwards.
        if (year != null) galaxy(j, year, fadeIn, pos, wall, sideWalls, a)
        if (prevYear != null && fadeIn < 1f) galaxy(j, prevYear, 1f - fadeIn, pos, wall, sideWalls, a)
        // The opened photos gone back into the sky as warm stars.
        for (s in sl) {
            if (s.endMs > pos) break
            val m = s.moment.toLong()
            if (sideWalls[(rnd(m, 1) * n).toInt().coerceAtMost(n - 1)] != wall) continue
            val x = (0.05f + 0.90f * rnd(m, 2)) * resW
            val y = (0.07f + 0.86f * rnd(m, 3)) * resH
            val big = s.kind == Kind.BIG
            val r = resH * (0.03f + 0.02f * rnd(m, 4)) * (if (big) 2f else 1f)
            val tw = 0.8f + 0.2f * sin(tS * 1.3 + m).toFloat()
            glow(x, y, r, a * 0.8f * smooth((pos - s.endMs) / 1500.0) * tw, if (big) GOLD else WARM)
        }
        // A star with a face for each person, born with their first photo.
        val g = gather(pos, ending)
        for ((k, pr) in firsts.withIndex()) {
            if (pr.second > pos || sideWalls[k % n] != wall) continue
            val kk = k + 977L
            val x = (0.22f + 0.56f * rnd(kk, 1)) * resW
            val y = (0.28f + 0.48f * rnd(kk, 2)) * resH
            face(pr.first, x, y, resH * 0.11f, a * smooth((pos - pr.second) / 2000.0) * (1f - g))
        }
    }

    private fun galaxy(j: Journey, y: Pair<Int, Long>, fade: Float, pos: Long, wall: Int, sideWalls: List<Int>, a: Float) {
        val tl = thumbs ?: return
        val n = sideWalls.size
        val age = (pos - y.second) / 1000f
        for ((k, id) in j.sides[y.first].orEmpty().take(THUMBS).withIndex()) {
            if (sideWalls[k % n] != wall) continue
            val p = tl.get(id) ?: continue
            if (p.tex == 0) continue
            val hs = id.hashCode().toLong()
            val bx = (0.12f + 0.76f * rnd(hs, 1)) * resW
            val by = (0.15f + 0.70f * rnd(hs, 2)) * resH
            val dx = bx - resW / 2
            val dy = by - resH / 2
            val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
            val d = age * DRIFT_PX
            val x = bx + dx / len * d
            val yy = by + dy / len * d
            val sz = resH * (0.10f + 0.06f * rnd(hs, 3))
            val qw = if (p.aspect >= 1f) sz else sz * p.aspect
            val qh = if (p.aspect >= 1f) sz / p.aspect else sz
            val al = fade * a * 0.5f * smooth((age - k * 0.25) / 1.2)
            glow(x, yy, sz * 0.9f, al * 0.25f, STAR)
            quad(0, x - qw / 2, yy - qh / 2, qw, qh, al, p.tex, DIM)
        }
    }

    /** The big moment's day blooming around the middle wall, on its two neighbours (S5). */
    private fun bloom(j: Journey, sl: List<Slot>, pos: Long, wall: Int, heroWall: Int, a: Float) {
        val bs = sl.firstOrNull { it.kind == Kind.BIG } ?: return
        if (pos < bs.openMs || pos > bs.endMs + 1500) return
        val left = wall == heroWall - 1
        if (!left && wall != heroWall + 1) return
        val appear = smooth((pos - bs.openMs - 400) / 1500.0) * (1f - smooth((pos - bs.endMs) / 1500.0))
        for ((k, id) in j.bloom.take(BLOOM).withIndex()) {
            if ((k % 2 == 0) != left) continue
            val p = photos?.get(id) ?: continue
            if (p.tex == 0) continue
            val r = k / 2
            val sz = resH * 0.30f
            val qw = if (p.aspect >= 1f) sz else sz * p.aspect
            val qh = if (p.aspect >= 1f) sz / p.aspect else sz
            val edge = if (left) resW * 0.80f else resW * 0.20f
            val x = edge + (if (left) -1f else 1f) * (r % 2) * resW * 0.18f
            val y = resH * (0.78f - 0.28f * r)
            val sc = 0.6f + 0.4f * appear
            glow(x, y, sz * 0.8f * sc, appear * a * 0.18f, GOLD)
            quad(0, x - qw * sc / 2, y - qh * sc / 2, qw * sc, qh * sc, appear * a, p.tex, WARM_TINT)
        }
    }

    // ---- The ending (S6) ----------------------------------------------------------------------------

    private fun endingLayer(j: Journey, sl: List<Slot>, pos: Long, wall: Int, isHero: Boolean, sideWalls: List<Int>,
                            ending: Long, gain: Float, tS: Double) {
        val since = pos - ending
        val all = smooth(since / 3000.0)
        // Every star of the journey, on every wall.
        for (s in sl) {
            val m = s.moment.toLong()
            val big = s.kind == Kind.BIG
            val x = (0.04f + 0.92f * rnd(m * 7 + wall, 5)) * resW
            val y = (0.05f + 0.90f * rnd(m * 7 + wall, 6)) * resH
            val tw = 0.75f + 0.25f * sin(tS * 0.9 + m * 1.7).toFloat()
            val r = resH * (0.025f + 0.02f * rnd(m, 4)) * (if (big) 2f else 1f)
            glow(x, y, r, all * 0.6f * gain * tw, if (big) GOLD else WARM)
        }
        if (!isHero) return
        // The people's stars gather into a small constellation, then their names.
        val g = gather(pos, ending)
        val np = firsts.size
        if (np == 0 || g <= 0f) return
        val ring = if (np == 1) 0f else resH * 0.22f
        val pts = firsts.indices.map { k ->
            val ang = 2 * PI * k / np - PI / 2
            (resW / 2 + (cos(ang) * ring * 1.25f).toFloat()) to (resH * 0.55f + (sin(ang) * ring).toFloat())
        }
        if (np > 1) for (k in pts.indices) {
            val (x1, y1) = pts[k]
            val (x2, y2) = pts[(k + 1) % np]
            if (np == 2 && k == 1) break
            for (d in 1..5) { val t = d / 6f; glow(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, resH * 0.008f, g * 0.35f * gain, STAR) }
        }
        val na = smooth((since - GATHER_DELAY_MS - GATHER_MS - 1500).toDouble() / 1500)
        for ((k, pr) in firsts.withIndex()) {
            val (x, y) = pts[k]
            val sz = resH * 0.13f
            face(pr.first, x, y, sz, g * gain)
            val name = feed?.names?.get(pr.first)
            if (!name.isNullOrBlank() && na > 0f) {
                val l = label(name, resH * 0.034f)
                text(l, x, y - sz * 0.75f, na * 0.85f * gain)
            }
        }
    }

    // ---- Messages (2.3) ---------------------------------------------------------------------------

    private fun message(f: JourneyFeed?, sync: JourneySync?, pos: Long?, tS: Double) {
        val problem = sync?.problem ?: when (f?.status) {
            JourneyFeed.Status.NOT_CONFIGURED, JourneyFeed.Status.OFFLINE -> JourneySync.NO_IMMICH
            JourneyFeed.Status.EMPTY -> JourneySync.NO_PHOTOS
            else -> null
        } ?: if (f == null && tS > 6) JourneySync.NO_STORY else null
        val res = when {
            problem != null -> when (problem) {
                JourneySync.NO_LISTENER -> R.string.journey_msg_listener
                JourneySync.NO_APP -> R.string.journey_msg_app
                JourneySync.NO_IMMICH -> R.string.journey_msg_immich
                JourneySync.NO_PHOTOS -> R.string.journey_msg_photos
                JourneySync.NO_STORY -> R.string.journey_msg_story
                JourneySync.NO_SONG -> R.string.journey_msg_song
                else -> R.string.journey_msg_wait
            }
            // Before the clock starts: a silent story (or one whose plan isn't built yet) is
            // gathering its photos; only a song story waits for the song (owner 2026-10-18).
            pos == null && tS > 4 ->
                if (f?.built == null || f.story.song.quietMs != null) R.string.journey_msg_prepare
                else R.string.journey_msg_wait
            sync?.paused == true -> R.string.journey_msg_paused
            else -> return
        }
        val l = label(ctx.getString(res), resH * 0.045f, maxW = (resW * 0.8f).toInt())
        val y = if (pos == null) resH * 0.5f else resH * 0.1f
        text(l, resW / 2, y, 0.85f * smooth((tS - 1.0) / 1.0), PALE)
    }

    private companion object {
        const val LABELS = 24
        /** The star grows out of the depth this long before its photo opens. */
        const val APPROACH_MS = 900L
        const val OPEN_MS = 700L
        const val CLOSE_MS = 500L
        /** Push-in over a hold: up to 9 % closer, towards the faces. */
        const val PUSH = 0.09f
        /** Photos loaded ahead on the middle wall. */
        const val AHEAD = 4
        const val BLOOM = 6
        const val THUMBS = 12
        const val DRIFT_PX = 6f
        /** The ending: the camera pulls back [PULL_DIST] star units over [PULL_S] seconds. */
        const val PULL_S = 14.0
        const val PULL_DIST = 1.5
        const val GATHER_DELAY_MS = 2_000L
        const val GATHER_MS = 3_000L

        val WHITE = floatArrayOf(1f, 1f, 1f)
        val STAR = floatArrayOf(0.85f, 0.9f, 1f)
        val WARM = floatArrayOf(1f, 0.74f, 0.45f)
        val GOLD = floatArrayOf(1f, 0.82f, 0.48f)
        val PALE = floatArrayOf(0.92f, 0.9f, 0.86f)
        val DIM = floatArrayOf(0.8f, 0.8f, 0.82f)
        val WARM_TINT = floatArrayOf(1f, 0.96f, 0.88f)
        val FULL = Salon.Crop(0f, 0f, 1f, 1f)

        // Stars flown through: a few layers of procedural stars, each sliding from the far depth to
        // the camera as u_z grows, the vanishing point at the strip's centre (the middle wall).
        const val FS_FLY = """#version 300 es
precision highp float;
uniform vec2 u_res;
uniform vec3 u_strip;
uniform float u_z;
uniform float u_density;
uniform float u_gain;
uniform float u_pull;
out vec4 o;
""" + Glsl.LIB + """
void main() {
    vec2 uv = gl_FragCoord.xy / u_res;
    vec2 P = vec2(u_strip.x + uv.x * u_strip.y - u_strip.z * 0.5, (uv.y - 0.5) * u_res.y * u_strip.y / u_res.x);
    float pxPerUnit = u_res.x / u_strip.y;
    vec3 c = vec3(0.004, 0.005, 0.012) * (1.0 - 0.5 * length(P));
    const int N = 5;
    for (int i = 0; i < N; i++) {
        float fi = float(i) / float(N);
        float d = fract(fi + u_z);
        float layer = floor(fi + u_z) * float(N) + float(i);
        float scale = mix(10.0, 0.45, d);
        float fade = smoothstep(0.0, 0.3, d) * (1.0 - smoothstep(0.82, 1.0, d));
        vec2 q = P * scale * 3.0 + vec2(hash11(layer) * 97.0, hash11(layer + 3.7) * 61.0);
        vec2 cell = floor(q);
        vec2 f = fract(q) - 0.5;
        float hs = hash12(cell + layer * 13.1);
        vec2 sp = (vec2(hash12(cell + 1.3), hash12(cell + 7.7)) - 0.5) * 0.7;
        float cellPx = pxPerUnit / (scale * 3.0);
        float dist = length(f - sp) * cellPx;
        float r = mix(0.55, 2.6, d * d);
        float on = step(1.0 - u_density, hs);
        float b = on * fade * (0.35 + 0.65 * hash12(cell + 5.1)) * exp(-dist * dist / (r * r));
        vec3 tint = mix(vec3(0.75, 0.82, 1.0), vec3(1.0, 0.88, 0.72), hash12(cell + 9.3));
        c += tint * b * (1.0 + 0.4 * u_pull);
    }
    o = vec4(finish(c * u_gain, gl_FragCoord.xy), 1.0);
}"""

        // A quad over u_quad (x, y, w, h in px, y up).
        const val VS_QUAD = """#version 300 es
uniform vec2 u_res;
uniform vec4 u_quad;
out vec2 v_uv;
void main() {
    vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_uv = q;
    gl_Position = vec4((u_quad.xy + q * u_quad.zw) / u_res * 2.0 - 1.0, 0.0, 1.0);
}"""

        // Modes: 0 photo (soft edges), 1 face disc with a ring, 2 glow star (additive), 3 text,
        // 4 photo in a circle (soft rim).
        // u_uv = (u0, v0, u1, v1) in image coordinates, v down. Output premultiplied.
        const val FS_QUAD = """#version 300 es
precision mediump float;
uniform int u_mode;
uniform float u_alpha;
uniform vec3 u_tint;
uniform vec4 u_uv;
uniform sampler2D u_tex;
in vec2 v_uv;
out vec4 o;
void main() {
    vec2 t = vec2(mix(u_uv.x, u_uv.z, v_uv.x), mix(u_uv.w, u_uv.y, v_uv.y));
    if (u_mode == 0) {
        vec2 e = min(v_uv, 1.0 - v_uv);
        float a = u_alpha * smoothstep(0.0, 0.012, min(e.x, e.y));
        o = vec4(texture(u_tex, t).rgb * u_tint * a, a);
    } else if (u_mode == 1) {
        vec2 d = v_uv * 2.0 - 1.0;
        float r = length(d);
        float disc = 1.0 - smoothstep(0.62, 0.66, r);
        vec2 ft = vec2(mix(u_uv.x, u_uv.z, d.x / 1.3 + 0.5), mix(u_uv.w, u_uv.y, d.y / 1.3 + 0.5));
        float ring = exp(-pow((r - 0.69) / 0.05, 2.0)) * 0.7;
        vec3 c = texture(u_tex, ft).rgb * disc + u_tint * ring * (1.0 - disc);
        o = vec4(c * u_alpha, disc * u_alpha);
    } else if (u_mode == 2) {
        float r = length(v_uv * 2.0 - 1.0);
        float g = exp(-r * r * 14.0) + 0.22 * exp(-r * r * 3.5);
        g *= 1.0 - smoothstep(0.85, 1.0, r);
        o = vec4(u_tint * g * u_alpha, 0.0);
    } else if (u_mode == 4) {
        float r = length(v_uv * 2.0 - 1.0);
        float a = u_alpha * (1.0 - smoothstep(0.975, 1.0, r));
        o = vec4(texture(u_tex, t).rgb * u_tint * a, a);
    } else {
        float a = texture(u_tex, t).a * u_alpha;
        o = vec4(u_tint * a, a);
    }
}"""
    }
}

/** What the Constelatia scene is doing on this wall (for /api/journey and logs). */
object ConstellationStats {
    @Volatile var posMs = -1L
    @Volatile var slot = -1
    @Volatile var slots = 0
    @Volatile var loaded = 0
    @Volatile var status = ""

    fun clear() { posMs = -1L; slot = -1; slots = 0; loaded = 0; status = "" }
}
