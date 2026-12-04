package io.github.bogdanr.polyorama.core.lamp

import io.github.bogdanr.polyorama.core.lamp.VideoDark.Input
import io.github.bogdanr.polyorama.core.lamp.VideoDark.State
import io.github.bogdanr.polyorama.core.lamp.VideoDark.Step
import kotlin.test.Test
import kotlin.test.assertEquals

class VideoDarkTest {
    private val yt = "com.google.android.youtube.tv"
    private fun i(t: Long, active: Boolean = true, lit: Boolean = true, app: Boolean = true, playing: String? = yt,
                  open: Boolean = true, picker: Boolean = false, others: Boolean = true) =
        Input(t, active, lit, app, playing, open, picker, others)

    /** Runs the inputs in order from [s0]; the last state and the steps taken. */
    private fun run(s0: State, inputs: List<Input>): Pair<State, List<Step>> {
        var s = s0
        val steps = inputs.map { val (n, st) = VideoDark.step(s, it); s = n; st }
        return s to steps
    }

    private val dark = State(0, 5000, dark = true, heldMs = 5000, openMs = 5000)

    @Test
    fun everyStepSendsAWordTheOtherWallsTakeBack() {
        // VD1 sent "darken" (the enum's name) and every wall answered do=dark|hold|wake: nothing went dark.
        for (s in listOf(Step.DARKEN, Step.HOLD, Step.WAKE)) assertEquals(s, Step.of(s.word))
        assertEquals(Step.DARKEN, Step.of("darken")) // a wall still on VD1 sends this
        assertEquals(null, Step.of("none")); assertEquals(null, Step.of(null)); assertEquals(null, Step.of(""))
    }

    @Test
    fun fiveSecondsOfVideoOnTheActiveWallDarkenTheOthersOnce() {
        val (s, steps) = run(State(), (0..8).map { i(it * 1000L) })
        assertEquals(listOf(Step.NONE, Step.NONE, Step.NONE, Step.NONE, Step.NONE, Step.DARKEN, Step.NONE, Step.NONE, Step.NONE), steps)
        assertEquals(true, s.dark)
    }

    @Test
    fun bufferingBetweenReadsKeepsTheCount() {
        // p3 2026-12-04: YouTube read playing / nothing playing every 2 s for its first 20 s.
        val flicker = (0..6).map { k -> i(k * 2000L, playing = if (k % 2 == 1) null else yt) }
        val (s, steps) = run(State(), flicker)
        // Dark at the first playing read past five seconds (8 s), not after a steady five seconds.
        assertEquals(listOf(Step.NONE, Step.NONE, Step.NONE, Step.NONE, Step.DARKEN, Step.NONE, Step.NONE), steps)
        assertEquals(true, s.dark)
    }

    @Test
    fun musicOrAnotherWallOrOurOwnScreenNeverDarken() {
        for (inp in listOf(
            { t: Long -> i(t, playing = "com.google.android.apps.youtube.music") }, // a journey's song
            { t: Long -> i(t, active = false) },
            { t: Long -> i(t, others = false) }, // alone in the room
            { t: Long -> i(t, app = false) },
            { t: Long -> i(t, lit = false) },
            { t: Long -> i(t, picker = true) },
        )) assertEquals(false, run(State(), (0..20).map { inp(it * 1000L) }).first.dark)
        // A pause longer than a blip before the five seconds starts the count again.
        val (s, _) = run(State(), listOf(i(0), i(3000), i(4000, playing = null), i(9000, playing = null), i(10_000), i(12_000)))
        assertEquals(false, s.dark)
    }

    @Test
    fun pausedOrBetweenVideosStaysDarkAndTheLeaseIsRenewed() {
        assertEquals(Step.NONE, VideoDark.step(dark, i(20_000, playing = null)).step) // paused: still dark
        assertEquals(Step.HOLD, VideoDark.step(dark, i(35_000)).step)
        // One video ends, the next is chosen: no session for a while, the room stays dark and held.
        val (s, steps) = run(dark, (1..11).map { i(5000 + it * 10_000L, playing = null, open = false) }) // to 115 s
        assertEquals(true, s.dark); assertEquals(listOf(Step.HOLD, Step.HOLD, Step.HOLD), steps.filter { it != Step.NONE })
        // A wall dropping out of the room for a moment (a restart, the Wi-Fi) doesn't light it.
        assertEquals(true, VideoDark.step(dark, i(6000, others = false)).state.dark)
        // No video for two minutes with the app still in front: the room lights.
        val (s2, st2) = run(dark, listOf(i(60_000, playing = null, open = false), i(125_000, playing = null, open = false)))
        assertEquals(Step.WAKE, st2.last()); assertEquals(false, s2.dark)
        assertEquals("no video for 120 s", VideoDark.step(dark, i(125_000, playing = null, open = false)).why)
    }

    @Test
    fun upLeavingOrTheRemoteMovingWakesWithWhy() {
        fun wake(inp: Input) = VideoDark.step(dark, inp).let { it.step to it.why }
        assertEquals(Step.WAKE to "wall picker", wake(i(6000, picker = true)))       // Up held
        assertEquals(Step.WAKE to "left the app", wake(i(6000, app = false)))        // Home
        assertEquals(Step.WAKE to "the remote moved", wake(i(6000, active = false)))
        // This wall's own lamp went off: nothing to wake, the others' lease runs out by itself.
        val (s, st) = VideoDark.step(dark, i(6000, lit = false, app = false))
        assertEquals(Step.NONE to false, st to s.dark)
        // After Up the count starts again: dark once more five seconds after the picker closed.
        val (s2, steps) = run(State(), listOf(i(0, picker = true), i(1000), i(6000)))
        assertEquals(listOf(Step.NONE, Step.NONE, Step.DARKEN), steps); assertEquals(true, s2.dark)
    }
}
