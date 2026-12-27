package io.github.bogdanr.polyorama.core.cast

import io.github.bogdanr.polyorama.core.cast.CastSense.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CastSenseTest {
    private val me = "our-id"
    // The two launch bodies seen on walls on 2026-12-26 (codes made up).
    private val music = Dial.form("pairingCode=6f0c0a6e-1d2b&theme=cl&topic=music&dialLaunch=watch")!!
    private val video = Dial.form("pairingCode=6f0c0a6e-1d2b&theme=cl&dialLaunch=watch")!!

    private fun remote(what: String, id: String, app: String) =
        Lounge.Event(1, what, mapOf("id" to id, "app" to app, "name" to "Ana's phone", "user" to "Ana"))

    @Test fun theLaunchSaysMusicOrVideo() {
        val s = CastSense()
        assertEquals(Kind.VIDEO, s.verdict().first) // nothing known: never visuals over a film
        s.launch(music, null, null)
        assertEquals(Kind.MUSIC, s.verdict().first)
        s.launch(video, null, null)
        assertEquals(Kind.VIDEO, s.verdict().first)
        s.launch(video, null, "package:com.google.android.apps.youtube.music")
        assertEquals(Kind.MUSIC, s.verdict().first)
    }

    @Test fun nothingPrivateIsWritten() {
        val s = CastSense()
        val lines = s.launch(music, "agent\r\nx", null) +
            s.event(remote("remoteConnected", "secret-device-id", "android-phone"), me) +
            s.event(Lounge.Event(2, "loungeStatus", mapOf("devices" to
                """[{"id":"other-id","app":"x","name":"Bob's phone","deviceInfo":"{\"clientName\":\"ANDROID\",\"userName\":\"Bob\"}"}]""")), me)
        val all = lines.joinToString("\n")
        for (p in listOf("6f0c0a6e", "Ana", "Bob", "secret-device-id", "other-id")) assertFalse(p in all, "$p in $all")
        assertTrue("pairingCode(13)" in all && "topic=music" in all && "deviceInfo.clientName=ANDROID" in all, all)
        assertTrue(lines.none { '\n' in it || '\r' in it })
    }

    @Test fun aPhonesNameIsNotAClue() {
        val s = CastSense()
        s.event(Lounge.Event(1, "remoteConnected", mapOf("id" to "a", "app" to "android-phone", "name" to "Music room")), me)
        assertEquals(Kind.VIDEO, s.verdict().first)
    }

    @Test fun backToMusicWithoutALaunch() {
        // The owner's test of 2026-12-26: a song, a video from another app, a song again with no launch.
        val s = CastSense()
        s.launch(music, null, null)
        s.launch(video, null, null)
        assertEquals(Kind.VIDEO, s.verdict().first)
        s.event(remote("remoteConnected", "b", "youtube-music-android"), me)
        assertEquals(Kind.MUSIC, s.verdict().first)
    }

    @Test fun ourOwnRemoteAndTheTvAreNotPhones() {
        val s = CastSense()
        s.launch(music, null, null)
        s.event(remote("remoteConnected", me, "whatever"), me)
        s.event(remote("remoteConnected", "x", "polyorama"), me)
        s.event(Lounge.Event(1, "loungeStatus", mapOf("devices" to """[{"id":"tv","type":"LOUNGE_SCREEN","app":"tv"}]""")), me)
        assertEquals(Kind.MUSIC, s.verdict().first)
    }

    @Test fun theTrackSaysMusicAndTheNextOneIsJudgedAfresh() {
        val s = CastSense()
        s.launch(video, null, null)
        s.track("A song", "Someone - Topic", "", 200_000, true)
        assertEquals(Kind.MUSIC, s.verdict().first)
        s.track("A film", "Some channel", "", 6_000_000, true)
        assertEquals(Kind.VIDEO, s.verdict().first)
        s.event(Lounge.Event(1, "nowPlaying", mapOf("videoId" to "aqz-KE-bpKQ", "listId" to "RDAMVMaqz-KE-bpKQ")), me)
        assertEquals(Kind.MUSIC, s.verdict().first)
        s.event(Lounge.Event(2, "nowPlaying", mapOf("videoId" to "bqz-KE-bpKQ")), me)
        assertEquals(Kind.VIDEO, s.verdict().first)
    }

    @Test fun theSameThingIsWrittenOnce() {
        val s = CastSense()
        assertTrue(s.track("A", "B", null, 1000, true).isNotEmpty())
        assertTrue(s.track("A", "B", null, 1000, true).isEmpty())
        assertEquals(listOf("not playing"), s.track("A", "B", null, 1000, false))
        val e = Lounge.Event(1, "nowPlaying", mapOf("videoId" to "aqz-KE-bpKQ"))
        assertTrue(s.event(e, me).isNotEmpty())
        assertTrue(s.event(e, me).isEmpty())
    }

    @Test fun garbageIsHarmless() {
        val s = CastSense()
        s.event(Lounge.Event(1, "loungeStatus", mapOf("devices" to "[{oops")), me)
        s.event(Lounge.Event(1, "remoteConnected", emptyMap()), me)
        s.event(Lounge.Event(1, "nowPlaying", emptyMap()), me)
        assertEquals(Kind.VIDEO, s.verdict().first)
    }
}
