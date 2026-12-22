package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.DrumParam
import io.github.bogdanr.polyorama.core.vms.DrumVoice
import io.github.bogdanr.polyorama.core.vms.VmsFocus
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMachine
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * The drums' Source, the wall where a sound is born (plan vms-room-layout v1): what the drum in hand is made of, as the
 * bass's Source shows its three waves. A kick or a tom is a sine whose pitch falls; a snare is a sine and hiss; a hat is
 * hiss with only its top let through; a clap is a recording. The ingredients stand on the left, each a row with its
 * name, and run together into the hit on the right: its whole life from left to right, drawn again each time it is
 * struck. A white line is a rule the sound is put through, as everywhere in VMS-1.
 */
class DrumSourcePicture(private val c: VmsCanvas) {
    private val m get() = c.m
    private var t = 0f

    fun draw(vms: VmsInstrument, w: Float, h: Float) {
        val u = m.stroke
        t += c.dt
        val v = vms.drums.voice
        val col = RoomKit.colorOf(VmsMachine.DRUMS)
        val ago = vms.hitAgo(v).let { if (it < 0 || vms.gain(VmsMachine.DRUMS) <= 0.0) 60_000L else it }
        val decay = (vms.drums.settings[v, DrumParam.DECAY] / 1000.0).toFloat().coerceIn(0.03f, 1.2f)
        val env = exp(-(ago / 1000f) / (decay * 0.6f))
        val fresh = (1.6f - ago / 1000f).coerceIn(0.4f, 1f)
        c.label(v.label, m.pad, m.text * 1.5f, Design.TEXT, VmsLabel.LEFT, Design.TITLE)
        val x0 = w * 0.195f; val xj = w * 0.5f; val x1 = w * 0.67f; val xe = w - m.pad
        val mid = h * 0.56f
        val rows = if (v.sample) 1 else 2
        val ys = if (rows == 2) floatArrayOf(h * 0.38f, h * 0.74f) else floatArrayOf(mid)
        val amp = minOf(62f, h * 0.1f) * (0.45f + 0.55f * minOf(1f, env * 1.4f))
        val ink = Design.mix(col, Design.BLACK, 0.25f)

        fun wave(y0: Float, f: (Float) -> Float) {
            var px = 0f; var py = 0f; var x = x0; var first = true
            while (x <= x1) {
                val j = smooth((x - xj) / (x1 - xj))
                val y = y0 + (mid - y0) * j + amp * (1f - j * 0.5f) * f(x)
                if (!first) c.line(px, py, x, y, 4.4f, ink)
                px = x; py = y; first = false; x += 4f
            }
        }
        fun rule(y0: Float, shape: (Float) -> Float) {
            var px = 0f; var py = 0f; var x = x0; var first = true
            while (x <= xj) { val y = y0 + shape((x - x0) / (xj - x0)); if (!first) c.line(px, py, x, y, 3f, Design.TEXT); px = x; py = y; first = false; x += 8f }
            c.line(xj, py, x1, mid, 2.4f, Design.FAINT)
        }
        fun name(y0: Float, a: String, b: String) { c.label(a, m.pad, y0 - 6f, Design.DIM); if (b.isNotEmpty()) c.text(b, m.pad, y0 - 6f + m.text * 1.25f, Design.DIM) }
        val sine = { x: Float -> sin(x * 0.085f - t * 22f) }
        val hiss = { x: Float -> noise((x * 0.9f).toInt() + (t * 40f).toInt() * 131) }
        when {
            v.sample -> { name(ys[0], RECORDING, ""); wave(ys[0]) { x -> sin(x * 0.13f) * sin(x * 0.021f) * 1.2f * (0.4f + 0.6f * (noise((x / 9f).toInt() + v.ordinal * 7) * 0.5f + 0.5f)) } }
            v.noise -> {
                name(ys[0], HISS, ""); wave(ys[0], hiss)
                name(ys[1], TOP, vms.drums.settings.text(v, DrumParam.TONE)); rule(ys[1]) { q -> 50f - 100f * exp(-((q - 0.72f) / 0.16f).pow(2)) }
                c.hint(VmsFocus.drum(DrumParam.TONE), x0 + 8f, ys[1] - 74f, 0f, -1f)
            }
            v == DrumVoice.SNARE -> {
                name(ys[0], SINE, vms.drums.settings.text(v, DrumParam.TUNE)); wave(ys[0], sine)
                name(ys[1], HISS, vms.drums.settings.text(v, DrumParam.TONE)); wave(ys[1], hiss)
                c.hint(VmsFocus.drum(DrumParam.TUNE), x0 + 8f, ys[0] - 74f, 0f, -1f)
                c.hint(VmsFocus.drum(DrumParam.TONE), x0 + 8f, ys[1] - 74f, 0f, -1f)
            }
            else -> {
                name(ys[0], SINE, vms.drums.settings.text(v, DrumParam.TUNE)); wave(ys[0], sine)
                name(ys[1], FALLS, ""); rule(ys[1]) { q -> 56f - 112f * exp(-q * 5f) }
                c.hint(VmsFocus.drum(DrumParam.TUNE), x0 + 8f, ys[0] - 74f, 0f, -1f)
                c.hint(VmsFocus.drum(DrumParam.TONE), x0 + 8f, ys[1] - 74f, 0f, -1f)
            }
        }
        // the hit: under its decay, as long as it lasts
        val life = minOf(0.7f, decay * 2.6f)
        val tall = minOf(150f, h * 0.25f)
        var px = 0f; var x = x1; var first = true; var pt = 0f; var pb = 0f
        while (x <= xe) {
            val a = tall * exp(-((x - x1) / (xe - x1) * life) / (decay * 0.6f))
            if (!first) { c.line(px, pt, x, mid - a - 6f, 2.4f, Design.FAINT); c.line(px, pb, x, mid + a + 6f, 2.4f, Design.FAINT) }
            px = x; pt = mid - a - 6f; pb = mid + a + 6f; first = false; x += 10f
        }
        val seen = if (ago < (life + 0.5f) * 1000) minOf(1f, ago / 1000f / life) else 1f
        val live = Design.mix(Design.BLACK, col, fresh)
        val freq = if (v.pitched) vms.drums.settings[v, DrumParam.TUNE].toFloat() else if (v.sample) 140f else 190f
        first = true; x = x1
        var py = 0f
        while (x <= x1 + (xe - x1) * seen) {
            val s = (x - x1) / (xe - x1) * life
            val a = exp(-s / (decay * 0.6f))
            val ph = if (v.pitched) 2 * PI.toFloat() * freq * (s + 0.03f * (1f - exp(-s / 0.03f)) * 2.4f) * 0.55f else 2 * PI.toFloat() * freq * s * 0.3f
            val tone = sin(ph)
            val nz = noise((s * 2400f).toInt() + v.ordinal * 77)
            val part = if (v.noise) 1f else if (v == DrumVoice.SNARE) 0.7f else if (v.sample) 0.8f else 0f
            val y = mid - tall * a * (tone * (1f - part) + nz * part)
            if (!first) c.line(px, py, x, y, 4.4f, live)
            px = x; py = y; first = false; x += 3f
        }
        c.hint(VmsFocus.drum(DrumParam.DECAY), xe - c.hintR, mid - tall - c.hintR - 14f, -1f, 0f)
        c.hint(VmsFocus.drum(DrumParam.LEVEL), x1 + 4f, mid - tall - c.hintR - 14f, 1f, 0f)
    }

    private fun smooth(q: Float): Float { val k = q.coerceIn(0f, 1f); return k * k * (3f - 2f * k) }
    private fun noise(i: Int): Float { var r = i * 374761393 + 668265263; r = (r xor (r ushr 13)) * 1274126177; return ((r xor (r ushr 16)) and 0xFFFF) / 32768f - 1f }

    companion object {
        const val SINE = "Sine"
        const val HISS = "Hiss"
        const val FALLS = "Pitch falls"
        const val TOP = "Only the top"
        const val RECORDING = "A recording"
    }
}
