package io.github.bogdanr.polyorama.core.game.hoops

import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Line
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Sound
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld.Want
import kotlin.math.max

/**
 * The match a training ends with (owner 2026-12-25): everything practised, mixed. An attack is two defenders and the hoop: past
 * the one who reaches for the ball by changing hands, under the arms of the other by bouncing low, and a jump with the ball held
 * for the basket. The defender who waits too long takes the ball, and two points. How long he waits follows the player, so that
 * the match stays close. The ball is never thrown: there is a wall.
 */
class HoopsMatch(private val w: HoopsWorld) {
    enum class Stage { RUN, MEET, PAST, STOLEN, SHOT, PASS }
    var stage = Stage.RUN; private set
    var age = 0f; private set
    var us = 0; private set
    var them = 0; private set
    /** The defender now before the player, [FOES] = the hoop. */
    var foe = 0; private set
    /** What gets past each of them. */
    val kinds = arrayOf(Want.CHANGE, Want.LOW)
    /** The side of the ball when they met, and after. */
    var side = 1; private set
    /** The last basket's worth, 0 = none. */
    var points = 0; private set
    var allow = 5f; private set
    /** When they left the floor at the hoop, by [age]; -1 = not yet. */
    private var upAt = -1f
    private var nudged = false
    private var attacks = 0; private var lows = 0; private var last = false
    private val told = HashSet<Want>()
    /** The first of each kind only shows what to do: he waits, and takes nothing. */
    var trying = false; private set
    /** Low ones made at the one with his arms up. */
    val lowOnes get() = lows
    private val kind get() = if (foe >= FOES) Want.JUMP else kinds[foe]

    fun begin(level: Int) { us = 0; them = 0; attacks = 0; last = false; told.clear(); allow = 6.0f - 0.45f * level; attack() }

    private fun to(s: Stage) { stage = s; age = 0f; upAt = -1f; nudged = false }

    private fun attack() {
        foe = 0; points = 0
        // the first shows both; after that either may come, twice the same too
        if (attacks++ > 0) for (i in kinds.indices) kinds[i] = if (w.rnd() < 0.5f) Want.CHANGE else Want.LOW
        w.ask(null); to(Stage.RUN)
    }

    /** After a basket or a lost ball. */
    private fun next() {
        if (w.left <= 0f) { w.matchOver(); return }
        if (w.askPass()) to(Stage.PASS) else attack()
    }

    fun step(dt: Float) {
        age += dt
        when (stage) {
            Stage.RUN -> if (age > 0.75f) {
                val k = kind; side = w.hand; lows = 0
                if (!last && w.left <= 0f) { last = true; w.say(Line.LAST) }
                w.ask(k); w.snd(Sound.SIGNAL); to(Stage.MEET)
                w.hint(when (k) { Want.CHANGE -> if (k in told) Line.W_CHANGE else Line.M_CHANGE; Want.LOW -> if (k in told) Line.D_LOW else Line.M_LOW; else -> Line.SHOOT }, k !in told)
                trying = told.add(k) && foe < FOES
            }
            // up they went, but how high was not read: a basket all the same
            Stage.MEET -> if (upAt >= 0f && age > upAt + 1.1f) jump(0) else if (trying) { if (age > 6f && w.t - w.bounceAt > 3f && !nudged) { nudged = true; w.say(Line.W_STILL) } else if (age > 20f) lost() }
                else if (age > (if (foe >= FOES) 9f else allow)) lost()
            Stage.PAST -> if (age > 0.7f) { foe++; to(Stage.RUN) }
            Stage.STOLEN -> if (age > 1.8f) next()
            Stage.SHOT -> if (age > 2.0f) next()
            Stage.PASS -> if (!w.passing) attack()
        }
    }

    private fun lost() {
        w.ask(null)
        // at the hoop nobody takes it: the attack is only over
        if (foe < FOES) { them += 2; allow += 0.7f; w.miss(Line.STOLEN) } else w.miss(Line.SHOOT)
        to(Stage.STOLEN)
    }

    /** A bounce with [hand], [low] or not; or the ball seen going over to it. */
    fun bounce(hand: Int, low: Boolean) {
        if (stage != Stage.MEET || foe >= FOES) return
        val past = if (kind == Want.CHANGE) hand != side else { if (low) lows++; lows >= 2 }
        if (!past) return
        side = hand; allow = max(2.4f, allow - 0.15f)
        w.ask(null); w.cheer(Sound.CATCH); to(Stage.PAST)
    }

    fun takeoff() { if (stage == Stage.MEET && foe >= FOES && upAt < 0f) upAt = age }

    fun jump(cm: Int) {
        if (stage != Stage.MEET || foe < FOES) return
        points = if (cm >= w.far()) 3 else 2; us += points
        w.ask(null); w.scored(points); w.cheer(if (points == 3) Sound.RECORD else Sound.TEN); w.say(if (points == 3) Line.THREE else Line.BASKET); to(Stage.SHOT)
    }

    companion object { const val FOES = 2 }
}
