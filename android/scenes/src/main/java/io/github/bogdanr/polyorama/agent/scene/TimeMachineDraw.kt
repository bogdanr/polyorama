package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.mood.MoodEngine
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.timemachine.TimeMachine
import io.github.bogdanr.polyorama.core.timemachine.Prowl
import io.github.bogdanr.polyorama.core.timemachine.film.Mystery
import io.github.bogdanr.polyorama.core.timemachine.film.PackCatalog
import io.github.bogdanr.polyorama.core.timemachine.film.Spot
import io.github.bogdanr.polyorama.core.timemachine.film.Staging
import io.github.bogdanr.polyorama.core.timemachine.LabTour
import io.github.bogdanr.polyorama.core.timemachine.TimeMachineFacts
import io.github.bogdanr.polyorama.core.timemachine.TimeWords
import io.github.bogdanr.polyorama.core.timemachine.art.Actor
import io.github.bogdanr.polyorama.core.timemachine.art.Ink
import io.github.bogdanr.polyorama.core.timemachine.art.Lane
import io.github.bogdanr.polyorama.core.timemachine.art.Sheet
import io.github.bogdanr.polyorama.core.timemachine.art.Stage
import io.github.bogdanr.polyorama.core.timemachine.art.Painter
import io.github.bogdanr.polyorama.core.timemachine.art.Shape
import io.github.bogdanr.polyorama.core.timemachine.art.Slice
import io.github.bogdanr.polyorama.core.timemachine.art.World
import io.github.bogdanr.polyorama.scenes.R
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The worlds' painter on the wall: Android's Canvas into a bitmap (the host tests use Java2D). */
class AndroidPainter(val bitmap: Bitmap, override val lang: String = "en") : Painter {
    override val width get() = bitmap.width
    override val height get() = bitmap.height
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun set(s: Shape) {
        path.rewind()
        var i = 0
        val v = s.pts
        for (op in s.ops) when (op) {
            Shape.MOVE -> { path.moveTo(v[i], v[i + 1]); i += 2 }
            Shape.LINE -> { path.lineTo(v[i], v[i + 1]); i += 2 }
            Shape.QUAD -> { path.quadTo(v[i], v[i + 1], v[i + 2], v[i + 3]); i += 4 }
            Shape.CUBIC -> { path.cubicTo(v[i], v[i + 1], v[i + 2], v[i + 3], v[i + 4], v[i + 5]); i += 6 }
            else -> path.close()
        }
    }

    private fun ink(k: Ink) {
        paint.shader = null
        paint.color = Color.WHITE
        when (k) {
            is Ink.Solid -> paint.color = k.argb
            is Ink.Linear -> paint.shader = LinearGradient(k.x0, k.y0, k.x1, k.y1, k.colors, k.stops, Shader.TileMode.CLAMP)
            is Ink.Radial -> paint.shader = RadialGradient(k.cx, k.cy, k.r, k.colors, k.stops, Shader.TileMode.CLAMP)
        }
    }

    override fun fill(shape: Shape, ink: Ink) {
        if (shape.empty) return
        set(shape); ink(ink)
        paint.style = Paint.Style.FILL
        canvas.drawPath(path, paint)
    }

    override fun stroke(shape: Shape, ink: Ink, width: Float) {
        if (shape.empty) return
        set(shape); ink(ink)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, paint)
    }

    private val light by lazy { android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
    private val medium by lazy { android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }

    override fun text(s: String, x: Float, y: Float, size: Float, ink: Ink, align: Int, bold: Boolean) {
        ink(ink)
        paint.style = Paint.Style.FILL
        paint.typeface = if (bold) medium else light
        paint.textSize = size
        paint.textAlign = if (align == 0) Paint.Align.CENTER else if (align > 0) Paint.Align.RIGHT else Paint.Align.LEFT
        canvas.drawText(s, x, y, paint)
    }

    override fun clip(shape: Shape, draw: () -> Unit) {
        if (shape.empty) return
        set(shape)
        val keep = Path(path)
        canvas.save()
        canvas.clipPath(keep)
        try { draw() } finally { canvas.restore() }
    }
}

/**
 * The time machine (scene `timemachine`, plan time-machine v1): the room is the cabin of a machine
 * that flies through time. What happens when comes from [TimeMachine] (core, f(state, show time),
 * the same on every wall); this draws it:
 *
 * - the **world** of a time: this wall's stretch of its painted layers ([World], painted here on a
 *   worker while the machine flies, never on the GL thread), put together with the sky and the air
 *   between them by `timemachine/world.glsl`;
 * - the **tunnel** (`tunnel.glsl`), light added over whatever is there, in the room's perspective:
 *   the hero wall looks ahead, the side walls see it rush past;
 * - the **words**: the destination, the countdown, the years rolling by, the title on arrival.
 *
 * No flashes: the arrival's light swells and fades over seconds (TimeMachineTest holds it to that).
 */
class TimeMachineDraw(private val ctx: Context) : SceneDraw {
    private val def = Scenes.TIMEMACHINE
    private var glow = 0
    private var plate = 0
    private var back = 0
    private var near = 0
    /** The sky overhead and the ground underfoot: what a projector on the ceiling or the floor shows of a world. */
    private var sky = 0
    private var ground = 0
    private val puppets = PuppetBatch()
    private val air = MoteBatch()
    private val motes = io.github.bogdanr.polyorama.core.timemachine.art.Motes()
    private val tunnel = TimeTunnel()
    /** The worlds as they are filmed (plan v3); the painted ones below stand in while this wall has not fetched its views. */
    private val film = TimeMachineFilm(ctx)
    private var vao = 0
    private var noise = 0
    private val locs = HashMap<String, Int>()
    private val words = Words()
    private val card = Card()
    /** Two painters: a world's layers are painted side by side (a wall has four cores, and the flight is short). */
    private val painter = Executors.newFixedThreadPool(2) { r -> Thread(r, "tm-paint").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    private val programs = io.github.bogdanr.polyorama.agent.mood.ProgramCache(ctx)

    /**
     * A linked program, from the wall's cache of program binaries when it has it: compiling these
     * shaders took a HY300 3.2 s the first time, with the wall black.
     */
    private fun program(vs: String, fs: String): Int {
        val r = programs.get(io.github.bogdanr.polyorama.core.mood.MoodShaders.Source(vs, null), io.github.bogdanr.polyorama.core.mood.MoodShaders.Source(fs, null))
        if (r.program == 0) SceneStats.err("time machine: shader: ${r.issues.joinToString("; ")}")
        return r.program
    }

    /**
     * Painted layers are kept as files (a HY300 needs 20 s to paint a world, more than the flight
     * to it lasts): the next visit reads them in a moment. They belong to this build of the app
     * (a new build may paint differently) and to this picture's place in the room.
     */
    private val layerDir = java.io.File(ctx.cacheDir, "timemachine")
    private val build: Long = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime } catch (e: Exception) { 0L }

    private fun layerFile(key: String, layer: Int): java.io.File {
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        return java.io.File(layerDir, "$build-$h-l$layer.png")
    }

    private val sets = HashMap<Int, LayerSet>()
    private var fails = 0
    private var year = 0
    private var yearAtMs = 0L
    private var lastT = Double.NaN
    private var cleaned = false

    /** One world's layers for this wall: painted on the worker, then one texture a frame on the GL thread. */
    private class LayerSet(val era: Int, val key: String, val world: World) {
        val tex = IntArray(World.MAX_LAYERS)
        val pending = AtomicReferenceArray<Bitmap?>(World.MAX_LAYERS)
        var uploaded = 0
        val jobs = ArrayList<Future<*>>()
        /** The back plate (sky and far layers, drawn once): its texture and framebuffer; 0 = not made yet. */
        var plateTex = 0
        var plateFbo = 0
        /** The puppets' parts ([Sheet]): painted after the layers, then a texture. Null = this world has no creatures. */
        @Volatile var sheet: Sheet? = null
        val sheetBitmap = java.util.concurrent.atomic.AtomicReference<Bitmap?>()
        var sheetTex = 0
        /** For asking the world where its ground is (the creatures' feet). */
        var slice: Slice? = null
        /** 0..1: it fades in from the moment it is whole, so a late picture never pops in. */
        var shown = 0.0
        val ready get() = plateTex != 0
    }

