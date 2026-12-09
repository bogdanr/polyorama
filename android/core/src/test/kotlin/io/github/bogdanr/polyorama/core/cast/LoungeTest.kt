package io.github.bogdanr.polyorama.core.cast

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoungeTest {
    // As p6's lounge sent it on 2026-12-09 (shortened).
    private val bind = "2908\n[[0,[\"c\",\"EF9E2E9940C540D3\",\"\",8]]\n,[1,[\"S\",\"saL_LEdRmy6r8b28ekPqGgVu4\"]]\n" +
        ",[2,[\"loungeStatus\",{\"queueId\":\"RQ\",\"devices\":\"[{\\\"name\\\":\\\"YouTube on TV\\\",\\\"type\\\":\\\"LOUNGE_SCREEN\\\"}]\"}]]\n" +
        ",[3,[\"playlistModified\",{\"videoId\":\"aqz-KE-bpKQ\"}]]\n]\n"

    @Test fun bindAnswerGivesTheSession() {
        val r = Lounge.Reader()
        val ev = r.feed(bind)
        assertEquals(listOf("c", "S", "loungeStatus", "playlistModified"), ev.map { it.name })
        assertEquals("EF9E2E9940C540D3" to "saL_LEdRmy6r8b28ekPqGgVu4", Lounge.session(ev))
        assertTrue("YouTube on TV" in ev[2].args["devices"]!!)
        assertEquals(3, r.last)
    }

    @Test fun streamSplitAnywhereStillGivesEveryEventOnce() {
        val s = "52\n[[14,[\"onVolumeChanged\",{\"volume\":\"80\",\"muted\":\"false\"}]]\n]\n" +
            "60\n[[15,[\"onStateChange\",{\"state\":\"2\",\"currentTime\":\"75.8\"}]]\n,[16,[\"noop\"]]\n]\n"
        for (cut in 1 until s.length) {
            val r = Lounge.Reader()
            val ev = r.feed(s.substring(0, cut)) + r.feed(s.substring(cut))
            assertEquals(listOf("onVolumeChanged", "onStateChange", "noop"), ev.map { it.name }, "cut at $cut")
            assertEquals(16, r.last)
        }
    }

    @Test fun bracketsInsideStringsDoNotEndAChunk() {
        val ev = Lounge.Reader().feed("9\n[[7,[\"x\",{\"a\":\"]]}[\\\"\"}]]]\n")
        assertEquals(1, ev.size)
        assertEquals("]]}[\"", ev[0].args["a"])
    }

    @Test fun volumeEvents() {
        val ev = Lounge.Reader().feed("1\n[[8,[\"onVolumeChanged\",{\"volume\":\"20\",\"muted\":\"true\"}]],[9,[\"nowPlaying\",{}]]]")
        assertEquals(20 to true, Lounge.volume(ev[0]))
        assertNull(Lounge.volume(ev[1]))
        assertNull(Lounge.volume(Lounge.Event(1, "onVolumeChanged", mapOf("volume" to "x"))))
    }

    @Test fun garbageIsDroppedNotKept() {
        val r = Lounge.Reader()
        assertTrue(r.feed("<html>oops</html>").isEmpty())
        assertEquals(1, r.feed("1\n[[1,[\"noop\"]]]").size)
    }

    @Test fun screenFromGetScreen() {
        val s = assertNotNull(Lounge.screen("{\"screen\":{\"accessType\":\"permanent\",\"screenId\":\"345\",\"loungeToken\":\"AB-x\",\"name\":\"YouTube on TV\"}}"))
        assertEquals("345", s.id); assertEquals("AB-x", s.token)
        assertNull(Lounge.screen("{\"error\":1}"))
        assertNull(Lounge.screen("not json"))
    }

    private val N = Lounge.Rocker.NEUTRAL

    @Test fun rockerTurnsThePhonesMovesIntoRoomSteps() {
        val r = Lounge.Rocker()
        assertNull(r.report(100, false)) // the app's old level on joining: not the phone's choice
        assertEquals(N, r.recenter())
        assertNull(r.report(N, false)) // our own recenter coming back
        assertNull(r.report(N, false)) // the app repeats itself (two or three of each, seen on p3/p6)
        assertNull(r.recenter()) // already there
        val down = assertNotNull(r.report(N - 5, false))
        assertEquals(-5, down.delta); assertNull(down.muted)
        assertEquals(+10, assertNotNull(r.report(N + 5, false)).delta)
        assertEquals(N, r.recenter())
        assertNull(r.report(N, false))
        val mute = assertNotNull(r.report(N, true))
        assertEquals(0, mute.delta); assertEquals(true, mute.muted)
        assertEquals(false, assertNotNull(r.report(N, false)).muted)
        assertEquals(-N, assertNotNull(r.report(0, false)).delta) // slider dragged to the bottom
        assertTrue(N in 80..95) // the app's own cut stays under 2 dB, and two steps up fit above it
    }

    @Test fun rockerPhoneMovesWhileRecentering() {
        val r = Lounge.Rocker()
        r.report(N, false)
        assertEquals(-10, r.report(N - 10, false)!!.delta)
        assertEquals(N, r.recenter())
        // The phone moved again before our recenter arrived: still a step from where it was.
        assertEquals(-5, r.report(N - 15, false)!!.delta)
        assertNull(r.report(N, false)) // then ours lands
    }

    @Test fun refreshedToken() {
        val j = "{\"screens\":[{\"screenId\":\"a\",\"loungeToken\":\"T1\",\"expiration\":1},{\"screenId\":\"b\",\"loungeToken\":\"T2\"}]}"
        assertEquals("T2", Lounge.refreshed(j, "b")?.token)
        assertNull(Lounge.refreshed(j, "c"))
        assertNull(Lounge.refreshed("x", "a"))
    }

    @Test fun bindQueryCarriesTheSessionAndPoll() {
        val q = Lounge.bindQuery("tok/+", "dev", "rpc", "SID1" to "gs1", aid = 5, poll = true)
        assertTrue("loungeIdToken=tok%2F%2B" in q)
        assertTrue("SID=SID1" in q && "gsessionid=gs1" in q && "AID=5" in q && "TYPE=xmlhttp" in q && "RID=rpc" in q)
        assertTrue("SID" !in Lounge.bindQuery("t", "d", "1"))
    }
}
