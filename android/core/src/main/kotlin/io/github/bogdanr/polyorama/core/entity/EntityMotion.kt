package io.github.bogdanr.polyorama.core.entity

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Where the entity is in a conversation (plan entity-v1). */
enum class EntityState(val id: String) {
    HIDDEN("hidden"), SUMMON("summon"), LISTEN("listen"), THINK("think"), SPEAK("speak"), DISMISS("dismiss");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/**
 * How the entity moves (plan entity-v1, "The stage"), the same for every avatar: from the
 * conversation's [state] and what is heard and said, one [Pose] per frame. Pure and time-driven
 * (seconds, any clock), so tests step it without a wall.
 * - summon: the veil dims the wall, the avatar grows in and closes up ([SUMMON_S]), then listens;
 * - listen: it swells with the voice it hears (fast attack, no lag the eye can see) and leans toward it;
 * - think: a slow orbiting pulse, droplets drawn in, its opening ajar;
 * - speak: it swells with its own voice and a bulge runs round on each syllable;
 * - dismiss: it opens and shrinks away, the veil lifts ([DISMISS_S]), then hidden.
 * Nothing changes in a single frame: every value eases.
 */
class EntityMotion {
    /** One frame: [presence] 0..1 (fade), [veil] 0..1 black over the wall, [zoom] size, the ring's
     *  [breath] 0..1, [tension] 0..1.2, [sync] 0..1 (closed), [leanAt] rad from the top and [lean]
     *  0..1, [beat] true on a frame where a bulge should set off, [spray] droplets to send in now. */
    data class Pose(
        val presence: Float, val veil: Float, val zoom: Float,
        val breath: Double, val tension: Double, val sync: Double,
        val leanAt: Double, val lean: Double, val beat: Boolean, val spray: Int,
        /** For the drawn avatars (Red Eye, Abyss): [pulse] 1 at a beat, decaying; [think] 0..1 how
         *  much it is thinking; [arrive] 0..1, slower than [presence] (rising in, sinking away);
         *  [tool] 0..1 through a tool's ripple, -1 none; [heard], [said] the voices 0..1. */
        val pulse: Double = 0.0, val think: Double = 0.0, val arrive: Double = 0.0,
        val tool: Double = -1.0, val heard: Double = 0.0, val said: Double = 0.0,
        /** The state this pose is in and how long it has been in it (s): the gods' rituals are timelines. */
        val state: EntityState = EntityState.HIDDEN, val age: Double = 0.0,
    )

    private var summonS = SUMMON_S
    private var dismissS = DISMISS_S
    private var ritual = false

    /**
     * How long this avatar's summon and dismissal take. A [ritual] (the drawn gods, E5b) stays fully
     * present while it leaves (its own look puts its lights out in order) and fades only at the end;
     * otherwise (Mercury) it fades and shrinks as before. Set before [set] SUMMON.
     */
    fun timing(summon: Double, dismiss: Double, ritual: Boolean) { summonS = summon; dismissS = dismiss; this.ritual = ritual }

    var state = EntityState.HIDDEN; private set
    private var since = 0.0
    private var now = 0.0
    // what is shown, eased
    private var presence = 0.0
    private var veil = 0.0
    private var zoom = ZOOM_FROM
    private var breath = 0.0
    private var tension = 0.0
    private var sync = 0.0
    private var lean = 0.0
    private var leanAt = 0.0
    private var pulse = 0.0
    private var think = 0.0
    private var arrive = 0.0
    // inputs
    private var inLevel = 0.0
    private var inAt = -1.0
    private var dirWanted = Double.NaN
    private var outLevel = 0.0
    private var outAt = -1.0
    private var syllables = 0
    private var toolAt = -10.0
    private var nextThinkBeat = 0.0
    private var sprayed = false
    private var lastBeat = -10.0

    /** Moves to [s] at [t]; summon from anywhere but showing, dismiss only when showing. */
    fun set(s: EntityState, t: Double) {
        if (s == state) return
        if (s == EntityState.SUMMON && state != EntityState.HIDDEN && state != EntityState.DISMISS) return
        if (s == EntityState.DISMISS && state == EntityState.HIDDEN) return
        state = s; since = t
        if (s == EntityState.SUMMON) sprayed = false
        if (s == EntityState.THINK) nextThinkBeat = t + 0.2
    }

    /** The voice it hears, [level] 0..1, from [dir] (radians clockwise from the top of the wall; NaN unknown). */
    fun hear(level: Double, dir: Double, t: Double) { inLevel = level.coerceIn(0.0, 1.0); inAt = t; if (!dir.isNaN()) dirWanted = dir }

    /** Its own voice, [level] 0..1 (the PCM it plays). */
    fun voice(level: Double, t: Double) { outLevel = level.coerceIn(0.0, 1.0); outAt = t }

    /** A syllable onset in its own voice. */
    fun syllable() { syllables++ }

    /** A tool did something (lights on): a ripple outward. */
    fun tool(t: Double) { toolAt = t }

    val showing get() = state != EntityState.HIDDEN