    override fun created() {
        // A new context: the old textures and programs are gone.
        sets.values.forEach { set -> set.jobs.forEach { it.cancel(false) } }
        sets.clear()
        locs.clear()
        words.created(::program)
        card.created(::program)
        vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
        noise = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, noise)
        val nb = ByteBuffer.allocateDirect(256 * 256 * 4).order(ByteOrder.nativeOrder())
        nb.put(MoodEngine.noiseBytes()).position(0)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 256, 256, 0, GL_RGBA, GL_UNSIGNED_BYTE, nb)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT)
        val common = asset("common.glsl")
        fun pass(name: String) = program(VS, "#version 300 es\nprecision highp float;\nprecision highp int;\n$common\n${asset("$name.glsl")}")
        glow = pass("glow")
        plate = pass("plate")
        back = pass("back")
        near = pass("near")
        sky = pass("sky")
        ground = pass("ground")
        puppets.created(::program)
        air.created(::program)
        tunnel.created(::program)
        val top = "#version 300 es\nprecision highp float;\nprecision highp int;\n"
        val filmText = asset("film.glsl")
        film.created({ parts -> "$top$parts$common\n$filmText" }, top + common.replace("out vec4 o_frag;", "layout(location = 0) out vec4 o_frag;\nlayout(location = 1) out vec4 o_two;") + "\n" + asset("filmair.glsl"), VS, ::program)
    }

    private fun asset(name: String): String = try {
        ctx.assets.open("timemachine/$name").use { String(it.readBytes(), Charsets.UTF_8) }
    } catch (e: Exception) {
        SceneStats.err("time machine: $name: ${e.message}"); ""
    }

    private fun loc(p: Int, name: String) = locs.getOrPut("$p/$name") { glGetUniformLocation(p, name) }

    override fun stopped() {
        lastT = Double.NaN
        val live = EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
        for (s in sets.values) release(s, live)
        sets.clear()
        film.stopped(live)
    }

    private fun release(s: LayerSet, gl: Boolean = true) {
        s.jobs.forEach { it.cancel(false) }
        for (i in 0 until World.MAX_LAYERS) s.pending.getAndSet(i, null)?.recycle()
        s.sheetBitmap.getAndSet(null)?.recycle()
        if (gl) {
            glDeleteTextures(s.tex.size, s.tex, 0)
            if (s.plateTex != 0) glDeleteTextures(1, intArrayOf(s.plateTex), 0)
            if (s.sheetTex != 0) glDeleteTextures(1, intArrayOf(s.sheetTex), 0)
            if (s.plateFbo != 0) glDeleteFramebuffers(1, intArrayOf(s.plateFbo), 0)
        }
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int = try {
        val n = frame(s, tS, w, h)
        fails = 0
        n
    } catch (t: Throwable) {
        // One bad frame must not take the wall down: record the first of a run and skip the frame.
        if (fails++ % 100 == 0) SceneHost.current.caught("time machine frame", t)
        0
    }

    private fun nowYear(): Int {
        val now = System.currentTimeMillis()
        if (year == 0 || now - yearAtMs > 60_000) {
            year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR); yearAtMs = now
        }
        return year
    }

    private fun frame(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        if (glow == 0 || plate == 0 || back == 0 || near == 0 || w <= 0 || h <= 0) return 0
        val p = def.normalize(s.params)
        val trip = TimeMachine.trip(def, p, s.t0Ms, s.pace)
        val sec = tS - (trip.startMs - s.t0Ms) / 1000.0
        val f = TimeMachine.at(trip, sec, nowYear())
        val bright = 1f                                          // always full (2026-12-19: no `brightness` setting)
        val dt = if (lastT.isNaN()) 0.0 else (tS - lastT).coerceIn(0.0, 0.5)
        lastT = tS
        val shots = Reel(s, trip, f)
        if (cabin(s).pitch != 0) return overhead(s, tS, f, trip, bright, w, h, shots, dt)

        // Which worlds this moment needs: where the machine is going (painted during the flight)
        // and, until the launch has melted it away, where it stands.
        val keep = HashSet<Int>()
        val to = if (shots.to != null) null else want(trip.to, s, w, h).also { keep += trip.to }
        val leaving = !trip.still && !trip.flying && f.fromWorld > 0.0
        val from = if (leaving && shots.from == null) want(trip.from, s, w, h).also { keep += trip.from } else null
        sets.entries.removeAll { (era, set) -> if (era in keep) false else { release(set); true } }
        to?.let { upload(it, s, w, h) }; from?.let { upload(it, s, w, h) }
        for (set in sets.values) if (set.ready) set.shown = min(1.0, set.shown + dt / FADE_IN_S)

        glDisable(GL_DEPTH_TEST)
        glDisable(GL_BLEND)
        glBindVertexArray(vao)
        var drawn = 0
        val fromA = if (from != null && from.ready) f.fromWorld * from.shown else 0.0
        val toA = if (to != null && to.ready) f.toWorld * to.shown else 0.0
        // The laboratory's machines: winding up before a launch from it; on its tour once the machine has arrived in it.
        val cue = f.sinceArrival - LabTour.FIRST_S
        if (leaving && shots.from != null) { if (f.fromWorld > 0.003 && film(shots.from, trip.from, s, trip, f, tS, dt, f.fromWorld, 1.0, f.charge, w, h)) drawn++ }
        else if (fromA > 0.003) { world(from!!, s, tS, fromA.toFloat() , bright, 1.0, f.shake, f.charge, -1.0); drawn++ }
        else if (shots.to != null) { if (f.toWorld > 0.003 && film(shots.to, trip.to, s, trip, f, tS, dt, f.toWorld, f.settle, 0.0, w, h)) drawn++ }
        else if (toA > 0.003) { world(to!!, s, tS, toA.toFloat(), bright, f.settle, f.shake, 0.0, cue); drawn++ }
        if (f.tunnel > 0.003) {
            if (drawn > 0) { glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE) }
            tunnel(s, tS, f, trip, bright, w, h)
            glDisable(GL_BLEND)
            drawn++
        }
        glBindVertexArray(0)
        drawn += words(s, f, trip, w, h)
        drawn += fact(s, f, trip, w, h)
        return drawn
    }

    // ---- the filmed worlds (plan v3) ---------------------------------------------------------------

    private var reelKey = ""
    private var reelWant: Pair<List<String>, List<String>> = emptyList<String>() to emptyList()

    /** This wall's views of where the machine is going and where it stands: null = not fetched yet (or, before the launch, not needed). */
    private inner class Reel(s: SceneSnap, trip: TimeMachine.Trip, f: TimeMachine.Frame) {
        val to: Spot?
        val from: Spot?
        init {
            val key = "${trip.from}/${trip.to}/${s.x0}/${s.span}/${s.total}/${s.hero}/${cabin(s).yaw}/${cabin(s).pitch}"
            fun spot(era: Int) = Spot.of(TimeMachine.ERAS[era], s.x0, s.span, s.total, hero(s), cabin(s))
            if (cabin(s).pitch < 0) { to = null; from = null }
            else {
                fun packs(era: Int) = spot(era).let { sp -> listOf(sp.pack(TimeMachine.ERAS[era])) + Staging.creatures(TimeMachine.ERAS[era], sp.view).map(PackCatalog::creature) }
                if (key != reelKey) {
                    reelKey = key
                    val now = (packs(trip.to) + packs(trip.from)).distinct()
                    reelWant = now to (TimeMachine.ERAS.indices.flatMap(::packs).distinct() - now.toSet())
                }
                film.want(reelWant.first, reelWant.second)
                fun here(era: Int) = spot(era).takeIf { film.has(it.pack(TimeMachine.ERAS[era])) }
                to = here(trip.to)
                from = if (f.fromWorld > 0.0) here(trip.from) else null
                if (from != null) ready(from, trip.from)
                // where it is going is made ready in the flight, once what it leaves is out of sight
                if (to != null && (f.fromWorld <= 0.0 || from == null)) ready(to, trip.to)
                film.sweep()
            }
        }
        private fun ready(sp: Spot, era: Int) = film.prepare(sp.pack(TimeMachine.ERAS[era]), Staging.creatures(TimeMachine.ERAS[era], sp.view))
    }

    private fun film(sp: Spot, eraAt: Int, s: SceneSnap, trip: TimeMachine.Trip, f: TimeMachine.Frame, tS: Double, dt: Double, alpha: Double, settle: Double, charge: Double, w: Int, h: Int): Boolean {
        val era = TimeMachine.ERAS[eraAt]
        val did = TimeMachine.did(s.pace)
        val here = eraAt == trip.to && f.fromWorld <= 0.003
        val since = if (here) f.sinceArrival else 1e5 + f.s
        val shot = Staging.shot(Staging.Now(era, sp, s.seed xor trip.startMs, since, tS,
            if (here) Prowl.at(trip, s.seed, did, f.s) else null, if (here) Mystery.at(trip, did, f.s)?.let { it.first to it.second } else null,
            if (era == TimeMachine.Era.LAB && here) since - LabTour.FIRST_S else Double.NaN, charge))
        if (!film.draw(sp.pack(era), sp, shot, alpha, settle, dt, tS, w, h, if (era == TimeMachine.Era.DINOSAURS) 0xFF9FD8FF.toInt() else 0xFFFFB066.toInt()) { p -> common(p, s, tS) }) return false
        // what is in the air: fireflies, snow, sparks
        if (sp.view != "U" && Staging.outdoors(era, sp.view)) {
            val wd = skies.getOrPut(eraAt) { World.of(era) }
            if (wd.air.isNotEmpty()) {
                val hpw = w.toDouble() / h / s.span
                val sl = airs.getOrPut(eraAt) { Slice(s.x0 * hpw, s.span * hpw, s.total * hpw, 16, 16, 7L + eraAt * 1000L) }.let {
                    if (it.x0 == s.x0 * hpw && it.w == s.span * hpw) it else Slice(s.x0 * hpw, s.span * hpw, s.total * hpw, 16, 16, 7L + eraAt * 1000L).also { n -> airs[eraAt] = n } }
                for (front in listOf(false, true)) {
                    if (wd.air.none { it.front == front }) continue
                    motes.clear()
                    io.github.bogdanr.polyorama.core.timemachine.art.Air.motes(wd, s.seed, tS, sl, front, motes)
                    if (motes.n > 0) air.draw(motes, s, w, h, wd.sky.horizon, 0.0, 1.0, alpha.toFloat() * (if (era == TimeMachine.Era.ICE) shot.mood.dim.toFloat() else 1f))
                }
                glBindVertexArray(vao)
            }
        }
        return true
    }
    private val airs = HashMap<Int, Slice>()

    // ---- the painted worlds -----------------------------------------------------------------------

    /** The layer set of [era] for this wall, asked of the painter if it is not there (or the wall changed). */
    private fun want(era: Int, s: SceneSnap, w: Int, h: Int): LayerSet {
        // the laboratory has words painted in it (name plates, the numbers on its instruments)
        val lang = if (TimeMachine.ERAS[era] == TimeMachine.Era.LAB) lang(def.normalize(s.params)) else "en"
        val key = "$era|${s.x0}|${s.span}|${s.total}|$w|$h" + (if (lang == "en") "" else "|$lang")
        sets[era]?.let { if (it.key == key) return it else release(it) }
        val wd = World.of(TimeMachine.ERAS[era])
        val set = LayerSet(era, key, wd)
        glGenTextures(set.tex.size, set.tex, 0)
        // Heights per wall width on this picture: the worlds are painted in heights.
        val hpw = w.toDouble() / h / s.span
        val x0 = (s.x0 - MARGIN * s.span) * hpw
        val wide = (1 + 2 * MARGIN) * s.span * hpw
        val total = s.total * hpw
        set.slice = Slice(x0, wide, total, 16, 16, 7L + era * 1000L)
        // The puppets' parts, each at the biggest size any of its roles shows it at on this wall.
        val sizes = LinkedHashMap<io.github.bogdanr.polyorama.core.timemachine.art.Puppet, Double>()
        for (r in wd.cast) sizes[r.puppet] = maxOf(sizes[r.puppet] ?: 0.0, r.size * h / r.puppet.height)
        val sheet = if (sizes.isEmpty()) null else Sheet.fit(sizes.map { it.key to it.value.coerceAtMost(260.0) })
        set.sheet = sheet
        // Files of older builds are of no use any more.
        if (!cleaned) {
            cleaned = true
            painter.submit { try { layerDir.mkdirs(); layerDir.listFiles()?.forEach { if (!it.name.startsWith("$build-")) it.delete() } } catch (_: Exception) {} }
        }
        for ((i, l) in wd.layers.withIndex()) set.jobs += painter.submit {
            try {
                val file = layerFile(key, i)
                val t0 = System.nanoTime()
                var bmp: Bitmap? = if (file.exists()) try { android.graphics.BitmapFactory.decodeFile(file.path) } catch (e: Exception) { null } else null
                if (bmp == null) {
                    val ph = Math.round(h * l.detail).toInt().coerceAtLeast(16)
                    val pw = Math.round(wide * ph).toInt().coerceIn(16, 4096)
                    bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                    // The same place on every visit: the world's seed is its era, not the scene's start.
                    wd.paint(i, AndroidPainter(bmp, lang), Slice(x0, wide, total, pw, ph, 7L + era * 1000L))
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    if (ms > 400) SceneHost.current.log("time machine: ${wd.era.key} layer $i painted in $ms ms (${pw}x$ph)")
                    try {
                        val tmp = java.io.File(file.path + ".tmp")
                        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        tmp.renameTo(file)
                    } catch (e: Exception) { SceneHost.current.log("time machine: layer not kept: ${e.message}") }
                }
                if (Thread.currentThread().isInterrupted) bmp.recycle() else set.pending.getAndSet(i, bmp)?.recycle()
            } catch (t: Throwable) {
                SceneHost.current.caught("time machine paint", t)
            }
        }
        if (sheet != null) set.jobs += painter.submit {
            try {
                val bmp = Bitmap.createBitmap(sheet.width, sheet.height.coerceAtLeast(8), Bitmap.Config.ARGB_8888)
                val ap = AndroidPainter(bmp, lang)
                sheet.paint(wd.beasts?.on(ap) ?: ap)
                set.sheetBitmap.getAndSet(bmp)?.recycle()
            } catch (t: Throwable) {
                SceneHost.current.caught("time machine sheet", t)
            }
        }
        sets[era] = set
        return set
    }

    /**
     * One finished layer a frame becomes a texture (a full-wall upload takes a few ms); when all
     * are there the back plate is drawn, once, and the far layers' own pictures are let go.
     */
    private fun upload(set: LayerSet, s: SceneSnap, w: Int, h: Int) {
        if (set.ready) return
        val n = set.world.layers.size
        if (set.uploaded < n) {
            val i = set.uploaded
            val bmp = set.pending.getAndSet(i, null) ?: return
            glBindTexture(GL_TEXTURE_2D, set.tex[i])
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            bmp.recycle()
            set.uploaded++
            return
        }
        if (set.sheet != null && set.sheetTex == 0) {
            val bmp = set.sheetBitmap.getAndSet(null) ?: return
            set.sheetTex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            glBindTexture(GL_TEXTURE_2D, set.sheetTex)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
            glGenerateMipmap(GL_TEXTURE_2D)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            bmp.recycle()
            return
        }
        bake(set, s, w, h)
    }

    /** Draws [set]'s back plate: this wall's stretch plus [PLATE_MARGIN] at each side, at the wall's own size. */
    private fun bake(set: LayerSet, s: SceneSnap, w: Int, h: Int) {
        val t0 = System.nanoTime()
        val wd = set.world
        val sky = wd.sky
        val pw = Math.round(w * (1 + 2 * PLATE_MARGIN)).toInt()
        val ids = IntArray(2)
        glGenTextures(1, ids, 0); glGenFramebuffers(1, ids, 1)
        glBindTexture(GL_TEXTURE_2D, ids[0])
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, pw, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        glBindFramebuffer(GL_FRAMEBUFFER, ids[1])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, ids[0], 0)
        glViewport(0, 0, pw, h)
        glDisable(GL_BLEND)
        val p = plate
        glUseProgram(p)
        glUniform2f(loc(p, "u_res"), pw.toFloat(), h.toFloat())
        glUniform3f(loc(p, "u_place"), (s.x0 - PLATE_MARGIN * s.span).toFloat(), (s.span * (1 + 2 * PLATE_MARGIN)).toFloat(), s.total.toFloat())
        glUniform1f(loc(p, "u_hero"), hero(s).toFloat())
        glUniform1f(loc(p, "u_time"), 0f)
        glUniform1f(loc(p, "u_seed"), (set.era * 37 % 1000).toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, noise)
        glUniform1i(loc(p, "u_noise"), 0)
        for (i in 0 until FAR) {
            glActiveTexture(GL_TEXTURE1 + i)
            glBindTexture(GL_TEXTURE_2D, set.tex[i])
            glUniform1i(loc(p, "u_l$i"), 1 + i)
            val l = wd.layers[i]
            glUniform4f(loc(p, "u_haze[$i]"), Color.red(l.haze) / 255f, Color.green(l.haze) / 255f, Color.blue(l.haze) / 255f, l.hazeAmount.toFloat())
            glUniform2f(loc(p, "u_hazeY[$i]"), l.hazeFoot.toFloat(), l.hazeRise.toFloat())
        }
        glUniform2f(loc(p, "u_tex"), (s.x0 - MARGIN * s.span).toFloat(), (1 / (s.span * (1 + 2 * MARGIN))).toFloat())
        rgb(p, "u_skyTop", sky.top); rgb(p, "u_skyMid", sky.mid); rgb(p, "u_skyLow", sky.low); rgb(p, "u_skyHor", sky.horizonColor)
        glUniform1f(loc(p, "u_horizon"), sky.horizon.toFloat())
        glUniform3f(loc(p, "u_sun"), (hero(s) + sky.sunAt * s.total).toFloat(), sky.sunY.toFloat(), sky.sunSize.toFloat())
        rgb(p, "u_sunCol", sky.sun); rgb(p, "u_glowCol", sky.glow); rgb(p, "u_cloud", sky.cloud)
        glUniform1f(loc(p, "u_stars"), sky.stars.toFloat())
        glUniform2f(loc(p, "u_water"), sky.waterFar.toFloat(), sky.waterNear.toFloat())
        glUniform1f(loc(p, "u_strip"), s.total.toFloat())
        glBindVertexArray(vao)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glActiveTexture(GL_TEXTURE0)
        Gl.bindTarget()
        // The far layers are in the plate now: their own pictures are not needed any more.
        glDeleteTextures(FAR, set.tex, 0)
        for (i in 0 until FAR) set.tex[i] = 0
        set.plateTex = ids[0]; set.plateFbo = ids[1]
        val ms = (System.nanoTime() - t0) / 1_000_000
        if (ms > 30) SceneHost.current.log("time machine: ${wd.era.key} plate drawn in $ms ms")
    }

    /**
     * The creatures: every part of every puppet as a quad cut from the world's [Sheet], placed by
     * the puppet's pose, tinted, in one draw call per lane.
     */
    private class PuppetBatch {
        private var prog = 0
        private var vao = 0
        private var vbo = 0
        private val buf = ByteBuffer.allocateDirect(MAX * 6 * STRIDE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        private val pose = io.github.bogdanr.polyorama.core.timemachine.art.Puppet.Pose()
        private var n = 0
        private var sheet: Sheet? = null
        private var snap: SceneSnap? = null
        private var tw = 1; private var th = 1
        private var horizon = 0.0

        fun created(program: (String, String) -> Int) {
            prog = program(PVS, PFS)
            val ids = IntArray(2)
            glGenVertexArrays(1, ids, 0); glGenBuffers(1, ids, 1)
            vao = ids[0]; vbo = ids[1]
            glBindVertexArray(vao)
            glBindBuffer(GL_ARRAY_BUFFER, vbo)
            glBufferData(GL_ARRAY_BUFFER, MAX * 6 * STRIDE * 4, null, GL_STREAM_DRAW)
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 4, GL_FLOAT, false, STRIDE * 4, 0)
            glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE * 4, 16)
            glEnableVertexAttribArray(2); glVertexAttribPointer(2, 4, GL_FLOAT, false, STRIDE * 4, 32)
            glBindVertexArray(0)
        }

        fun begin(sheet: Sheet, s: SceneSnap, w: Int, h: Int, horizon: Double) {
            this.sheet = sheet; snap = s; tw = w; th = h; this.horizon = horizon
            buf.clear(); n = 0
        }

        /** One creature, seen through the view ([pan] wall widths, [zoom]) of its lane; [k] = the world's strength. */
        fun add(a: Actor, pan: Double, zoom: Double, k: Float) {
            val s = snap ?: return
            val cells = sheet?.cells?.get(a.role.puppet) ?: return
            if (a.alpha <= 0.004) return
            val hpw = tw.toDouble() / th / s.span                 // heights per wall width
            val totalH = s.total * hpw
            val cx = s.x0 + s.span / 2
            // the copy of it nearest this wall (the room is a ring)
            var x = a.x
            val mid = cx * hpw
            x += totalH * Math.round((mid - x) / totalH)
            val scale = a.role.size / a.role.puppet.height
            if (abs(x - mid) > s.span * hpw / 2 * zoom + a.role.size * 4 + 0.3) return
            val dir = a.role.dir
            a.pose(pose)
            // the light on its own colours, and the air in front of it (the sheet is premultiplied)
            val c = a.role.color; val hz = a.role.haze; val ha = a.role.hazeAmount.toFloat()
            val al = a.alpha.toFloat()
            val r = Color.red(c) / 255f * (1 - ha) * k * al; val hr = Color.red(hz) / 255f * ha * k * al
            val g = Color.green(c) / 255f * (1 - ha) * k * al; val hg = Color.green(hz) / 255f * ha * k * al
            val b = Color.blue(c) / 255f * (1 - ha) * k * al; val hb = Color.blue(hz) / 255f * ha * k * al
            val sw = sheet!!.width.toFloat(); val sh = sheet!!.height.toFloat()
            for (i in 0 until pose.n) {
                if (n >= MAX) return
                val cell = cells[pose.part[i]]
                val o = i * 6
                val m = pose.m
                // how much of this part is there; light is added to the wall (premultiplied with no cover)
                val pk = pose.k[i]
                if (pk <= 0.004f) continue
                val cover = if (a.role.puppet.parts[pose.part[i]].light) 0f else al * pk
                fun put(px: Float, py: Float) {
                    val u = (px - cell.ox) / cell.scale
                    val v = (cell.oy - py) / cell.scale
                    val wx = x + dir * (m[o] * u + m[o + 2] * v + m[o + 4]) * scale       // heights along the room
                    val wy = a.y + (m[o + 1] * u + m[o + 3] * v + m[o + 5]) * scale
                    val xs = cx + (wx / hpw - pan - cx) * zoom                                // on the wall, through the view
                    val ys = horizon + (wy - horizon) * zoom
                    buf.put(((xs - s.x0) / s.span * 2 - 1).toFloat()).put((ys * 2 - 1).toFloat())
                    buf.put((cell.x + px) / sw).put((cell.y + py) / sh)
                    buf.put(r * pk).put(g * pk).put(b * pk).put(cover)
                    buf.put(hr * pk).put(hg * pk).put(hb * pk).put(0f)
                }
                val cw = cell.w.toFloat(); val ch = cell.h.toFloat()
                put(0f, 0f); put(cw, 0f); put(0f, ch)
                put(cw, 0f); put(cw, ch); put(0f, ch)
                n++
            }
        }

        fun draw(tex: Int) {
            if (n == 0 || prog == 0) return
            buf.flip()
            glUseProgram(prog)
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, tex)
            glUniform1i(glGetUniformLocation(prog, "u_tex"), 1)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glBindVertexArray(vao)
            glBindBuffer(GL_ARRAY_BUFFER, vbo)
            glBufferSubData(GL_ARRAY_BUFFER, 0, n * 6 * STRIDE * 4, buf)
            glDrawArrays(GL_TRIANGLES, 0, n * 6)
            glBindVertexArray(0)
            glActiveTexture(GL_TEXTURE0)
        }

        private companion object {
            const val MAX = 640
            const val STRIDE = 12
            const val PVS = """#version 300 es
layout(location = 0) in vec4 a_p;   // clip x, y; sheet u, v
layout(location = 1) in vec4 a_c;   // the light (times what of it the air lets through and its strength), strength
layout(location = 2) in vec4 a_h;   // the air's colour (times how much air and its strength)
out vec2 v_uv;
out vec4 v_c;
out vec3 v_h;
void main() {
    v_uv = a_p.zw;
    v_c = a_c;
    v_h = a_h.rgb;
    gl_Position = vec4(a_p.xy, 0.0, 1.0);
}"""
            const val PFS = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
in vec2 v_uv;
in vec4 v_c;
in vec3 v_h;
out vec4 o;
void main() {
    vec4 t = texture(u_tex, v_uv);      // premultiplied
    o = vec4(t.rgb * v_c.rgb + v_h * t.a, v_c.a * t.a);
}"""
        }
    }

    /**
     * The motes of a world's air ([Air]): each a small crisp disc of light added to the wall (a
     * quad whose shader cuts the disc with a one pixel edge), all in one draw call.
     */
    private class MoteBatch {
        private var prog = 0
        private var vao = 0
        private var vbo = 0
        private val buf = ByteBuffer.allocateDirect(MAX * 6 * STRIDE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        fun created(program: (String, String) -> Int) {
            prog = program(MVS, MFS)
            val ids = IntArray(2)
            glGenVertexArrays(1, ids, 0); glGenBuffers(1, ids, 1)
            vao = ids[0]; vbo = ids[1]
            glBindVertexArray(vao)
            glBindBuffer(GL_ARRAY_BUFFER, vbo)
            glBufferData(GL_ARRAY_BUFFER, MAX * 6 * STRIDE * 4, null, GL_STREAM_DRAW)
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 4, GL_FLOAT, false, STRIDE * 4, 0)
            glEnableVertexAttribArray(1); glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE * 4, 16)
            glBindVertexArray(0)
        }

        fun draw(m: io.github.bogdanr.polyorama.core.timemachine.art.Motes, s: SceneSnap, w: Int, h: Int, horizon: Double, pan: Double, zoom: Double, k: Float) {
            if (prog == 0 || m.n == 0) return
            val hpw = w.toDouble() / h / s.span
            val cx = s.x0 + s.span / 2
            buf.clear()
            var n = 0
            for (i in 0 until minOf(m.n, MAX)) {
                val o = i * 6
                val xs = cx + (m.v[o] / hpw - pan - cx) * zoom
                val ys = horizon + (m.v[o + 1] - horizon) * zoom
                val px = ((xs - s.x0) / s.span * w).toFloat(); val py = (ys * h).toFloat()
                // never thinner than the design system's line: a point of 3 px keeps through keystone
                val r = maxOf(m.v[o + 2] * h * zoom.toFloat() / 2f, 1.5f) + 1f
                if (px < -r || px > w + r || py < -r || py > h + r) continue
                val cr = m.v[o + 3] * k; val cg = m.v[o + 4] * k; val cb = m.v[o + 5] * k
                fun put(dx: Float, dy: Float) {
                    buf.put((px + dx * r) / w * 2 - 1).put((py + dy * r) / h * 2 - 1).put(dx * r).put(dy * r)
                    buf.put(cr).put(cg).put(cb).put(r - 1f)
                }
                put(-1f, -1f); put(1f, -1f); put(-1f, 1f)
                put(1f, -1f); put(1f, 1f); put(-1f, 1f)
                n++
            }
            if (n == 0) return
            buf.flip()
            glUseProgram(prog)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE)
            glBindVertexArray(vao)
            glBindBuffer(GL_ARRAY_BUFFER, vbo)
            glBufferSubData(GL_ARRAY_BUFFER, 0, n * 6 * STRIDE * 4, buf)
            glDrawArrays(GL_TRIANGLES, 0, n * 6)
            glBindVertexArray(0)
        }

        private companion object {
            const val MAX = 320
            const val STRIDE = 8
            const val MVS = """#version 300 es
layout(location = 0) in vec4 a_p;   // clip x, y; px from the mote's middle
layout(location = 1) in vec4 a_c;   // its light, its radius in px
out vec2 v_d;
out vec4 v_c;
void main() {
    v_d = a_p.zw;
    v_c = a_c;
    gl_Position = vec4(a_p.xy, 0.0, 1.0);
}"""
            const val MFS = """#version 300 es
precision mediump float;
in vec2 v_d;
in vec4 v_c;
out vec4 o;
void main() {
    float a = clamp(v_c.a + 0.5 - length(v_d), 0.0, 1.0);
    o = vec4(v_c.rgb * a, 0.0);
}"""
        }
    }

    private fun rgb(p: Int, name: String, argb: Int) =
        glUniform3f(loc(p, name), Color.red(argb) / 255f, Color.green(argb) / 255f, Color.blue(argb) / 255f)

    private fun common(p: Int, s: SceneSnap, tS: Double) {
        glUniform2f(loc(p, "u_res"), Gl.targetW.toFloat(), Gl.targetH.toFloat())
        glUniform3f(loc(p, "u_place"), s.x0.toFloat(), s.span.toFloat(), s.total.toFloat())
        glUniform1f(loc(p, "u_hero"), hero(s).toFloat())
        glUniform1f(loc(p, "u_time"), (tS % WRAP_S).toFloat())
        glUniform1f(loc(p, "u_seed"), Math.floorMod(s.seed, 1000L).toFloat())
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, noise)
        glUniform1i(loc(p, "u_noise"), 0)
        val c = cabin(s)
        glUniform3f(loc(p, "u_wall"), c.dist.toFloat(), c.across.toFloat(), c.rise.toFloat())
        val b = c.basis()
        glUniformMatrix3fv(loc(p, "u_basis"), 1, false, FloatArray(9) { b[it].toFloat() }, 0)
    }

    /**
     * Where this picture is in the cabin: from the room when it is set up, else the pictures are
     * taken as a ring of walls around the viewer (a quarter turn apart up to four of them).
     */
    /**
     * The ceiling's and the floor's age (sky.glsl, ground.glsl: 0 dinosaurs, 1 ice, 2 egypt, 3 castle,
     * 4 home, 5 future, and since 2026-12-01 their own 6 stone age, 7 Bucharest of 1930, 8 the laboratory).
     */
    private fun skyAge(e: TimeMachine.Era): Int = when (e) {
        TimeMachine.Era.DINOSAURS -> 0
        TimeMachine.Era.ICE -> 1
        TimeMachine.Era.EGYPT -> 2
        TimeMachine.Era.CASTLE -> 3
        TimeMachine.Era.HOME -> 4
        TimeMachine.Era.FUTURE -> 5
        TimeMachine.Era.STONE -> 6
        TimeMachine.Era.INTERWAR -> 7
        TimeMachine.Era.LAB -> 8
    }

    private fun cabin(s: SceneSnap): io.github.bogdanr.polyorama.core.room.Cabin.View = s.cabin ?: run {
        // a ceiling or a floor the room has not placed: straight above or below the eye, the front ahead
        when (s.surface) {
            io.github.bogdanr.polyorama.core.room.Kind.CEILING -> return io.github.bogdanr.polyorama.core.room.Cabin.View(0.0, io.github.bogdanr.polyorama.core.room.Cabin.CEILING, 0.0, 0.0, io.github.bogdanr.polyorama.core.room.Cabin.UP)
            io.github.bogdanr.polyorama.core.room.Kind.FLOOR -> return io.github.bogdanr.polyorama.core.room.Cabin.View(0.0, io.github.bogdanr.polyorama.core.room.Cabin.FLOOR, 0.0, 0.0, io.github.bogdanr.polyorama.core.room.Cabin.DOWN)
            else -> {}
        }
        val turn = min(PI / 2, 2 * PI / maxOf(s.total, 1.0))
        val hero = hero(s)
        io.github.bogdanr.polyorama.core.room.Cabin.View((s.x0 + s.span / 2 - hero) * turn, 0.5 / kotlin.math.tan(turn / 2), 0.0, 0.0)
    }

    /** Where the machine flies along the strip: the hero picture's middle (with a sky on the ceiling the walls have no hero: the strip's middle). */
    private fun hero(s: SceneSnap): Double = if (s.hero >= 0) s.hero else s.total / 2

    private fun yaw(s: SceneSnap): Double = cabin(s).yaw

    private fun world(set: LayerSet, s: SceneSnap, tS: Double, alpha: Float, bright: Float, settle: Double, shake: Double, charge: Double, cue: Double) {
        val wd = set.world
        val sky = wd.sky
        // The view: a slow sway of the whole room, the machine's last drift as it comes to rest
        // (ahead the world still grows, at the sides it still slides by), and the cabin's shudder.
        val y = yaw(s)
        val rest = 1 - settle
        val sway = 0.010 * sin(tS * 0.11) + 0.004 * sin(tS * 0.37 + 1.0) + shake * 0.003 * sin(tS * 41.0)
        fun pan(depth: Double) = depth * (sway + sin(y) * rest * 0.10)
        fun zoom(depth: Double) = 1 + depth * rest * 0.22 * abs(cos(y))
        fun view(p: Int, name: String, depth: Double, x0: Double, wide: Double) =
            glUniform4f(loc(p, name), pan(depth).toFloat(), zoom(depth).toFloat(), x0.toFloat(), (1 / wide).toFloat())
        val grove = wd.layers[FAR]

        // the back plate and what moves on it
        var p = back
        glUseProgram(p)
        common(p, s, tS)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, set.plateTex); glUniform1i(loc(p, "u_plate"), 1)
        view(p, "u_pv", PLATE_DEPTH, s.x0 - PLATE_MARGIN * s.span, s.span * (1 + 2 * PLATE_MARGIN))
        glUniform2f(loc(p, "u_hazeY"), grove.hazeFoot.toFloat(), grove.hazeRise.toFloat())
        val m = wd.layers[FAR - 1].haze
        glUniform4f(loc(p, "u_mist"), Color.red(m) / 255f, Color.green(m) / 255f, Color.blue(m) / 255f, 0.45f)
        glUniform1f(loc(p, "u_horizon"), sky.horizon.toFloat())
        glUniform3f(loc(p, "u_sun"), (hero(s) + sky.sunAt * s.total).toFloat(), sky.sunY.toFloat(), sky.sunSize.toFloat())
        rgb(p, "u_sunCol", sky.sun)
        glUniform2f(loc(p, "u_water"), sky.waterFar.toFloat(), sky.waterNear.toFloat())
        glUniform1f(loc(p, "u_strip"), s.total.toFloat())
        glUniform1f(loc(p, "u_alpha"), alpha)
        glUniform1f(loc(p, "u_bright"), bright)
        val fw = wd.fireworks
        glUniform2f(loc(p, "u_fw"), ((fw ?: 0.0) * s.total).toFloat(), if (fw != null) 1f else 0f)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        // who is about: behind the grove first
        val actors = if (set.sheetTex != 0 && set.slice != null) Stage.actors(wd, s.seed, tS, set.slice!!, charge, cue) else emptyList()
        val k = alpha * bright
        if (actors.isNotEmpty()) {
            puppets.begin(set.sheet!!, s, Gl.targetW, Gl.targetH, sky.horizon)
            for (a in actors) if (a.role.lane != Lane.NEAR) puppets.add(a, pan(PLATE_DEPTH), zoom(PLATE_DEPTH), k)
            puppets.draw(set.sheetTex)
            glBindVertexArray(vao)
        }

        // the grove, the creatures in front of it, then what stands right in front of the room
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        p = near
        glUseProgram(p)
        common(p, s, tS)
        glUniform1f(loc(p, "u_horizon"), sky.horizon.toFloat())
        glUniform1f(loc(p, "u_alpha"), alpha)
        glUniform1f(loc(p, "u_bright"), bright)
        glUniform1i(loc(p, "u_tex"), 1)
        for (i in FAR until wd.layers.size) {
            val l = wd.layers[i]
            if (i == wd.layers.size - 1 && actors.any { it.role.lane == Lane.NEAR }) {
                val d = (wd.layers[i - 1].depth + l.depth) / 2
                puppets.begin(set.sheet!!, s, Gl.targetW, Gl.targetH, sky.horizon)
                for (a in actors) if (a.role.lane == Lane.NEAR) puppets.add(a, pan(d), zoom(d), k)
                puppets.draw(set.sheetTex)
                glBindVertexArray(vao)
                glUseProgram(p)
            }
            if (i == wd.layers.size - 1) {
                // what is in the air between the grove and the foreground: sparks, fireflies, far snow
                motes(set, s, tS, false, k, ::pan, ::zoom)
                glBindVertexArray(vao); glUseProgram(p)
                glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            }
            glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, set.tex[i])
            glUniform2f(loc(p, "u_wind"), l.wind.toFloat(), l.windFoot.toFloat())
            view(p, "u_v", l.depth, s.x0 - MARGIN * s.span, s.span * (1 + 2 * MARGIN))
            glUniform4f(loc(p, "u_haze"), Color.red(l.haze) / 255f, Color.green(l.haze) / 255f, Color.blue(l.haze) / 255f, l.hazeAmount.toFloat())
            glUniform2f(loc(p, "u_hazeY"), l.hazeFoot.toFloat(), l.hazeRise.toFloat())
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
        // and what is nearest the room, in front of everything painted
        motes(set, s, tS, true, k, ::pan, ::zoom)
        glBindVertexArray(vao)
        glDisable(GL_BLEND)
        glActiveTexture(GL_TEXTURE0)
    }

    /** The world's air ([Air]): the motes of the back or the [front], through the view of their own depth. */
    private fun motes(set: LayerSet, s: SceneSnap, tS: Double, front: Boolean, k: Float, pan: (Double) -> Double, zoom: (Double) -> Double) {
        val wd = set.world
        val sl = set.slice ?: return
        if (wd.air.none { it.front == front }) return
        motes.clear()
        io.github.bogdanr.polyorama.core.timemachine.art.Air.motes(wd, s.seed, tS, sl, front, motes)
        if (motes.n == 0) return
        val d = wd.air.first { it.front == front }.depth
        air.draw(motes, s, Gl.targetW, Gl.targetH, wd.sky.horizon, pan(d), zoom(d), k)
    }

    private fun tunnel(s: SceneSnap, tS: Double, f: TimeMachine.Frame, trip: TimeMachine.Trip, bright: Float, w: Int, h: Int) {
        // The light: hot = the brightest lines, warm = the body of the strands, deep = the dark between.
        // Amber on violet towards the past, cyan on magenta towards the future.
        val past = trip.dir < 0
        val hot = if (past) floatArrayOf(1.0f, 0.90f, 0.68f) else floatArrayOf(0.78f, 0.95f, 1.0f)
        val warm = if (past) floatArrayOf(1.0f, 0.42f, 0.06f) else floatArrayOf(0.05f, 0.55f, 1.0f)
        val power = (f.tunnel * bright).toFloat()
        val p = glow
        glUseProgram(p)
        common(p, s, tS)
        // In depth colours (TimeTunnel.CHROMA): the light at the end of the tunnel is the farthest thing,
        // blue (a little cyan in its heart), the ember behind too, and the tube between nearly black.
        glUniform3f(loc(p, "u_hot"), 0.20f, 0.50f, 1.0f)
        glUniform3f(loc(p, "u_warm"), 0.10f, 0.25f, 1.0f)
        glUniform3f(loc(p, "u_deep"), 0.0f, 0.03f, 0.16f)
        glUniform1f(loc(p, "u_power"), power)
        glUniform1f(loc(p, "u_core"), f.core.toFloat())
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        // no light above what ChromaDepth glasses take without copies (the room's, Settings, Room)
        val most = io.github.bogdanr.polyorama.core.stereo.Chroma.light(SceneHost.current::setting)
        tunnel.draw(f, tS, trip.dir, cabin(s), s.span, w, h, hot, warm, power, gates(s, trip, f, w, h),
            light = floatArrayOf(most.red, most.green, most.blue))
        glBindVertexArray(vao)
    }

    /**
     * A projector on the ceiling or the floor (SurfaceScenes): the tunnel goes on overhead and
     * underfoot in the room's perspective, and a world is its sky (`sky.glsl`) or its ground
     * (`ground.glsl`), drawn per pixel: nothing to paint, so it is there at once. No words: they
     * belong on the walls, where everyone looks.
     */
    private val skies = HashMap<Int, World>()

    private fun overhead(s: SceneSnap, tS: Double, f: TimeMachine.Frame, trip: TimeMachine.Trip, bright: Float, w: Int, h: Int, shots: Reel, dt: Double): Int {
        if (sky == 0 || ground == 0) return 0
        val up = cabin(s).pitch > 0
        for (set in sets.values) release(set)
        sets.clear()
        glDisable(GL_DEPTH_TEST)
        glDisable(GL_BLEND)
        glBindVertexArray(vao)
        var drawn = 0
        val (era, a) = if (f.fromWorld > 0.003) trip.from to f.fromWorld else trip.to to f.toWorld
        val sp = if (f.fromWorld > 0.003) shots.from else shots.to
        if (a > 0.003 && up && sp != null) {
            if (film(sp, era, s, trip, f, tS, dt, a, if (f.fromWorld > 0.003) 1.0 else f.settle, f.charge, w, h)) drawn++
            glBindVertexArray(vao)
        } else if (a > 0.003) {
            val sk = skies.getOrPut(era) { World.of(TimeMachine.ERAS[era]) }.sky
            val p = if (up) sky else ground
            glUseProgram(p)
            common(p, s, tS)
            rgb(p, "u_skyTop", sk.top); rgb(p, "u_skyMid", sk.mid); rgb(p, "u_skyLow", sk.low)
            rgb(p, "u_glowCol", sk.glow); rgb(p, "u_sunCol", sk.sun); rgb(p, "u_cloud", sk.cloud)
            // The sun as the walls show it: [Sky.sunAt] of the way round the room from ahead, low over the horizon.
            val az = sk.sunAt * 2 * PI
            val el = kotlin.math.atan((sk.sunY - sk.horizon) * Design.H / Design.W / 0.7)
            glUniform3f(loc(p, "u_sunDir"), (sin(az) * cos(el)).toFloat(), sin(el).toFloat(), (cos(az) * cos(el)).toFloat())
            glUniform1f(loc(p, "u_stars"), sk.stars.toFloat())
            glUniform1f(loc(p, "u_era"), skyAge(TimeMachine.ERAS[era]).toFloat())
            glUniform1f(loc(p, "u_alpha"), a.toFloat())
            glUniform1f(loc(p, "u_bright"), bright)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            drawn++
        }
        if (f.tunnel > 0.003) {
            if (drawn > 0) { glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE) }
            tunnel(s, tS, f, trip, bright, w, h)
            glDisable(GL_BLEND)
            drawn++
        }
        glBindVertexArray(0)
        return drawn
    }

    /** The moments of the flight at which the counter passes a round number of years: trip key -> (years ago, seconds from the launch). */
    private var milestoneKey = ""
    private var milestones: List<Pair<Long, Double>> = emptyList()

    /**
     * The milestones of the flight as gates in the tunnel: each round number of years the counter
     * passes is written on a ring that reaches the room at the very moment the counter shows it.
     */
    private fun gates(s: SceneSnap, trip: TimeMachine.Trip, f: TimeMachine.Frame, w: Int, h: Int): List<TimeTunnel.Gate> {
        val key = "${trip.startMs}/${trip.from}/${trip.to}/${trip.flightS}"
        val year = nowYear()
        if (key != milestoneKey) {
            milestoneKey = key
            val a0 = TimeMachine.ERAS[trip.from].ago(year).toDouble(); val a1 = TimeMachine.ERAS[trip.to].ago(year).toDouble()
            // the long journey (minutes long): the years it passes on its way, and the round ones far back
            val marks = if (trip.long) io.github.bogdanr.polyorama.core.timemachine.TimeMachineScript.WAYPOINTS.map { (year - it.year).toLong() } + MILESTONES.filter { it >= 100_000L }
                else MILESTONES.flatMap { listOf(it, -it) }
            milestones = marks.filter { m -> m > minOf(a0, a1) * 1.0 && m < maxOf(a0, a1) && kotlin.math.abs(m - a0) > 20 && kotlin.math.abs(m - a1) > kotlin.math.abs(a1) * 0.02 }.mapNotNull { m ->
                // when does the counter show m? (it runs one way: halve the flight until found)
                var lo = 0.0; var hi = trip.flightS
                val rising = a1 > a0
                repeat(28) {
                    val mid = (lo + hi) / 2
                    val v = TimeMachine.at(trip, trip.launchS + mid, year).ago
                    if ((v < m) == rising) lo = mid else hi = mid
                }
                if (lo < 1.2 || lo > trip.flightS - 1.0) null else m to lo
            }.sortedBy { it.second }.let { all ->
                // not more than one a second: the nearest in time to its neighbour gives way
                val keep = ArrayList<Pair<Long, Double>>()
                for (g in all) if (keep.isEmpty() || g.second - keep.last().second > 1.1) keep += g
                keep
            }
        }
        if (milestones.isEmpty()) return emptyList()
        val u = f.s - trip.launchS
        val here = TimeMachine.travel(u, trip.flightS, trip.flying, trip.long)
        val out = ArrayList<TimeTunnel.Gate>()
        // The rings carry no years any more (owner 2026-11-27: words on one picture per wall only; a
        // sign straight ahead would sit across the two front pictures): the counter shows the year as
        // each ring reaches the room.
        for ((_, at) in milestones) {
            val z = (TimeMachine.travel(at, trip.flightS, trip.flying, trip.long) - here).toFloat()
            if (z < -12f || z > 36f) continue
            out += TimeTunnel.Gate(0, 1f, z)
        }
        return out
    }

    // ---- the words --------------------------------------------------------------------------------

    /** The scene's language: its own `lang` setting, else the wall's. And the app's words in it. */
    private fun lang(p: List<Int>): String = def.option(p, "lang").takeIf { it != "auto" } ?: sceneLang(ctx)
    private val localized = HashMap<String, Context>()
    private fun words(lang: String): Context = localized.getOrPut(lang) {
        if (lang == sceneLang(ctx)) ctx else ctx.createConfigurationContext(android.content.res.Configuration(ctx.resources.configuration).apply { setLocale(java.util.Locale(lang)) })
    }

    private fun eraName(era: Int, lang: String) = words(lang).getString(when (TimeMachine.ERAS[era]) {
        TimeMachine.Era.DINOSAURS -> R.string.tm_era_dinosaurs
        TimeMachine.Era.ICE -> R.string.tm_era_ice
        TimeMachine.Era.STONE -> R.string.tm_era_stone
        TimeMachine.Era.EGYPT -> R.string.tm_era_egypt
        TimeMachine.Era.CASTLE -> R.string.tm_era_castle
        TimeMachine.Era.INTERWAR -> R.string.tm_era_interwar
        TimeMachine.Era.HOME -> R.string.tm_era_home
        TimeMachine.Era.FUTURE -> R.string.tm_era_future
        TimeMachine.Era.LAB -> R.string.tm_era_lab
    })

    private fun words(s: SceneSnap, f: TimeMachine.Frame, trip: TimeMachine.Trip, w: Int, h: Int): Int {
        // One picture per wall has words ([Cabin.View.words]), the others only the worlds.
        if (!cabin(s).words) return 0
        val k = h / Design.H
        val cx = w / 2f
        val lang = lang(def.normalize(s.params))
        var n = 0
        val toAgo = TimeMachine.ERAS[trip.to].ago(nowYear()).toLong()
        // Before the launch: where to. After the arrival: where we are. The same two lines.
        val head = maxOf(f.card, f.title).toFloat()
        if (head > 0.01f) {
            val y0 = (if (f.card > 0) 150f else 300f) * k
            words.draw(eraName(trip.to, lang), cx, y0, Math.round(Design.TITLE * 1.5f * k), false, head, w, h)
            words.draw(TimeWords.fromNow(toAgo, lang), cx, y0 + 64f * k, Math.round(Design.LABEL * k), false, head * 0.85f, w, h)
            n += 2
        }
        // The countdown: each numeral arrives big and settles, then goes as the next comes.
        if (f.count > 0) {
            val ph = f.countPhase.toFloat()
            val grow = 1f + 0.35f * (1f - ph) * (1f - ph)
            val a = minOf(1f, ph * 8f) * (1f - ph * ph * ph)
            words.draw(f.count.toString(), cx, 590f * k, Math.round(280f * k * grow), true, a, w, h, NEAR_RED)
            n++
        }
        // In flight: the years, in fixed cells like a counter's wheels, so the number does not jitter.
        if (f.counter > 0.01) {
            val a = f.counter.toFloat()
            val text = TimeWords.grouped(TimeWords.counterValue(f.ago), lang)
            val size = Design.CLOCK_IDLE * 0.8f * k
            var total = 0f
            for (c in text) total += size * (if (c.isDigit()) DIGIT_CELL else GAP_CELL)
            var x = cx - total / 2
            for (c in text) {
                val cell = size * (if (c.isDigit()) DIGIT_CELL else GAP_CELL)
                if (c.isDigit() || c == ',') words.draw(c.toString(), x + cell / 2, 600f * k, Math.round(size), true, a, w, h, NEAR_RED)
                x += cell
            }
            val cap = if (f.ago >= 0.5) R.string.tm_years_past else if (f.ago <= -0.5) R.string.tm_years_future else 0
            if (cap != 0) words.draw(words(lang).getString(cap), cx, 655f * k, Math.round(Design.LABEL * k), false, a * 0.8f, w, h, NEAR_ORANGE)
            n += 2
        }
        return n
    }

    /**
     * What the world teaches (owner 2026-11-27: "Pe peretele principal trebuie să ne învețe ceva"):
     * the fact that is up ([TimeMachineFacts]), on the picture ahead only, high on the wall over the
     * sky where the world is calm, in big plain letters with a soft dark halo so they read over any
     * picture. It comes and goes slowly.
     */
    private fun fact(s: SceneSnap, f: TimeMachine.Frame, trip: TimeMachine.Trip, w: Int, h: Int): Int {
        if (f.toWorld < 0.99 || f.title > 0.01) return 0
        val prm = def.normalize(s.params)
        val lang = lang(prm)
        val shown = TimeMachineFacts.at(trip, s.seed, lang, f.s) ?: return 0
        // among the dinosaurs nothing is written over the forest: there the narrator only says it
        if (!shown.fact.card || TimeMachine.ERAS[trip.to] == TimeMachine.Era.DINOSAURS) return 0
        if (shown.station >= 0) {
            // a step of the laboratory's tour: on the picture its bench stands in (once in the room, so one picture has it)
            if (!holds(s, LabTour.place(shown.station, s.total))) return 0
        } else if (!cabin(s).words || !TimeMachine.ahead(s.cabin, s.x0, s.span, s.total, s.hero)) return 0
        val t = f.s - shown.atS
        val a = (minOf(t / 1.2, (shown.lenS - t) / 1.6)).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }.toFloat()
        if (a <= 0.004f) return 0
        val header = if (shown.station >= 0) LabTour.STATIONS[shown.station].title(lang) else words(lang).getString(R.string.tm_did_you_know)
        card.draw(header, shown.fact.text(lang), w, h, a, (0.4 + 0.6 * a).toFloat())
        return 1
    }

    /** Is the landmark [at] (0..1 round the room, as a world places its sights) in this picture? */
    private fun holds(s: SceneSnap, at: Double): Boolean = TimeMachine.holds(s.x0, s.span, s.total, at)

    /**
     * A fact's card: a small amber heading and the words in two to four lines, drawn once into a
     * texture (white letters with a dark halo, premultiplied) and shown over the world.
     */
    private class Card {
        private var prog = 0
        private var vao = 0
        private var tex = 0
        private var key = ""
        private var tw = 0; private var th = 0

        fun created(program: (String, String) -> Int) {
            prog = program(CVS, CFS)
            vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
            tex = 0; key = ""
        }

        private fun make(header: String, text: String, w: Int, h: Int) {
            val k = h / Design.H
            val size = 44f * k
            val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL); textSize = size; color = Color.WHITE }
            val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textSize = size * 0.62f; color = 0xFFFFC46B.toInt(); letterSpacing = 0.12f }
            val maxW = w * 0.80f
            // words into lines no wider than four fifths of the picture
            val lines = ArrayList<String>()
            var line = ""
            for (word in text.split(' ')) {
                val tryLine = if (line.isEmpty()) word else "$line $word"
                if (body.measureText(tryLine) > maxW && line.isNotEmpty()) { lines += line; line = word } else line = tryLine
            }
            if (line.isNotEmpty()) lines += line
            val lh = size * 1.32f
            val pad = size * 0.9f
            val bw = Math.min(w, (lines.maxOf { body.measureText(it) }.coerceAtLeast(head.measureText(header)) + 2 * pad).toInt())
            val bh = (pad * 2 + head.textSize * 1.6f + lines.size * lh).toInt()
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            // the halo: the letters drawn thick, blurred and dark, under the letters themselves
            val halo = Paint(body).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = size * 0.30f; maskFilter = android.graphics.BlurMaskFilter(size * 0.45f, android.graphics.BlurMaskFilter.Blur.NORMAL); alpha = 200 }
            val haloHead = Paint(head).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = size * 0.22f; maskFilter = android.graphics.BlurMaskFilter(size * 0.35f, android.graphics.BlurMaskFilter.Blur.NORMAL); alpha = 200 }
            var y = pad + head.textSize
            c.drawText(header, (bw - head.measureText(header)) / 2, y, haloHead)
            c.drawText(header, (bw - head.measureText(header)) / 2, y, head)
            y += head.textSize * 0.6f + lh * 0.85f
            for (l in lines) {
                val x = (bw - body.measureText(l)) / 2
                c.drawText(l, x, y, halo); c.drawText(l, x, y, halo)
                c.drawText(l, x, y, body)
                y += lh
            }
            if (tex == 0) tex = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            glBindTexture(GL_TEXTURE_2D, tex)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            bmp.recycle()
            tw = bw; th = bh
        }

        /** [text] under [header], centred, its top a little below the top of the picture; [alpha] its strength, [rise] 0..1 as it comes in. */
        fun draw(header: String, text: String, w: Int, h: Int, alpha: Float, rise: Float) {
            if (prog == 0) return
            val k = "$w|$h|$header|$text"
            if (k != key) { make(header, text, w, h); key = k }
            val top = h * 0.07f + (1 - rise) * h * 0.015f
            glUseProgram(prog)
            glUniform2f(glGetUniformLocation(prog, "u_res"), w.toFloat(), h.toFloat())
            glUniform4f(glGetUniformLocation(prog, "u_rect"), (w - tw) / 2f, top, tw.toFloat(), th.toFloat())
            glUniform1f(glGetUniformLocation(prog, "u_alpha"), alpha)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, tex)
            glUniform1i(glGetUniformLocation(prog, "u_tex"), 0)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glBindVertexArray(vao)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            glBindVertexArray(0)
            glDisable(GL_BLEND)
        }

        private companion object {
            const val CVS = """#version 300 es
uniform vec2 u_res;
uniform vec4 u_rect;
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    vec2 p = u_rect.xy + c * u_rect.zw;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""
            const val CFS = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform float u_alpha;
in vec2 v_uv;
out vec4 o;
void main() {
    o = texture(u_tex, v_uv) * u_alpha;
}"""
        }
    }

    /**
     * Words with a strength (they fade in and out over the picture): each string drawn once at its
     * pixel size and kept as a texture, like [io.github.bogdanr.polyorama.agent.scene.gfx2d.TextPainter],
     * which has no alpha. Light type for words, thin for the big numerals.
     */
    private class Words {
        private class Entry(val tex: Int, val w: Int, val h: Int, val ascent: Int, var used: Long)
        private val cache = HashMap<String, Entry>()
        private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); color = Color.WHITE }
        private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL); color = Color.WHITE }
        private var prog = 0
        private var vao = 0
        private var uRes = 0; private var uRect = 0; private var uAlpha = 0; private var uCol = 0
        private var tick = 0L

        fun created(program: (String, String) -> Int) {
            cache.clear()
            prog = program(WVS, WFS)
            uRes = glGetUniformLocation(prog, "u_res"); uRect = glGetUniformLocation(prog, "u_rect"); uAlpha = glGetUniformLocation(prog, "u_alpha"); uCol = glGetUniformLocation(prog, "u_col")
            vao = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]
        }

        /** [text] centred on [cx] with its baseline at [y] (target px, y down), [sizePx] high letters. */
        /** [color] = the letters' colour (ARGB; white by default). */
        fun draw(text: String, cx: Float, y: Float, sizePx: Int, numeral: Boolean, alpha: Float, tw: Int, th: Int, color: Int = -1) {
            if (prog == 0 || text.isBlank() || sizePx < 6 || alpha <= 0.004f) return
            // Sizes in steps, so a growing numeral makes a handful of textures, not one a frame.
            val size = if (sizePx > 120) (sizePx + 4) / 8 * 8 else sizePx
            val e = entry(text, size, numeral) ?: return
            e.used = ++tick
            val k = sizePx.toFloat() / size
            val ww = e.w * k; val hh = e.h * k
            glUseProgram(prog)
            glUniform2f(uRes, tw.toFloat(), th.toFloat())
            glUniform4f(uRect, cx - ww / 2, y - e.ascent * k, ww, hh)
            glUniform1f(uAlpha, alpha.coerceIn(0f, 1f))
            glUniform3f(uCol, Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, e.tex)
            glEnable(GL_BLEND)
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glBindVertexArray(vao)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            glBindVertexArray(0)
            glDisable(GL_BLEND)
        }

        /** [text] in the thin numerals at [size] px as a texture: its name, width and height. */
        fun texture(text: String, size: Int): IntArray? = entry(text, size, false)?.let { it.used = ++tick; intArrayOf(it.tex, it.w, it.h) }

        private fun entry(text: String, size: Int, numeral: Boolean): Entry? {
            val key = "$size|$numeral|$text"
            cache[key]?.let { return it }
            val paint = if (numeral) thin else light
            paint.textSize = size.toFloat()
            val fm = paint.fontMetricsInt
            val w = Math.ceil(paint.measureText(text).toDouble()).toInt() + 2
            val h = fm.descent - fm.ascent + 2
            if (w <= 2 || w > 2048 || h > 1024) return null
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
            Canvas(bmp).drawText(text, 1f, (1 - fm.ascent).toFloat(), paint)
            val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
            glBindTexture(GL_TEXTURE_2D, id)
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
            glPixelStorei(GL_UNPACK_ALIGNMENT, 4)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            bmp.recycle()
            if (cache.size >= KEEP) cache.entries.minByOrNull { it.value.used }?.let { old ->
                glDeleteTextures(1, intArrayOf(old.value.tex), 0); cache.remove(old.key)
            }
            return Entry(id, w, h, 1 - fm.ascent, tick).also { cache[key] = it }
        }

        private companion object {
            const val KEEP = 48
            const val WVS = """#version 300 es
uniform vec2 u_res;
uniform vec4 u_rect;
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    vec2 p = u_rect.xy + c * u_rect.zw;
    gl_Position = vec4(p.x / u_res.x * 2.0 - 1.0, 1.0 - p.y / u_res.y * 2.0, 0.0, 1.0);
}"""
            const val WFS = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
uniform float u_alpha;
uniform vec3 u_col;
in vec2 v_uv;
out vec4 o;
void main() {
    float a = texture(u_tex, v_uv).a * u_alpha;
    o = vec4(u_col * a, a);
}"""
        }
    }

    private companion object {
        /**
         * The counter's colour: the nearest of all through ChromaDepth glasses, and red light alone
         * (a letter with some green or blue in it is seen two or three times, side by side; owner
         * 2026-11-28: the text was "extremely tiring to read"). Its caption is the same red.
         */
        const val NEAR_RED = 0xFFFF0000.toInt()
        const val NEAR_ORANGE = NEAR_RED
        /** How far each layer's picture reaches beyond its wall, in wall widths: room for the view to move. */
        const val MARGIN = 0.14
        /** Layers 0 until this are far: drawn once into the back plate. The two after it are drawn every frame. */
        const val FAR = 3
        /** The plate's own margin (it moves little: [PLATE_DEPTH]) and how near it counts as. */
        const val PLATE_MARGIN = 0.03
        const val PLATE_DEPTH = 0.12
        /** A world that was painted late fades in over this long. */
        const val FADE_IN_S = 1.2
        /** Show time wraps on the GPU (float precision): 6 h. */
        const val WRAP_S = 21600.0
        /** A counter wheel's width, and a separator's, in letter sizes. */
        /** Round numbers of years the counter may pass on a flight (each way from today). */
        val MILESTONES = listOf(100L, 500L, 1_000L, 2_000L, 5_000L, 10_000L, 100_000L, 1_000_000L, 10_000_000L, 50_000_000L)
        const val DIGIT_CELL = 0.56f
        const val GAP_CELL = 0.26f
        const val VS = """#version 300 es
out vec2 v_uv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    v_uv = c;
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}"""
    }
}
