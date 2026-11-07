package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.entity.AvatarGeometry
import io.github.bogdanr.polyorama.core.entity.AvatarLook
import io.github.bogdanr.polyorama.core.entity.Tentacles
import io.github.bogdanr.polyorama.core.entity.EntityAvatar
import io.github.bogdanr.polyorama.core.entity.EntityMotion
import io.github.bogdanr.polyorama.core.entity.EntityState
import io.github.bogdanr.polyorama.core.entity.Gaze
import io.github.bogdanr.polyorama.core.entity.RigLook
import io.github.bogdanr.polyorama.core.entity.Spring
import io.github.bogdanr.polyorama.core.entity.VisitorLook
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The drawn gods' directors (plan entity-v1, E5b): a scripted conversation through [EntityMotion],
 * [Gaze] and each [AvatarLook], checked for jumps; with `ENTITY_CLIP=<dir>` it also writes the
 * frames (`<dir>/<avatar>.json`) the host look-dev harness renders.
 */
class EntityLookTest {
    /** 30 fps of a conversation: summon, someone on the left speaks, it thinks, a tool, it answers, it is dismissed. */
    private fun session(look: AvatarLook, each: (Double, EntityMotion.Pose, Gaze, FloatArray) -> Unit) {
        val m = EntityMotion(); val g = Gaze(3); val out = FloatArray(look.names.size)
        val rnd = Random(5)
        m.timing(look.summonS, look.dismissS, look.ritual)
        val dt = 1.0 / 30
        var t = 0.0
        var syl = -1.0; var amp = 0.0; var next = 0.0
        val listenAt = look.summonS + 0.6; val thinkAt = listenAt + 2.6; val toolAt = thinkAt + 1.6
        val speakAt = toolAt + 1.0; val quietAt = speakAt + 6.5; val dismissAt = quietAt + 1.5; val end = dismissAt + look.dismissS + 0.6
        m.set(EntityState.SUMMON, 0.0)
        while (t < end) {
            if (t >= thinkAt && m.state == EntityState.LISTEN && t < speakAt) m.set(EntityState.THINK, t)
            if (t >= toolAt && t < toolAt + dt) m.tool(t)
            if (t >= speakAt && t < quietAt && m.state != EntityState.SPEAK) m.set(EntityState.SPEAK, t)
            if (t >= quietAt && t < dismissAt && m.state == EntityState.SPEAK) m.set(EntityState.LISTEN, t)
            if (t >= dismissAt && m.state != EntityState.DISMISS && m.state != EntityState.HIDDEN) m.set(EntityState.DISMISS, t)
            // a voice: syllables at about 5 a second
            val talking = (t in listenAt..(thinkAt - 0.3)) || (t in speakAt..quietAt)
            if (talking && t >= next) { syl = t; amp = rnd.nextDouble(0.55, 1.0); next = t + rnd.nextDouble(0.16, 0.26); if (m.state == EntityState.SPEAK) m.syllable() }
            val u = t - syl
            val lv = if (talking) amp * (1 - exp(-u / 0.02)) * exp(-u / 0.13) else 0.0
            if (t in listenAt..thinkAt) m.hear(lv, -Math.PI / 2 + 0.4, t)
            if (m.state == EntityState.SPEAK) m.voice(lv, t)
            val p = m.step(t)
            // a person stands left, then walks toward the middle while it answers
            val hx = if (t < speakAt) -0.9 else -0.9 + 1.1 * ((t - speakAt) / 5.0).coerceAtMost(1.0)
            val seen = t > listenAt - 0.4
            g.step(t, dt, if (seen) hx else null, if (seen) 0.15 else null, Gaze.DIST_M, Double.NaN)
            look.step(p, g, t, dt, out)
            each(t, p, g, out)
            t += dt
        }
    }

