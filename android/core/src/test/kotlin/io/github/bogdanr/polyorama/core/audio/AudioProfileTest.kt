package io.github.bogdanr.polyorama.core.audio

import io.github.bogdanr.polyorama.core.audio.AudioProfile.Input
import io.github.bogdanr.polyorama.core.audio.AudioProfile.Kind
import io.github.bogdanr.polyorama.core.audio.AudioProfile.State
import kotlin.test.Test
import kotlin.test.assertEquals

class AudioProfileTest {
    /** Steps every 2 s; (video in front, ours in front, sound) per step. The change asked at each step. */
    private fun run(current: Kind?, vararg steps: Triple<Boolean, Boolean, Boolean>, s0: State = State()): List<Kind?> {
        var s = s0; var cur = current
        return steps.mapIndexed { n, (video, ours, sound) ->
            val (next, go) = AudioProfile.step(s, Input(100_000L + n * 2000L, cur, video, ours, sound))
            s = next; if (go != null) cur = go
            go
        }
    }
    private val plexMenu = Triple(true, false, false)
    private val film = Triple(true, false, true)
    private val launcher = Triple(false, true, false)

    @Test
    fun plexOpenedInSilenceGetsTheFilmProfileOnce() {
        assertEquals(listOf(null, null, Kind.FILM, null, null, null), run(Kind.LOW, plexMenu, plexMenu, plexMenu, plexMenu, film, film))
    }

    @Test
    fun withAUsbSoundCardNothingIsEverChanged() {
        var s = State()
        val asked = (0 until 40).map { n ->
            // Plex's menu, then our launcher, in silence throughout: every reason there is for a change.
            val (next, go) = AudioProfile.step(s, Input(100_000L + n * 2000L, Kind.LOW, videoFront = n < 20, oursFront = n >= 20, sound = false, usbOut = true))
            s = next; go
        }
        assertEquals(List(40) { null }, asked)
        // The card unplugged: the wish counts again, after its own settle time.
        val later = (40 until 46).map { n ->
            val (next, go) = AudioProfile.step(s, Input(100_000L + n * 2000L, Kind.FILM, videoFront = false, oursFront = true, sound = false))
            s = next; go
        }
        assertEquals(listOf(null, null, Kind.LOW, null, null, null), later)
    }

    @Test
    fun aFilmThatAlreadyPlaysIsNeverInterrupted() {
        assertEquals(List(8) { null }, run(Kind.LOW, *Array(8) { film }))
    }

    @Test
    fun silenceMustLastFourSecondsAfterTheSoundStops() {
        // A pause in the film: the output goes to standby 2 s after the last sound.
        assertEquals(listOf(null, null, null, null, Kind.FILM), run(Kind.LOW, film, film, plexMenu, plexMenu, plexMenu))
    }

    @Test
    fun backOnTheLauncherLowLatencyReturnsButNotWithin30SecondsOfTheLastChange() {
        val r = run(Kind.LOW, plexMenu, plexMenu, plexMenu, *Array(20) { launcher })
        assertEquals(Kind.FILM, r[2])
        // changed at step 2; the launcher from step 3; 30 s later is step 17
        assertEquals(17, r.indexOf(Kind.LOW))
        assertEquals(2, r.count { it != null })
    }

    @Test
    fun ourOwnSoundKeepsTheProfileAndAnotherAppLeavesItAlone() {
        val ambient = Triple(false, true, true)
        assertEquals(List(6) { null }, run(Kind.FILM, *Array(6) { ambient }))
        val music = Triple(false, false, false) // a music app in front, silent
        assertEquals(List(6) { null }, run(Kind.LOW, *Array(6) { music }))
        assertEquals(List(6) { null }, run(Kind.FILM, *Array(6) { music }))
    }

    @Test
    fun anUnknownProfileIsNeverChanged() {
        assertEquals(List(6) { null }, run(null, *Array(6) { plexMenu }))
    }
}
