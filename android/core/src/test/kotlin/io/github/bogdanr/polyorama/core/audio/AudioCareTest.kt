package io.github.bogdanr.polyorama.core.audio

import io.github.bogdanr.polyorama.core.audio.AudioCare.Due
import io.github.bogdanr.polyorama.core.audio.AudioCare.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioCareTest {
    /** As p3 printed it under a Plex film (2026-12-20), with one of ours and two that do not count added. */
    private val players = """
  players:
(not logged)  AudioPlaybackConfiguration piid:79 deviceId:0 type:android.media.SoundPool u/pid:1000/456 state:idle attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION content=CONTENT_TYPE_SONIFICATION flags=0x800 tags= bundle=null sessionId:0 mutedState:none
  AudioPlaybackConfiguration piid:10255 deviceId:14 type:android.media.AudioTrack u/pid:10092/2198 state:STATE attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MOVIE flags=0xA00 tags= bundle=null sessionId:681 mutedState:none  FormatInfo{isSpatialized=false}
  AudioPlaybackConfiguration piid:10263 deviceId:14 type:android.media.AudioTrack u/pid:10089/14548 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x800 tags= bundle=null sessionId:689 mutedState:none
  AudioPlaybackConfiguration piid:10270 deviceId:0 type:android.media.SoundPool u/pid:10092/2198 state:idle attr:AudioAttributes: usage=USAGE_MEDIA
  AudioPlaybackConfiguration piid:10271 deviceId:0 type:android.media.MediaPlayer u/pid:10101/900 state:released attr:AudioAttributes: usage=USAGE_MEDIA
  ducked players piids:
"""

    @Test
    fun aPlayerOfAnotherAppCountsWhateverItDoes() {
        // Started, paused, and created but not started yet (a film still loading): all hold a track.
        for (state in listOf("started", "paused", "idle", "stopped")) {
            assertEquals(listOf(AudioCare.Player(10092, 2198, "AudioTrack", state)), AudioCare.otherPlayers(players.replace("STATE", state), ownUid = 10089), state)
        }
    }

    @Test
    fun oursTheSystemsShortSoundsAndReleasedPlayersDoNotCount() {
        assertEquals(emptyList(), AudioCare.otherPlayers(players.replace("STATE", "released"), ownUid = 10089))
        assertEquals(emptyList(), AudioCare.otherPlayers("", ownUid = 10089))
        assertEquals(2, AudioCare.otherPlayers(players.replace("STATE", "paused"), ownUid = 1).size, "seen from another app, ours counts")
    }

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
        assertTrue("in AudioOut_*|writer) chrt -R -f -p \${t##*/} 3 " in s)
        // What a raised thread starts (the downloader, the demuxer) must not be real-time: it starves the video decoder.
        assertFalse("chrt -f" in s); assertEquals(4, Regex("chrt -R -f").findAll(s).count())
        assertTrue("pidof $plex" in s && "ExoPlayer:Playb*|MediaCodec_loop*" in s)
        assertTrue("pidof media.swcodec" in s && "*aac.decoder*" in s)
        assertFalse("avc" in s)
        val bad = AudioCare.script(Due(false, "x; reboot"))
        assertEquals("", bad)
        assertFalse(AudioCare.safePackage("a b")); assertFalse(AudioCare.safePackage("")); assertTrue(AudioCare.safePackage(plex))
    }

    @Test
    fun theUsbPortsGetTheirTurnAtTheMemoryByName() {
        assertTrue(AudioCare.USB_MEMORY in AudioCare.script(Due(true, null)))
        assertFalse("nsi-pmu" in AudioCare.script(Due(false, plex)))
        // Run for real on a copy of p3's file: only the USB ports still under 3 are written, by their number.
        val dir = java.nio.file.Files.createTempDirectory("nsi").toFile()
        try {
            val f = java.io.File(dir, "hwmon0/port_prio").apply { parentFile.mkdirs() }
            f.writeText("master[ 3]:ve       read_prio:2 write_prio:2\nmaster[ 9]:usb0     read_prio:0 write_prio:0\n" +
                "master[14]:usb1     read_prio:3 write_prio:3\nmaster[15]:usb2     read_prio:0 write_prio:0\n")
            val sh = AudioCare.USB_MEMORY.replace("/sys/class/nsi-pmu", dir.path).replace("> \$P", ">> ${dir.path}/out")
            val p = ProcessBuilder("sh", "-c", sh).redirectErrorStream(true).start()
            assertEquals("", p.inputStream.bufferedReader().readText()); assertEquals(0, p.waitFor())
            assertEquals(listOf("9 3 3", "15 3 3"), java.io.File(dir, "out").readLines())
        } finally { dir.deleteRecursively() }
    }
}