    private fun check(look: AvatarLook) {
        var prev: FloatArray? = null
        // phases and positions (px) move by design; everything 0..1 must ease
        val skip = setOf("uT", "uRing", "uWave", "uTool", "uCombT", "uBX", "uBY", "uA", "uBh")
        val worst = HashMap<String, Float>()
        session(look) { _, _, _, out ->
            for (v in out) assertTrue(v.isFinite(), "${look.avatar}: a value is not finite")
            prev?.let { pv -> for (i in out.indices) if (look.names[i] !in skip) worst.merge(look.names[i], abs(out[i] - pv[i]), ::maxOf) }
            prev = out.copyOf()
        }
        // nothing changes in a single frame (Design: no hard cuts), except the voice's own fast attack
        for ((k, v) in worst) if (k != "uLevel" && k != "uGazeX" && k != "uGazeY") assertTrue(v < 0.2f, "${look.avatar}: $k jumps $v in one frame")
    }

    @Test fun watcherHasNoJumps() = check(AvatarLook.of(EntityAvatar.RED_EYE)!!)

    @Test fun deepOneHasNoJumpsAndStaysOnTheWall() {
        val look = AvatarLook.of(EntityAvatar.ABYSS)!!
        check(look)
        val n = look.names
        var topMin = Double.MAX_VALUE; var tipMax = -Double.MAX_VALUE
        session(look) { _, p, _, o ->
            if (p.state != EntityState.LISTEN && p.state != EntityState.SPEAK && p.state != EntityState.THINK) return@session
            val by = o[n.indexOf("uBY")].toDouble(); val b = o[n.indexOf("uBh")].toDouble()
            topMin = minOf(topMin, by - b)
            val g = look.geometry!!
            for (l in listOf(g.back, g.front)) for (k in 0 until l.ribbonN) tipMax = maxOf(tipMax, l.ribbon[k * AvatarGeometry.RIBBON + 1].toDouble())
        }
        // the stage centre is 320 px down the wall: the whole creature between the margin and the caption
        assertTrue(topMin > -320 + 48, "the bell stays inside the safe margin: ${topMin + 320}")
        assertTrue(tipMax < 720 - 320 - 90, "the tentacles stay above the caption: ${tipMax + 320}")
    }

    @Test fun tentaclesStayWholeAndFinite() {
        val c = Tentacles(4, 24, 3)
        c.setLengths(DoubleArray(4) { 300.0 })
        val ax = DoubleArray(4) { it * 40.0 }; val ay = DoubleArray(4)
        var t = 0.0
        repeat(30 * 600) {   // ten minutes at 30 fps, the anchors swimming about
            t += 1.0 / 30
            for (i in 0 until 4) { ax[i] = i * 40.0 + 120 * kotlin.math.sin(t * 0.9); ay[i] = 80 * kotlin.math.sin(t * 1.7) }
            c.step(1.0 / 30, ax, ay, 0.0, 1.0, 1.0)
        }
        assertTrue(c.finite(), "finite")
        assertTrue(c.worstStretch() < 1.08, "never stretched: ${c.worstStretch()}")
    }

    @Test fun watcherRitualOrder() {
        val look = AvatarLook.of(EntityAvatar.RED_EYE)!!
        val n = look.names
        var rimAt = -1.0; var glyphAt = -1.0; var openAt = -1.0; var coreAt = -1.0; var maxOpen = 0f
        session(look) { t, p, _, o ->
            if (p.state != EntityState.SUMMON) return@session
            if (rimAt < 0 && o[n.indexOf("uRim")] > 0.5f) rimAt = t
            if (glyphAt < 0 && o[n.indexOf("uGlyphs")] > 0.5f) glyphAt = t
            if (openAt < 0 && o[n.indexOf("uOpen")] > 0.5f) openAt = t
            if (coreAt < 0 && o[n.indexOf("uCore")] > 0.5f) coreAt = t
            maxOpen = maxOf(maxOpen, o[n.indexOf("uOpen")])
        }
        assertTrue(rimAt in 0.0..glyphAt && glyphAt < openAt && openAt < coreAt, "rim $rimAt, glyphs $glyphAt, iris $openAt, core $coreAt")
        assertTrue(maxOpen > 0.85f, "the iris overshoots: $maxOpen")
    }

