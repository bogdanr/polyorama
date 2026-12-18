package io.github.bogdanr.polyorama.core.audio

import io.github.bogdanr.polyorama.core.audio.AudioCare.Due
import io.github.bogdanr.polyorama.core.audio.AudioCare.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioCareTest {
    private val plex = "com.plexapp.android"

    /** Runs (time, playing, video) in order; what was due each time. */
    private fun run(vararg steps: Triple<Long, Boolean, String?>): List<Due> {
        var s = State()
        return steps.map { (t, playing, video) -> val (n, d) = AudioCare.due(s, t, playing, video); s = n; d }
    }

    @Test
    fun theMixerIsRaisedAtTheStartAndOnceMoreForTheWriter() {
        val d = run(Triple(1000, false, null), Triple(3000, false, null), Triple(60_000, false, null),
            Triple(61_000, false, null), Triple(63_000, false, null), Triple(200_000, false, null))
        assertEquals(listOf(true, false, false, true, false, false), d.map { it.system })
        assertTrue(d.all { it.feed == null })
    }

    @Test
    fun aVideoThatStartsGetsItsFeedAtOnceAndEvery15Seconds() {
        val d = run(Triple(0, false, null), Triple(100_000, true, plex), Triple(102_000, true, plex),
            Triple(114_000, true, plex), Triple(115_000, true, plex), Triple(117_000, true, plex))
        assertEquals(listOf(null, plex, null, null, plex, null), d.map { it.feed })
        // The system threads go with the feed: a restarted audioserver is caught within 15 s of a film.
        assertEquals(listOf(true, true, false, false, true, false), d.map { it.system })
    }

    @Test
    fun anotherVideoAppIsANewFeedAndASilentWallRunsNothing() {
        val d = run(Triple(0, false, null), Triple(100_000, true, plex), Triple(102_000, true, "com.netflix.ninja"),
            Triple(104_000, false, null), Triple(300_000, false, null))
        assertEquals(listOf(null, plex, "com.netflix.ninja", null, null), d.map { it.feed })
        assertFalse(d[3].any); assertFalse(d[4].any)
    }

    @Test
    fun soundThatStartsWithoutAVideoAppRaisesTheMixerOnly() {
        // A music app, a journey's song: the writer thread comes with the first sound.
        val d = run(Triple(0, false, null), Triple(100_000, true, null), Triple(102_000, true, null))
        assertEquals(listOf(Due(true, null), Due(true, null), Due(false, null)), d)
    }

    @Test
    fun theScriptNamesTheThreadsAndNeverTakesAStrangeName() {
        val s = AudioCare.script(Due(true, plex))
        assertTrue("pidof audioserver" in s && "pidof android.hardware.audio.service" in s)
        assertTrue("in AudioOut_*|writer) chrt -f -p \${t##*/} 3 " in s)
        assertTrue("pidof $plex" in s && "ExoPlayer:Playb*|MediaCodec_loop*" in s)
        assertTrue("pidof media.swcodec" in s && "*aac.decoder*" in s)
        assertFalse("avc" in s)
        val bad = AudioCare.script(Due(false, "x; reboot"))
        assertEquals("", bad)
        assertFalse(AudioCare.safePackage("a b")); assertFalse(AudioCare.safePackage("")); assertTrue(AudioCare.safePackage(plex))
    }
}
