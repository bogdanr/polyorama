package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.entity.AvatarGeometry
import io.github.bogdanr.polyorama.core.entity.AvatarLook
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
        val speakAt = toolAt + 1.0; val quietAt = speakAt + 9.0; val dismissAt = quietAt + 1.5; val end = dismissAt + look.dismissS + 0.6
        m.set(EntityState.SUMMON, 0.0)
        while (t < end) {
            if (t >= thinkAt && m.state == EntityState.LISTEN && t < speakAt) m.set(EntityState.THINK, t)
            if (t >= toolAt && t < toolAt + dt) m.tool(t)
            if (t >= speakAt && t < quietAt && m.state != EntityState.SPEAK) m.set(EntityState.SPEAK, t)
            if (t >= quietAt && t < dismissAt && m.state == EntityState.SPEAK) m.set(EntityState.LISTEN, t)
            if (t >= dismissAt && m.state != EntityState.DISMISS && m.state != EntityState.HIDDEN) m.set(EntityState.DISMISS, t)
            // a voice: syllables at about 5 a second; its answer in phrases of 2.2 s and pauses of 0.6 s
            val pause = t > speakAt && (t - speakAt) % 2.8 > 2.2
            val talking = (t in listenAt..(thinkAt - 0.3)) || (t in speakAt..quietAt && !pause)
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
        println("$a extent: x $minX..$maxX, y $minY..$maxY (centre $cy)")
        assertTrue(minX > -640 + 48 && maxX < 640 - 48, "$a across the wall: $minX..$maxX")
        assertTrue(minY > -cy + 40 && maxY < 720 - cy - 80, "$a up and down: $minY..$maxY")
        return look
    }

    @Test fun eternalHasNoJumpsAndStaysWhole() { checkModelGod(EntityAvatar.ETERNAL)?.let { expressive(it) } }

    /**
     * It performs when it speaks (owner 2026-11-07: "it just stands there"): it grows on the wall
     * (comes forward) and, for a god with arms, a hand travels far from where it rests.
     */
    private fun expressive(look: RigLook, hand: String? = null) {
        val xy = FloatArray(look.model.vertices * 2)
        val h = hand?.let { look.model.node(it) } ?: -1
        var listenH = 0.0; var speakH = 0.0
        var rest: FloatArray? = null; var travel = 0.0
        session(look) { _, p, _, _ ->
            if (p.state != EntityState.LISTEN && p.state != EntityState.SPEAK) return@session
            look.projected(xy)
            var lo = 1e9; var hi = -1e9
            for (v in 0 until look.model.vertices) { lo = minOf(lo, xy[2 * v + 1].toDouble()); hi = maxOf(hi, xy[2 * v + 1].toDouble()) }
            if (p.state == EntityState.LISTEN && listenH == 0.0) listenH = hi - lo
            if (p.state == EntityState.SPEAK) speakH = maxOf(speakH, hi - lo)
            if (h >= 0) {
                val at = look.nodeOnWall(h)
                if (p.state == EntityState.LISTEN && rest == null) rest = at
                rest?.let { r -> if (p.state == EntityState.SPEAK) travel = maxOf(travel, kotlin.math.hypot((at[0] - r[0]).toDouble(), (at[1] - r[1]).toDouble())) }
            }
        }
        assertTrue(speakH > listenH * 1.05, "${look.avatar} grows as it speaks: $listenH -> $speakH")
        if (h >= 0) assertTrue(travel > 90, "${look.avatar}'s hand gestures as it speaks: $travel px")
    }

    /**
     * How much [nodes] shake while it is awake (listening, thinking, speaking): the RMS and the worst
     * distance (px on the wall) of each from its own path smoothed over a sixth of a second: what is
     * left is judder and tremor (above ~4 Hz), not a gesture, however wide and quick. A god
     * moves in long, smooth strokes (owner 2026-11-07: the Eternal "moves like a sick creature with
     * Parkinson's": nods snapped on every stressed syllable, its orbits lurched, its arms sped up and
     * slowed with every syllable).
     */
    private fun tremor(look: RigLook, nodes: List<String>): Map<String, Pair<Double, Double>> {
        val ids = nodes.associateWith { look.model.node(it) }.filterValues { it >= 0 }
        val path = ids.keys.associateWith { ArrayList<FloatArray>() }
        session(look) { _, p, _, _ ->
            if (p.state != EntityState.LISTEN && p.state != EntityState.SPEAK && p.state != EntityState.THINK) return@session
            for ((n, id) in ids) path[n]!!.add(look.nodeOnWall(id))
        }
        val r = 6; val sigma = 2.0
        val w = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        return path.mapValues { (_, ps) ->
            var sum = 0.0; var worst = 0.0; var n = 0
            for (i in r until ps.size - r) {
                var x = 0.0; var y = 0.0; var ws = 0.0
                for (j in -r..r) { x += w[j + r] * ps[i + j][0]; y += w[j + r] * ps[i + j][1]; ws += w[j + r] }
                val e = kotlin.math.hypot(ps[i][0] - x / ws, ps[i][1] - y / ws)
                sum += e * e; worst = maxOf(worst, e); n++
            }
            Pair(kotlin.math.sqrt(sum / maxOf(1, n)), worst)
        }
    }

    /** The same over every 5th vertex of its body: the 99th percentile of the per-vertex RMS, and the worst jerk. */
    private fun bodyTremor(look: RigLook): Pair<Double, Double> {
        val xy = FloatArray(look.model.vertices * 2)
        val vs = (0 until look.model.vertices step 5).toList()
        val path = ArrayList<FloatArray>()
        session(look) { _, p, _, _ ->
            if (p.state != EntityState.LISTEN && p.state != EntityState.SPEAK && p.state != EntityState.THINK) return@session
            look.projected(xy)
            path.add(FloatArray(vs.size * 2) { xy[2 * vs[it / 2] + it % 2] })
        }
        val r = 6; val sigma = 2.0
        val w = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val ws = w.sum()
        val rms = DoubleArray(vs.size); var worst = 0.0
        for (v in vs.indices) {
            var sum = 0.0; var n = 0
            for (i in r until path.size - r) {
                var x = 0.0; var y = 0.0
                for (j in -r..r) { x += w[j + r] * path[i + j][2 * v]; y += w[j + r] * path[i + j][2 * v + 1] }
                val e = kotlin.math.hypot(path[i][2 * v] - x / ws, path[i][2 * v + 1] - y / ws)
                sum += e * e; worst = maxOf(worst, e); n++
            }
            rms[v] = kotlin.math.sqrt(sum / maxOf(1, n))
        }
        rms.sort()
        return Pair(rms[(rms.size * 0.99).toInt().coerceAtMost(rms.size - 1)], worst)
    }

    private fun smooth(look: RigLook, nodes: List<String>, rms: Double, worst: Double) {
        val tr = tremor(look, nodes)
        val body = bodyTremor(look)
        println("${look.avatar} tremor: body p99 %.2f worst %.2f; ".format(body.first, body.second) + tr.entries.joinToString { "${it.key} %.2f/%.2f".format(it.value.first, it.value.second) })
        for ((n, v) in tr) {
            assertTrue(v.first < rms, "${look.avatar}: $n shakes ${"%.2f".format(v.first)} px RMS")
            assertTrue(v.second < worst, "${look.avatar}: $n jerks ${"%.2f".format(v.second)} px")
        }
        assertTrue(body.first < rms * 1.25, "${look.avatar}: its body shakes ${"%.2f".format(body.first)} px RMS (99th percentile)")
        assertTrue(body.second < worst * 2, "${look.avatar}: some part of it jerks ${"%.2f".format(body.second)} px")
    }

    @Test fun eternalMovesSmoothly() {
        val look = AvatarLook.of(EntityAvatar.ETERNAL, ::packs) as? RigLook ?: return
        smooth(look, listOf("Head_3", "Sun", "DEF-hand.L", "DEF-hand.R", "DEF-hand.L.001", "DEF-hand.R.001", "Ring_1", "Ring_5"), 0.8, 2.5)
    }

    @Test fun visitorMovesSmoothly() {
        val look = AvatarLook.of(EntityAvatar.VISITOR, ::packs) as? RigLook ?: return
        smooth(look, listOf("HeadTop", "RightHand", "LeftHand", "Spine2"), 0.8, 2.5)
    }

    @Test fun visitorWalksInStopsAtTheFrontAndStaysWhole() {
        val look = checkModelGod(EntityAvatar.VISITOR) as? VisitorLook ?: return
        expressive(look, "RightHand")
        expressive(look, "LeftHand")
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
