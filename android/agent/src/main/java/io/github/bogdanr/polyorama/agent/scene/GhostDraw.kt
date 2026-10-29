package io.github.bogdanr.polyorama.agent.scene

import android.opengl.GLES30.*
import io.github.bogdanr.polyorama.core.scene.GhostPose
import io.github.bogdanr.polyorama.core.scene.GhostSynth
import io.github.bogdanr.polyorama.core.scene.Ghosts
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Halloween H2 "Fantome" (art plan v3): translucent ghosts with crisp edges on pure black,
 * drifting through the room from wall to wall. Positions come from [Ghosts] (core, f(seed, i, t));
 * each ghost is one instanced quad whose shape is a signed-distance field in the fragment
 * shader. Only the few ghost quads are shaded, the rest of the frame stays black and free.
 *
 * Two styles (owner 2026-10-12): "cute" (round head, soft hem, oval eyes) and "scary" (taller,
 * thinner, ragged hem, trailing arms, slanted glowing eyes, a long gaping mouth, a rare flicker).
 * The shader morphs between them, so switching the style is a ~1.5 s transformation.
 *
 * Edges: head, body and arms are joined with a smooth union (no notch where they meet) and
 * antialiased over ~1.5 screen pixels from the true gradient of the distance field.
 *
 * Settings ease in locally (~1.5 s): a new ghost fades in, a removed one fades out, boldness,
 * brightness and style glide. The poses themselves never jump.
 */
class GhostDraw : SceneDraw {
    private val def = Scenes.GHOSTS
    private val max = Ghosts.MAX_POPULATION + 1 // + the pass ghost
    private val inst = ByteBuffer.allocateDirect(max * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var uRes = 0
    private var uTint = 0
    private var uScary = 0

    private val presence = DoubleArray(Ghosts.MAX_POPULATION)
    private var bold = -1.0
    private var bright = -1.0
    private var scary = -1.0
    private var lastT = Double.NaN

    override fun created() {
        prog = Gl.program(GhostShader.VS, GhostShader.FS)
        uRes = glGetUniformLocation(prog, "u_res")
        uTint = glGetUniformLocation(prog, "u_tint")
        uScary = glGetUniformLocation(prog, "u_scary")
        val ids = IntArray(1)
        glGenVertexArrays(1, ids, 0); vao = ids[0]
        glGenBuffers(1, ids, 0); vbo = ids[0]
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, max * STRIDE, null, GL_STREAM_DRAW)
        glEnableVertexAttribArray(0)
        glVertexAttribPointer(0, 4, GL_FLOAT, false, STRIDE, 0)
        glVertexAttribDivisor(0, 1)
        glEnableVertexAttribArray(1)
        glVertexAttribPointer(1, 4, GL_FLOAT, false, STRIDE, 16)
        glVertexAttribDivisor(1, 1)
        glBindVertexArray(0)
    }

    override fun draw(s: SceneView.Snap, tS: Double, w: Int, h: Int): Int {
        val p = s.params
        val count = def.option(p, "count").toInt()
        val boldT = if (def.option(p, "boldness") == "curious") 1.0 else 0.0
        val brightT = when (def.option(p, "brightness")) { "low" -> 0.55; "high" -> 1.0; else -> 0.8 }
        val passes = def.settings[def.index("passes")].options.indexOf(def.option(p, "passes"))
        val scaryT = if (def.option(p, "style") == "scary") 1.0 else 0.0
        val style = if (scaryT > 0.5) GhostSynth.SCARY else GhostSynth.CUTE

        // The room's world strip (room plan v7): this picture's left edge and the strip's width.
        val worldW = s.worldW(Ghosts.WALL_W)
        val left = s.left(Ghosts.WALL_W)
        val sliceW = s.span * Ghosts.WALL_W
        // "count" is per wall: the room holds enough ghosts for that many on each wall.
        val population = Ghosts.population(count, worldW)

        // Local easing of the settings (first frame: jump straight to them).
        val dt = if (lastT.isNaN()) 1e9 else (tS - lastT).coerceIn(0.0, 1.0)
        lastT = tS
        val k = min(1.0, dt / EASE_S)
        for (i in presence.indices) presence[i] += ((if (i < population) 1.0 else 0.0) - presence[i]) * k
        bold = if (bold < 0) boldT else bold + (boldT - bold) * k
        bright = if (bright < 0) brightT else bright + (brightT - bright) * k
        scary = if (scary < 0) scaryT else scary + (scaryT - scary) * k

        val poses = ArrayList<GhostPose>(max)
        for (i in presence.indices) {
            if (presence[i] < 0.002) continue
            val g = Ghosts.ghost(s.seed, i, tS, worldW, bold)
            poses += g.copy(alpha = g.alpha * presence[i])
        }
        // The pass ghost's mouth follows its voice (same timeline as SceneAudio, even when muted).
        Ghosts.pass(s.seed, passes, tS, worldW, style)?.let { poses += it }
        // This wall's slice only; far (small) ghosts first so near ones cover them.
        val mine = poses.filter { it.alpha > 0.002 && it.x > left - SLACK && it.x < left + sliceW + SLACK }.sortedBy { it.size }
        if (mine.isEmpty()) return 0

        val sx = (w / sliceW).toFloat()
        val sy = h / Ghosts.WALL_H.toFloat()
        inst.clear()
        for (g in mine) {
            inst.put(((g.x - left) * sx).toFloat()).put((g.y * sy).toFloat()).put((g.size * sx).toFloat()).put((g.alpha * bright).toFloat())
            inst.put(g.tilt.toFloat()).put((g.phase % PHASE_WRAP).toFloat()).put(g.flip.toFloat()).put(g.mouth.toFloat())
        }
        inst.flip()

        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA) // premultiplied: faces darken what is behind
        glUseProgram(prog)
        glUniform2f(uRes, w.toFloat(), h.toFloat())
        val sc = scary.toFloat()
        glUniform3f(uTint, 0.80f - 0.08f * sc, 0.92f + 0.04f * sc, 1.0f - 0.12f * sc) // scary: a colder, greener grey
        glUniform1f(uScary, sc)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, vbo)
        glBufferData(GL_ARRAY_BUFFER, inst.limit() * 4, inst, GL_STREAM_DRAW) // orphan, like the probe
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, mine.size)
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        return mine.size
    }

    private companion object {
        const val STRIDE = 8 * 4
        const val EASE_S = 1.5
        /** Half the widest ghost quad (pass ghost, 0.85 units x 270 px) plus tilt. */
        const val SLACK = 320.0
        /** Keeps the wave phase small for float precision; wraps (a tiny hem jump) every few hours. */
        const val PHASE_WRAP = 16384.0
    }
}
