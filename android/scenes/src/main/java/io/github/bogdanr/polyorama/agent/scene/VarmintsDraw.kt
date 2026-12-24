package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.EGL14
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodySnap
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.scene.varmints.Mesh
import io.github.bogdanr.polyorama.core.scene.varmints.Rig
import io.github.bogdanr.polyorama.core.scene.varmints.Stimuli
import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSynth
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsWorld
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Varmints (plan varmints v3): photoreal creatures on black, each one a small picture cut into parts and moved like a puppet
 * ([io.github.bogdanr.polyorama.core.scene.varmints.Puppet]), so it walks, turns, stops and flees any way it likes with its
 * feet on the wall. This class only loads the pictures and draws the triangles: one call per creature.
 *
 * [live] = this is the wall's own picture: it listens to [VarmintsIo] (pad, mouse, the other walls) and to the Kinect. A
 * test frame does not.
 */
class VarmintsDraw(private val ctx: Context, private val live: Boolean = true) : SceneDraw {
    @Volatile private var lastInterest = EMPTY_INTEREST
    override val interest: DoubleArray get() = lastInterest

    private val def = Scenes.VARMINTS
    private var prog = 0
    private var uRes = 0
    private val buffers = IntArray(2)
    private var vao = 0
    private var verts: ByteBuffer = room(1 shl 16)
    private var index: ByteBuffer = room(1 shl 14)

    private var rigs: Map<String, Rig>? = null
    /** species -> texture (0 = cannot be read; not tried again). */
    private val textures = HashMap<String, Int>()
    private val meshes = ArrayList<Mesh>()

    private var world: VarmintsWorld? = null
    private var worldKey = ""
    private var lastS = 0.0
    private var saidAt = 0.0

    private var stickUsed = 0L
    private var nextSeen = VarmintsIo.next
    private var clicksSeen = VarmintsIo.clicks
    private var trickUntil = 0L

    private val stimuli = Stimuli()
    private val people = BodySnap()
    private val q = FloatArray(3)

    /** 30 while there is a creature on this wall, else only often enough to notice one coming. */
    @Volatile private var busy = false
    override val wantFps: Int get() = if (busy) 30 else 10

    override fun created() {
        textures.clear() // a new context: the old names are gone with it
        prog = Gl.program(VS, FS)
        uRes = glGetUniformLocation(prog, "u_res")
        val id = IntArray(1)
        glGenVertexArrays(1, id, 0); vao = id[0]
        glGenBuffers(2, buffers, 0)
    }

    override fun stopped() {
        if (EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) textures.values.filter { it > 0 }.toIntArray().let { if (it.isNotEmpty()) glDeleteTextures(it.size, it, 0) }
        textures.clear()
        world = null
        if (live) VarmintsIo.voices = emptyList()
    }

