package io.github.bogdanr.polyorama.core.game.hoops

import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Drill
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Phase
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Want

/** Somebody made up who trains: for a look at the screen without a Kinect, and for the tests. [skill] 0..1. */
class HoopsBot(private val w: HoopsWorld, private val skill: Float = 0.85f, private val height: Float = 1.42f, seed: Int = 7, private val mate: Float = 0f) {
    private var next = 0f; private var gap = 0.7f; private var hand = 1; private var n = 0
    private var s = seed
    private fun rnd(): Float { s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5); return (s ushr 1) / 2147483648f }
    private var seen: Want? = null; private var seenAt = 0f; private var does: Want? = Want.RIGHT

    private var pivot = 0f; private var way = 0f
    private var first = true; private var passFor = 0f

    fun step(dt: Float) {
        w.live.apply {
            at = w.t; turn = 28f * kotlin.math.sin(w.t * 0.5f); head = (if (does == Want.LOW) 0.78f else 0.95f) + 0.01f * kotlin.math.sin(w.t * 9f) + w.up / height; headF = 0.10f; headR = 0.05f * kotlin.math.sin(w.t * 1.3f)
            for (k in 0..1) { footAt[k] = w.t; footR[k] = (if (k == 0) 1 else -1) * (0.12f + 0.03f * kotlin.math.sin(w.t + k)); footF[k] = (if (k == 0) -0.06f else 0.08f); footY[k] = (0.10f * kotlin.math.sin(w.t * 2f + 3 * k) - 0.06f).coerceAtLeast(0f) }
        }
        // to the choice at the right, one step
        val holds = w.drill == Drill.STOP && w.halt != HoopsWorld.Halt.RUN
        if (w.phase != Phase.PLAY) way = 0f else if (!holds) way += dt
        val ax = if (w.phase == Phase.PICK) 0.5f * ((w.age - 2f) / 0.6f).coerceIn(0f, 1f) else if ((w.drill == Drill.DRIVE || w.drill == Drill.STOP) && w.phase == Phase.PLAY) 0.62f * kotlin.math.sin(way * 1.5f) else 0f
        if (w.pivoting) { w.live.pinned = true; w.live.pinF = w.live.footF[1]; w.live.pinR = w.live.footR[1]; pivot += dt; if (pivot > 1.2f) { pivot = 0f; if (rnd() < skill) w.pivoted() else w.pivotLost() } } else w.live.pinned = false
        if (w.lesson && w.phase != Phase.PLAY) { w.live.footF[0] = -0.12f; w.live.footF[1] = 0.16f }
        w.body(true, 0.12f * kotlin.math.sin(w.t * 0.7f) + if (mate > 0f) (if (first) 0.45f else -0.45f) else 0f, if (does == Want.LOW) 0.7f else 0.1f, if (first) height else mate, ax = ax)
        if (mate > 0f) {
            w.mate(true, if (first) -0.45f else 0.45f)
            passFor = if (w.passing || !w.team && w.phase == Phase.PLAY) passFor + dt else 0f
            if (passFor > 1.6f) { passFor = 0f; first = !first; w.hold(if (first) height else mate) }
        }
        if (w.want != seen) { seen = w.want; seenAt = w.t }
        if (w.want != null && w.t - seenAt > 0.5f + 0.5f * (1 - skill)) does = w.want
        if (w.drill == Drill.MATCH && w.want == null) does = null
        next -= dt
        if (next <= 0f) {
            if (w.phase == Phase.PLAY && !w.passing && (w.drill == Drill.JUMP || does == Want.JUMP && w.want == Want.JUMP)) { w.takeoff(0.18f + 0.12f * rnd()); w.jump(0.14f + 0.14f * rnd()); next = 1.9f }
            else if (w.phase == Phase.PLAY && w.want != Want.JUMP && !w.pivoting && !holds || w.phase == Phase.SHOW && w.drill == Drill.RIGHT && w.age > 3f) {
                val slip = rnd() > skill
                when (does) { Want.RIGHT -> hand = if (slip) -1 else 1; Want.LEFT -> hand = if (slip) 1 else -1; Want.CHANGE, Want.LEGS -> if (!slip) hand = -hand; else -> {} }
                val low = does == Want.LOW && !slip
                gap = (if (low) 0.42f else 0.68f) + 0.05f * (rnd() - 0.5f)
                w.bounce(hand, (if (low) 0.22f else 0.45f) * height, gap); next = gap; n++
            } else next = 0.1f
        }
        w.step(dt)
    }
}