    @Test fun gazeSaccadesThenHolds() {
        val g = Gaze(1)
        var t = 0.0; val dt = 1.0 / 60
        repeat(60) { g.step(t, dt, -1.0, 0.0, 2.5, Double.NaN); t += dt }
        assertTrue(g.x < -0.19, "turned to the person on the left: ${g.x}")
        val before = g.x
        repeat(6) { g.step(t, dt, 1.0, 0.0, 2.5, Double.NaN); t += dt }   // they jump right: 100 ms
        assertTrue(g.x - before > 0.3, "a saccade is fast: ${g.x - before}")
        repeat(60) { g.step(t, dt, 1.0, 0.0, 2.5, Double.NaN); t += dt }
        assertTrue(abs(g.x - Gaze.MAX) < 0.01 && g.held > 0.9, "and holds: ${g.x} ${g.held}")
    }

    @Test fun springOvershootsAndSettles() {
        val s = Spring(11.0, 0.5); var peak = 0.0
        repeat(120) { peak = maxOf(peak, s.step(1.0, 1.0 / 60)) }
        assertTrue(peak in 1.05..1.3, "overshoot $peak"); assertEquals(1.0, s.x, 0.01)
    }

    /** Model packs for the look-dev dump and the Firefly test (not in git): `ENTITY_PACKS=<dir>`. */
    private fun packs(name: String): ByteArray? = System.getenv("ENTITY_PACKS")?.let { File(it, "$name.pack") }?.takeIf { it.isFile }?.readBytes()