    override fun draw(s: SceneSnap, tS: Double, w: Int, h: Int): Int {
        val rigs = rigs ?: load().also { rigs = it }
        busy = false
        if (rigs.isEmpty() || w <= 0 || h <= 0) return 0
        val p = s.params
        val size = when (def.option(p, "size")) { "large" -> 1.4; "giant" -> 2.0; else -> 1.0 }
        val bright = when (def.option(p, "brightness")) { "low" -> 0.62; "high" -> 1.15; else -> 0.92 }
        val worldW = s.worldW(Varmints.WALL_W)
        val left = s.left(Varmints.WALL_W)
        val slice = s.span * Varmints.WALL_W
        val key = "${s.seed}/${s.t0Ms}/$worldW/$p"
        val world = world?.takeIf { worldKey == key } ?: VarmintsWorld(rigs, s.seed, (worldW / Varmints.WALL_W).roundToInt().coerceAtLeast(1), worldW,
            def.option(p, "density"), Varmints.allowed(Varmints.creepCap(def.option(p, "creep")), def.option(p, "spiders") == "on", rigs.keys), size)
            .also { world = it; worldKey = key; lastS = tS; saidAt = tS }
        world.metre = Varmints.PX_PER_M * size * Varmints.scale(SceneHost.current.pictureWidthCm())
        val dt = (tS - lastS).coerceIn(0.0, 0.1); lastS = tS
        val there = live && listen(world, dt, left, slice, w, h)
        world.advance(tS, if (there) stimuli else null)
        if (live) tell(world, tS, left, slice)

        val all = world.ordered()
        lastInterest = DoubleArray(all.size) { all[it].x / Varmints.WALL_W }
        var n = 0; var floats = 0; var shorts = 0
        val drawn = ArrayList<VarmintsWorld.Live>()
        for (l in all) {
            val far = l.puppet.rig.reach * world.metre * 1.3
            if (l.x < left - far || l.x > left + slice + far || l.y < -far || l.y > Varmints.WALL_H + far) continue
            if (texture(l.c.sp.id, l.puppet.rig) <= 0) continue
            val m = meshes.getOrNull(n) ?: Mesh().also { meshes += it }
            m.clear()
            l.puppet.draw(m, left, bright * (1 + 0.7 * l.glow), 1.0)
            drawn += l; floats += m.nv * Mesh.FLOATS; shorts += m.ni; n++
        }
        if (n == 0) return 0
        busy = true

        if (verts.capacity() < floats * 4) verts = room(floats * 8)
        if (index.capacity() < shorts * 2) index = room(shorts * 4)
        val fb = verts.apply { clear() }.asFloatBuffer(); val sb = index.apply { clear() }.asShortBuffer()
        for (i in 0 until n) { fb.put(meshes[i].v, 0, meshes[i].nv * Mesh.FLOATS); sb.put(meshes[i].ix, 0, meshes[i].ni) }
        glUseProgram(prog)
        glUniform2f(uRes, slice.toFloat(), Varmints.WALL_H.toFloat())
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, buffers[0]); glBufferData(GL_ARRAY_BUFFER, floats * 4, verts, GL_STREAM_DRAW)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[1]); glBufferData(GL_ELEMENT_ARRAY_BUFFER, shorts * 2, index, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0); glEnableVertexAttribArray(1); glEnableVertexAttribArray(2)
        glActiveTexture(GL_TEXTURE0)
        var vo = 0; var io = 0
        for (i in 0 until n) {
            glBindTexture(GL_TEXTURE_2D, textures.getValue(drawn[i].c.sp.id))
            glVertexAttribPointer(0, 2, GL_FLOAT, false, Mesh.FLOATS * 4, vo)
            glVertexAttribPointer(1, 2, GL_FLOAT, false, Mesh.FLOATS * 4, vo + 8)
            glVertexAttribPointer(2, 2, GL_FLOAT, false, Mesh.FLOATS * 4, vo + 16)
            glDrawElements(GL_TRIANGLES, meshes[i].ni, GL_UNSIGNED_SHORT, io)
            vo += meshes[i].nv * Mesh.FLOATS * 4; io += meshes[i].ni * 2
        }
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0); glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
        glDisable(GL_BLEND)
        return n
    }

    // ---- the room ---------------------------------------------------------------------------------------------------

    /** The stick, the mouse, the other walls and the people; true = somebody is in front of the picture. */
    private fun listen(world: VarmintsWorld, dt: Double, left: Double, slice: Double, w: Int, h: Int): Boolean {
        val io = VarmintsIo
        while (true) { val d = io.next() ?: break; world.hear(d, d.size, io.unit) }
        val now = System.nanoTime()
        val right = left + slice
        // A pad that only lies there does not keep the mouse from leading, nor the other way round: whoever moved last.
        val pad = io.stickAt != 0L && now - io.stickAt < STICK_NS
        if (pad && (io.stickX != 0f || io.stickY != 0f || io.trick > 0.05f || io.next != nextSeen)) stickUsed = now
        val mouse = io.mouseAt > stickUsed && now - io.mouseAt < MOUSE_NS
        if (io.next != nextSeen) { val d = io.next - nextSeen; nextSeen = io.next; world.next(if (d > 0) 1 else -1, left, right) }
        if (io.clicks != clicksSeen) {
            clicksSeen = io.clicks
            if (!world.pick(left + io.clickX * slice, io.clickY * Varmints.WALL_H)) trickUntil = now + CLICK_NS
        }
        if (mouse) {
            // Pushed against the edge of the picture it goes on to the next one.
            val beyond = if (io.mouseX < 0.004f) -0.35 else if (io.mouseX > 0.996f) 0.35 else 0.0
            world.follow(left + (io.mouseX + beyond) * slice, io.mouseY * Varmints.WALL_H, dt, left, right)
        } else world.steer(if (pad) io.stickX.toDouble() else 0.0, if (pad) io.stickY.toDouble() else 0.0, dt, left, right)
        world.trick(if (now < trickUntil) 1.0 else if (pad) io.trick.toDouble() else 0.0, left, right)
        world.call(pad && io.call || io.mouseCall, left, right)
        io.called = world.called
        io.taken = world.taken

        if (!SceneHost.current.bodies(people)) return false
        stimuli.clear()
        for (i in 0 until people.n) {
            val b = people.people[i]
            for (k in 0 until BodyFrame.Staples.POINTS) {
                if (!b.known(k)) continue
                val o = k * 3
                if (!people.room.toWallPx(b.pred[o], b.pred[o + 1], b.pred[o + 2], people.pitchDeg, w, h, q)) continue
                val hand = k == BodyFrame.Staples.HAND0 || k == BodyFrame.Staples.HAND1
                stimuli.add(left + q[0] / w * slice, q[1] / h * Varmints.WALL_H, b.speed[k].toDouble(), if (hand) 1.0 else 0.5)
            }
        }
        return stimuli.n > 0
    }

    /** The other walls hear where the creatures are that this one has the say over; the sound hears who is here. */
    private fun tell(world: VarmintsWorld, tS: Double, left: Double, slice: Double) {
        val io = VarmintsIo
        val send = io.send
        if (send != null && (tS - saidAt >= SAY_S || tS < saidAt)) { saidAt = tS; world.say(io.unit)?.let(send) }
        val v = ArrayList<VarmintsSynth.Voice>(4)
        for (l in world.live) {
            val at = (l.x - left) / slice
            if (l.c.gone || at < -0.1 || at > 1.1) continue
            v += VarmintsSynth.Voice(l.c.key, l.c.sp.id, at.toFloat(), (kotlin.math.abs(l.c.v) / world.metre).toFloat(), l.c.air.toFloat(), l.c.calls, l.puppet.stepsPerS.toFloat(), l.c.shouts, l.c.act.toFloat())
        }
        io.voices = v; io.voicesAt = System.nanoTime()
    }

    // ---- pictures ---------------------------------------------------------------------------------------------------

    private fun load(): Map<String, Rig> {
        val out = HashMap<String, Rig>()
        for (f in ctx.assets.list("varmints").orEmpty()) if (f.endsWith(".rig")) try {
            val r = Rig.parse(ctx.assets.open("varmints/$f").bufferedReader().use { it.readText() })
            if (Varmints.byId(r.species) != null) out[r.species] = r
        } catch (e: Exception) { SceneHost.current.log("varmints: $f left out: ${e.message}") }
        return out
    }

    private fun texture(species: String, rig: Rig): Int = textures.getOrPut(species) {
        val bmp = try { ctx.assets.open("varmints/${rig.atlas}").use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null }
        if (bmp == null) { SceneHost.current.log("varmints: cannot read ${rig.atlas}"); return@getOrPut 0 }
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        // Only the first smaller copies: further down the parts run into each other.
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 2)
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        bmp.recycle()
        id
    }

    private companion object {
        fun room(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
        /** A pad that has said nothing for this long is gone; a mouse that lies still is let go. */
        const val STICK_NS = 1_500_000_000L
        const val MOUSE_NS = 6_000_000_000L
        /** How long a click has it show its trick. */
        const val CLICK_NS = 1_100_000_000L
        const val SAY_S = 1.0 / 15

        const val VS = """#version 300 es
layout(location = 0) in vec2 a_pos; // design px, y down
layout(location = 1) in vec2 a_uv;
layout(location = 2) in vec2 a_light; // light, alpha
uniform vec2 u_res;
out vec2 v_uv;
out vec2 v_light;
void main() {
    v_uv = a_uv;
    v_light = a_light;
    vec2 p = a_pos / u_res * 2.0 - 1.0;
    // Mali's compiler rejects a mixed vec4(vec2, float, float) constructor.
    gl_Position = vec4(p.x, -p.y, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
precision mediump float;
uniform sampler2D u_tex;
in highp vec2 v_uv;
in vec2 v_light;
out vec4 o;
void main() {
    vec4 c = texture(u_tex, v_uv) * v_light.y;
    o = vec4(min(c.rgb * v_light.x, vec3(c.a)), c.a);
}"""
    }
}
