package io.github.bogdanr.polyorama.core.apps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppMoveTest {
    private val id = "QyuKlGEKtY0"

    @Test fun theVideoIsFoundInWhatTheSessionSays() {
        assertEquals(id, AppMove.youtubeId(listOf(id)))
        assertEquals(id, AppMove.youtubeId(listOf(null, "", "https://i.ytimg.com/vi/$id/hqdefault.jpg")))
        assertEquals(id, AppMove.youtubeId(listOf("https://i.ytimg.com/vi_webp/$id/maxresdefault.webp")))
        assertEquals(id, AppMove.youtubeId(listOf("https://www.youtube.com/watch?v=$id&pp=ugUEEgJlbg%3D%3D")))
        assertEquals(id, AppMove.youtubeId(listOf("https://youtu.be/$id?t=12")))
        assertNull(AppMove.youtubeId(listOf("The Incredible Surface Finish", "https://example.org/a.jpg", null)))
        assertNull(AppMove.youtubeId(emptyList()))
    }

    @Test fun theLinkResumesALittleEarlier() {
        val hints = listOf("https://i.ytimg.com/vi/$id/hqdefault.jpg")
        assertEquals("https://www.youtube.com/watch?v=$id&t=117s", AppMove.link(AppMove.YOUTUBE_TV, hints, 120_500, 1_801_581))
        // Near the start and at the end the video starts over; an unknown length still resumes.
        assertEquals("https://www.youtube.com/watch?v=$id", AppMove.link(AppMove.YOUTUBE_TV, hints, 6_000, 1_801_581))
        assertEquals("https://www.youtube.com/watch?v=$id", AppMove.link(AppMove.YOUTUBE_TV, hints, 1_795_000, 1_801_581))
        assertEquals("https://www.youtube.com/watch?v=$id&t=57s", AppMove.link(AppMove.YOUTUBE_TV, hints, 60_000, 0))
        assertEquals(117_000L, AppMove.startMs("https://www.youtube.com/watch?v=$id&t=117s"))
        assertEquals(0L, AppMove.startMs("https://www.youtube.com/watch?v=$id"))
        // Another app, or nothing that names the video: no link, the app just opens there.
        assertNull(AppMove.link("com.plexapp.android", hints, 120_000, 0))
        assertNull(AppMove.link(AppMove.YOUTUBE_TV, listOf("a title"), 120_000, 0))
    }

    @Test fun aVideoIsLookedUpByNameAndTakenOnlyWhenItIsTheSame() {
        val page = "x\"videoRenderer\":{\"videoId\":\"$id\",\"thumbnail\"...\"videoRenderer\":{\"videoId\":\"ZPTFFPLOzCw\"," +
            "\"videoRenderer\":{\"videoId\":\"$id\",\"reelItemRenderer\":{\"videoId\":\"S5hjqZE2fDM\""
        assertEquals(listOf(id, "ZPTFFPLOzCw"), AppMove.searchIds(page))
        assertEquals(listOf(id), AppMove.searchIds(page, max = 1))
        assertTrue(AppMove.searchIds("no videos here").isEmpty())
        val timed = "\"videoRenderer\":{\"videoId\":\"$id\",\"x\":1,\"lengthText\":{\"accessibility\":{\"accessibilityData\":{\"label\":\"30 minutes, 2 seconds\"}},\"simpleText\":\"30:02\"}," +
            "\"videoRenderer\":{\"videoId\":\"ZPTFFPLOzCw\",\"y\":2},\"videoRenderer\":{\"videoId\":\"S5hjqZE2fDM\",\"lengthText\":{\"simpleText\":\"1:02:03\"}"
        assertEquals(listOf(AppMove.Found(id, 1_802_000), AppMove.Found("ZPTFFPLOzCw", 0), AppMove.Found("S5hjqZE2fDM", 3_723_000)), AppMove.searchVideos(timed))
        // An advert has the video's title and its own length.
        assertFalse(AppMove.advert(1_801_581, 1_802_000))
        assertTrue(AppMove.advert(31_021, 1_802_000))
        assertFalse(AppMove.advert(31_021, 0))
        assertEquals("https://www.youtube.com/results?search_query=A+%26+B+Chan", AppMove.searchUrl("A & B", "Chan"))
        assertTrue(AppMove.same("The  Surface Finish ", "clickspring", "The Surface Finish", "Clickspring"))
        assertTrue(AppMove.same("The Surface Finish", "whoever", "The Surface Finish", null))
        assertFalse(AppMove.same("The Surface Finish 2", "Clickspring", "The Surface Finish", "Clickspring"))
        assertFalse(AppMove.same("The Surface Finish", "Another", "The Surface Finish", "Clickspring"))
        assertFalse(AppMove.same("", "", "", null))
    }

    @Test fun onlyOurOwnLinksAreOpened() {
        assertTrue(AppMove.accepts(AppMove.YOUTUBE_TV, "https://www.youtube.com/watch?v=$id&t=117s"))
        assertTrue(AppMove.accepts(AppMove.YOUTUBE_TV, "https://www.youtube.com/watch?v=$id"))
        assertFalse(AppMove.accepts(AppMove.YOUTUBE_TV, "https://evil.example/watch?v=$id"))
        assertFalse(AppMove.accepts(AppMove.YOUTUBE_TV, "intent://x#Intent;end"))
        assertFalse(AppMove.accepts("com.plexapp.android", "https://www.youtube.com/watch?v=$id"))
    }
}
