package io.github.bogdanr.polyorama.core.game.duck

import io.github.bogdanr.polyorama.core.game.duck.DuckWorld.Extra
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** Who else lives on the duck's pond and can be struck: a dragonfly, a frog, a row of ducklings. Metres as [DuckWorld]. */
class DuckOthers(private val w: Double, private val water: Double, private val top: Double, private val rnd: Random, frogLeft: Boolean = false) {
    private var t = 0.0

    // ---- the dragonfly: hangs still for a moment, darts elsewhere, and is gone after a few places
    enum class Fly { GONE, HOVER, DART, DAZED }
    var fly = Fly.GONE; private set
    var flyX = -0.3; private set
    var flyY = water + 0.8; private set
    var flyRight = true; private set
    /** Seconds in [fly]. */
    var flyAge = 0.0; private set
    private var flyStay = 7.0
    private var toX = 0.0
    private var toY = 0.0
    private var places = 0

    // ---- the frog on its pad, on the side where a ball is best seen
    val frogX = w * if (frogLeft) 0.12 else 0.88
    val frogY = water - 0.235
    /** Since it was struck, s: knocked off, under water, sulking at the pad's edge, back on it after [FROG_S]. */
    var frogAge = 99.0; private set
    val frogThere get() = frogAge > FROG_S

    // ---- the ducklings
    class Ling(var x: Double) { var under = 0.0; var hit = 99.0; var gone = 0.0 }
    val lings = ArrayList<Ling>()
    val lingY = water - 0.07
    var lingRight = true; private set
    private var lingWait = 9.0

    fun step(d: Double, level: DuckLevel, feathers: Int) {
        t += d; flyAge += d; frogAge += d
        when (fly) {
            Fly.GONE -> if (flyAge > flyStay) {
                val left = rnd.nextBoolean()
                flyX = if (left) -0.2 else w + 0.2; flyY = water + 0.8; places = 5; dart()
            }
            Fly.HOVER -> { flyX += 0.05 * sin(t * 2.3) * d; flyY += 0.08 * sin(t * 3.1) * d; if (flyAge > flyStay) dart() }
            Fly.DART -> {
                val dx = toX - flyX; val dy = toY - flyY; val l = hypot(dx, dy); val go = DART * d
                if (abs(dx) > 0.02) flyRight = dx > 0
                if (l <= go) { flyX = toX; flyY = toY; flyAge = 0.0; if (places <= 0) { fly = Fly.GONE; flyStay = 9 + 9 * rnd.nextDouble() } else { fly = Fly.HOVER; flyStay = 1.5 + 1.1 * rnd.nextDouble() } }
                else { flyX += dx / l * go; flyY += dy / l * go }
            }
            Fly.DAZED -> { // spins down, catches itself above the water and makes off
                flyY = maxOf(water + 0.1, flyY - 0.55 * d); flyX += 0.25 * sin(flyAge * 9) * d
                if (flyAge > DAZED_S) { places = 0; dart() }
            }
        }
        // a row of three from one side to the other, once the thrower has found his aim
        if (lings.isEmpty()) {
            lingWait -= d
            if (lingWait <= 0 && (level != DuckLevel.LOG || feathers >= 3)) {
                lingRight = rnd.nextBoolean()
                for (k in 0 until 3) lings.add(Ling(if (lingRight) -0.2 - GAP * k else w + 0.2 + GAP * k))
            }
        } else {
            for (l in lings) {
                l.hit += d; l.under = maxOf(0.0, l.under - d); l.gone += d
                if (l.hit > 0.9) l.x += (if (lingRight) 1 else -1) * (0.19 + 0.03 * sin(l.gone * 2.2)) * d
            }
            if (lings.all { if (lingRight) it.x > w + 0.2 else it.x < -0.2 }) { lings.clear(); lingWait = (if (level == DuckLevel.POND) 9 else 14) + 8 * rnd.nextDouble() }
        }
    }

    private fun dart() {
        fly = Fly.DART; flyAge = 0.0
        if (places-- > 0) { toX = w * (0.12 + 0.76 * rnd.nextDouble()); toY = water + 0.45 + (minOf(top - 0.12, water + 1.15) - water - 0.45) * rnd.nextDouble() }
        else { places = 0; toX = if (flyX < w / 2) -0.3 else w + 0.3; toY = water + 1.1 }
    }

    /** What the ball struck here, if anything. Generous where points are won, strict where they are lost. */
    fun ball(bx: Double, by: Double): Extra? {
        val g = DuckWorld.BALL + DuckWorld.GRACE
        if ((fly == Fly.HOVER || fly == Fly.DART) && hypot(bx - flyX, by - flyY) < 0.065 + g + if (fly == Fly.DART) 0.10 else 0.02) { fly = Fly.DAZED; flyAge = 0.0; return Extra.DRAGONFLY }
        if (frogThere && hypot(bx - frogX, by - frogY - 0.08) < 0.08 + g) { frogAge = 0.0; return Extra.FROG }
        for (l in lings) if (l.under <= 0 && l.hit > 1.5 && hypot((bx - l.x) / 1.2, by - lingY - 0.07) < 0.07 + DuckWorld.BALL) { l.hit = 0.0; others(l); return Extra.DUCKLING }
        return null
    }

    /** A ball struck close by: the dragonfly is off, the ducklings are under. */
    fun near(bx: Double, by: Double) {
        if (fly == Fly.HOVER && hypot(bx - flyX, by - flyY) < 0.45) dart()
        for (l in lings) if (l.hit > 1.5 && l.under <= 0 && hypot(bx - l.x, by - lingY) < 0.4) l.under = LING_S
    }

    private fun others(but: Ling) { for (l in lings) if (l !== but) l.under = LING_S }

    companion object {
        const val DART = 1.5
        const val DAZED_S = 1.3
        const val FROG_S = 6.0
        /** A duckling stays under this long, s. */
        const val LING_S = 1.5
        const val GAP = 0.27
    }
}