    @Test fun fireflyHasNoJumpsAndStaysWhole() {
        val look = AvatarLook.of(EntityAvatar.ABYSS, ::packs) ?: return
        if (look.shader.isNotEmpty()) return   // no pack here: the procedural Deep One, tested above
        check(look)
        var minX = 1e9; var maxX = -1e9; var minY = 1e9; var maxY = -1e9
        session(look) { _, p, _, _ ->
            if (p.state != EntityState.LISTEN && p.state != EntityState.SPEAK && p.state != EntityState.THINK) return@session
            val m = look.geometry!!.mesh
            for (v in 0 until m.vertN) {
                val x = m.verts[v * AvatarGeometry.MESH].toDouble(); val y = m.verts[v * AvatarGeometry.MESH + 1].toDouble()
                minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y)
            }
        }
        // whole on the wall (centre at 640, 330): inside the 48 px margin, above the caption
        assertTrue(minX > -640 + 48 && maxX < 640 - 48, "across the wall: $minX..$maxX")
        assertTrue(minY > -330 + 48 && maxY < 720 - 330 - 90, "up and down: $minY..$maxY")
    }

    /** A model god (pack v2) through the session: no jumps, finite bones, whole on the wall while awake. */
    private fun checkModelGod(a: EntityAvatar): RigLook? {
        val look = AvatarLook.of(a, ::packs) as? RigLook ?: return null
        check(look)
        val xy = FloatArray(look.model.vertices * 2)
        var minX = 1e9; var maxX = -1e9; var minY = 1e9; var maxY = -1e9
        session(look) { _, p, _, _ ->
            val sk = look.geometry.skin
            for (i in 0 until sk.boneN * 12) assertTrue(sk.palette[i].isFinite(), "$a: a bone is not finite")
            if (p.state != EntityState.LISTEN && p.state != EntityState.SPEAK && p.state != EntityState.THINK) return@session
            look.projected(xy)
            for (v in 0 until look.model.vertices) {
                val x = xy[2 * v].toDouble(); val y = xy[2 * v + 1].toDouble()
                minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y)
            }
        }
        // whole on the wall (centre at 640, centreY): inside the 48 px margin, above the caption
        val cy = look.centreY
        assertTrue(minX > -640 + 48 && maxX < 640 - 48, "$a across the wall: $minX..$maxX")
        assertTrue(minY > -cy + 40 && maxY < 720 - cy - 80, "$a up and down: $minY..$maxY")
        return look
    }

    @Test fun eternalHasNoJumpsAndStaysWhole() { checkModelGod(EntityAvatar.ETERNAL) }

    @Test fun visitorWalksInStopsAtTheFrontAndStaysWhole() {
        val look = checkModelGod(EntityAvatar.VISITOR) as? VisitorLook ?: return
        var far = 0.0; var atFront = Double.NaN
        session(look) { _, p, _, _ ->
            if (p.state == EntityState.SUMMON) far = minOf(far, look.depth)
            if (p.state == EntityState.LISTEN && atFront.isNaN()) atFront = look.depth
        }
        assertTrue(far < -1000, "it comes from far back: $far")
        assertTrue(abs(atFront) < 30, "it has stopped at the front when it listens: $atFront")
    }

    @Test fun dumpClips() {
        val dir = System.getenv("ENTITY_CLIP") ?: return
        for (a in listOf(EntityAvatar.RED_EYE, EntityAvatar.ABYSS, EntityAvatar.ETERNAL, EntityAvatar.VISITOR)) {
            val look = AvatarLook.of(a, ::packs) ?: continue
            // a rigged god's bones per frame go to <dir>/<id>.bones (float32 little endian), not the JSON
            val bones = if (look.model != null) java.io.DataOutputStream(java.io.BufferedOutputStream(File(dir).also { it.mkdirs() }.let { File(it, "${a.id}.bones").outputStream() })) else null
            val sb = StringBuilder("{\"frames\":[")
            var first = true
            session(look) { _, _, _, out ->
                if (!first) sb.append(','); first = false
                sb.append('{')
                for (i in out.indices) { if (i > 0) sb.append(','); sb.append('"').append(look.names[i]).append("\":").append(out[i]) }
                look.geometry?.let { g ->
                    fun arr(name: String, a: FloatArray, n: Int) {
                        sb.append(",\"").append(name).append("\":[")
                        for (k in 0 until n) { if (k > 0) sb.append(','); sb.append(Math.round(a[k] * 100) / 100f) }
                        sb.append(']')
                    }
                    arr("_rb", g.back.ribbon, g.back.ribbonN * AvatarGeometry.RIBBON); arr("_pb", g.back.points, g.back.pointN * AvatarGeometry.POINT)
                    arr("_rf", g.front.ribbon, g.front.ribbonN * AvatarGeometry.RIBBON); arr("_pf", g.front.points, g.front.pointN * AvatarGeometry.POINT)
                    arr("_box", g.box, 4)
                    if (g.mesh.vertN > 0) arr("_mv", g.mesh.verts, g.mesh.vertN * AvatarGeometry.MESH)
                    if (bones != null) {
                        sb.append(",\"_place\":[").append((0 until 12).joinToString(",") { g.skin.place[it].toString() }).append(']')
                        for (k in 0 until g.skin.boneN * 12) bones.writeInt(java.lang.Float.floatToIntBits(g.skin.palette[k]).let { Integer.reverseBytes(it) })
                    }
                }
                sb.append('}')
            }
            sb.append("]")
            look.geometry?.mesh?.takeIf { it.triN > 0 }?.let { m -> sb.append(",\"tris\":[").append((0 until m.triN * 3).joinToString(",") { (m.tris[it].toInt() and 0xffff).toString() }).append(']') }
            sb.append("}")
            bones?.close()
            if (look.model != null) sb.insert(sb.length - 1, ",\"model\":\"${a.id}\",\"bonesN\":${look.model!!.bones}")
            File(dir).mkdirs(); File(dir, "${if (look.model != null) a.id else look.shader.ifEmpty { "firefly" }}.json").writeText(sb.toString())
        }
    }
}