    fun step(t: Double): Pose {
        val dt = (t - now).coerceIn(0.0, 0.1)
        now = t
        val age = t - since
        if (state == EntityState.SUMMON && age >= summonS) set(EntityState.LISTEN, t)
        if (state == EntityState.DISMISS && age >= dismissS) { state = EntityState.HIDDEN; since = t; presence = 0.0; veil = 0.0; zoom = ZOOM_FROM; arrive = 0.0; think = 0.0; pulse = 0.0 }
        // inputs go quiet when nothing feeds them (a dropped stream must not freeze a swell)
        val heard = if (t - inAt < 0.25) inLevel else 0.0
        val said = if (t - outAt < 0.25) outLevel else 0.0

        var wPresence = 1.0; var wVeil = VEIL; var wZoom = 1.0
        var wBreath = 0.15; var wTension = 0.0; var wSync = 1.0; var wLean = 0.0
        var beat = false; var spray = 0
        when (state) {
            EntityState.HIDDEN -> { wPresence = 0.0; wVeil = 0.0; wZoom = ZOOM_FROM; wSync = 0.0 }
            EntityState.SUMMON -> {
                if (!sprayed) { sprayed = true; spray = 8 }
                wSync = min(1.0, age / summonS)
            }
            EntityState.LISTEN -> {
                wBreath = 0.15 + 0.6 * heard
                if (!dirWanted.isNaN()) { wLean = 0.25 + 0.75 * heard }
                wSync = 1.0
            }
            EntityState.THINK -> {
                // a calm orbit: a bulge every 0.9 s, the opening ajar, droplets coming in now and then
                wBreath = 0.3 + 0.15 * sin(age * 2.2); wSync = 0.55
                if (t >= nextThinkBeat) { beat = true; nextThinkBeat = t + THINK_BEAT_S; if ((age / THINK_BEAT_S).toInt() % 3 == 0) spray = 1 }
            }
            EntityState.SPEAK -> { wBreath = 0.2 + 0.5 * said; wSync = 1.0 }
            EntityState.DISMISS -> if (ritual) {
                // the god puts its own lights out; the stage fades only at the very end, the wall back last
                wPresence = if (age < dismissS * RITUAL_FADE) 1.0 else 0.0
                wVeil = if (age < dismissS * RITUAL_VEIL) VEIL else 0.0
                wSync = 0.0
            } else { wPresence = 0.0; wVeil = 0.0; wZoom = ZOOM_FROM; wSync = 0.0 }
        }
        // a bulge per syllable, but never more than one every [BEAT_MIN_S]: overlapping bulges break the
        // chrome's reflections into fragments (seen on p1, 2026-11-06)
        if (syllables > 0) { syllables = 0; if (state == EntityState.SPEAK && t - lastBeat >= BEAT_MIN_S) beat = true }
        // a tool's ripple: a swell and a bulge. No lobes ([Pose.tension] stays 0 for now): on the chrome
        // ring they break the reflections into fragments (p1, 2026-11-06); avatars that suit them use it
        val ta = t - toolAt
        if (ta in 0.0..TOOL_S) { wBreath = max(wBreath, 0.85 * sin(Math.PI * ta / TOOL_S)); if (ta < dt + 1e-9) beat = true }

        if (beat) lastBeat = t
        presence = ease(presence, wPresence, dt, if (wPresence > presence) FADE_IN_S else FADE_OUT_S)
        veil = ease(veil, wVeil, dt, if (wVeil > veil) VEIL_IN_S else VEIL_OUT_S)
        if (abs(wVeil - veil) < 0.004) veil = wVeil // the ease never arrives: the last 1 % of the wall would stay
        zoom = ease(zoom, wZoom, dt, if (wZoom > zoom) FADE_IN_S else FADE_OUT_S)
        // voice: fast up, slower down (no visible lag, no flicker)
        breath = ease(breath, wBreath, dt, if (wBreath > breath) 0.05 else 0.22)
        tension = ease(tension, wTension, dt, if (wTension > tension) 0.08 else 0.5)
        sync = ease(sync, wSync, dt, 0.35)
        lean = ease(lean, wLean, dt, 0.25)
        if (!dirWanted.isNaN()) leanAt += wrap(dirWanted - leanAt) * (1 - exp(-dt / 0.3))
        pulse = if (beat) 1.0 else pulse * exp(-dt / PULSE_S)
        think = ease(think, if (state == EntityState.THINK) 1.0 else 0.0, dt, 0.3)
        val away = state == EntityState.HIDDEN || state == EntityState.DISMISS
        arrive = ease(arrive, if (away) 0.0 else 1.0, dt, if (away) ARRIVE_OUT_S else ARRIVE_IN_S)
        val tool = if (ta in 0.0..TOOL_RIPPLE_S) ta / TOOL_RIPPLE_S else -1.0
        return Pose(presence.toFloat(), veil.toFloat(), zoom.toFloat(), breath, tension, sync, leanAt, lean, beat, spray,
            pulse, think, arrive, tool, heard, said, state, t - since)
    }

    private fun ease(v: Double, to: Double, dt: Double, tau: Double) = v + (to - v) * (1 - exp(-dt / tau))

    companion object {
        const val SUMMON_S = 1.4
        const val DISMISS_S = 1.2
        const val FADE_IN_S = 0.32
        const val FADE_OUT_S = 0.28
        /** Full black: nothing of the wall (a menu, a scene) shows behind the entity. */
        const val VEIL = 1.0
        const val VEIL_IN_S = 0.25
        const val VEIL_OUT_S = 0.35
        const val ZOOM_FROM = 0.55
        const val THINK_BEAT_S = 0.9
        const val TOOL_S = 0.9
        const val BEAT_MIN_S = 0.45
        const val PULSE_S = 0.22
        const val RITUAL_FADE = 0.72
        const val RITUAL_VEIL = 0.6
        const val ARRIVE_IN_S = 0.4
        const val ARRIVE_OUT_S = 0.35
        const val TOOL_RIPPLE_S = 1.6

        fun wrap(a: Double): Double { var x = a % (2 * Math.PI); if (x > Math.PI) x -= 2 * Math.PI; if (x < -Math.PI) x += 2 * Math.PI; return x }
    }
}
