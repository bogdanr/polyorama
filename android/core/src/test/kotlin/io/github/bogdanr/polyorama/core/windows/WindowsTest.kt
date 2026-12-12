package io.github.bogdanr.polyorama.core.windows

import io.github.bogdanr.polyorama.core.mood.MiniJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ferestre / Windows (plan camera-windows v1): sources, windows on a wall, their geometry and where streams come from. */
class WindowsTest {
    private val cam = Source("backyard", "Backyard", "rtsp://nvr.lan:8554/backyard", main = "rtsp://nvr.lan:8554/backyard_main",
        still = "http://nvr.lan:5000/api/backyard/latest.jpg?h=360", origin = Origin.NVR, nvr = "backyard")

    @Test fun aSourceAndAWallSurviveTheDocument() {
        val s = cam.copy(steps = listOf(Step("https://relay.example/ses?cmd=init&oid=X", mapOf("sid" to "session.id"))), sound = false)
        assertEquals(s, Windows.source(Windows.encode(s)))
        val panes = listOf(Pane("backyard", -0.4, 0.1, 0.45, 0.6, Style.PVC), Pane("maui", 0.5, 0.0, 0.3, 0.4, Style.MONITOR, sound = false, quality = Quality.SUB))
        assertEquals(panes, Windows.panes(Windows.encode(panes)))
    }

    @Test fun badEntriesAreDroppedNotFatal() {
        assertNull(Windows.source("{not json"))
        assertNull(Windows.source("""{"id":"Bad Id","url":"rtsp://x/y"}"""))
        assertNull(Windows.source("""{"id":"ok","url":"file:///etc/passwd"}"""), "only rtsp and http(s)")
        assertEquals("ok", Windows.source("""{"id":"ok","url":"https://cdn.example/live.m3u8"}""")?.name, "the id names it when it has no name")
        val many = (1..9).joinToString(",", "[", "]") { """{"source":"c$it","x":5,"w":0.01}""" }
        val got = Windows.panes(many)
        assertEquals(Windows.MAX_PANES, got.size)
        assertEquals(1.0, got[0].x, "clamped into the picture")
        assertEquals(Windows.MIN_SIZE, got[0].w)
        assertEquals(emptyList(), Windows.panes("""[{"x":0}]"""), "a window needs its camera")
    }

    @Test fun passwordsNeverReachThePage() {
        assertEquals("rtsp://admin:***@cam.lan:554/Streaming/Channels/102/", Windows.redact("rtsp://admin:hunter2@cam.lan:554/Streaming/Channels/102/"))
        assertEquals("https://cdn.example/a.m3u8?wmsAuthSign=***&q=1", Windows.redact("https://cdn.example/a.m3u8?wmsAuthSign=abc&q=1"))
        assertEquals("rtsp://nvr.lan:8554/backyard", Windows.redact("rtsp://nvr.lan:8554/backyard"))
        val stored = "rtsp://admin:hunter2@cam.lan:554/x"
        assertEquals(stored, Windows.keep(Windows.redact(stored), stored), "saved back from the page: the stored password stays")
        assertEquals("rtsp://cam.lan/new", Windows.keep("rtsp://cam.lan/new", stored), "a new address replaces it")
        assertFalse("hunter2" in Windows.encode(Windows.redacted(cam.copy(url = stored, main = stored))))
    }

    @Test fun slugsAreUnique() {
        assertEquals("front-yard", Windows.slug("Front yard"))
        assertEquals("curte-spate", Windows.slug("Curte spate"))
        assertEquals("ploiesti", Windows.slug("Ploiești"))
        assertEquals("backyard-2", Windows.slug("backyard", setOf("backyard")))
        assertEquals("camera", Windows.slug("***"))
    }

    @Test fun theVideoCoversTheGlassRoundItsMiddle() {
        // 16:9 video in a square glass: a centred vertical band of it.
        val c = PaneFit.cover(1920, 1080, 500.0, 500.0)
        assertEquals(0.5 - 0.28125, c[0], 1e-9); assertEquals(0.5 + 0.28125, c[2], 1e-9)
        assertEquals(0.0, c[1]); assertEquals(1.0, c[3])
        // 4:3 video in a wide glass: a centred horizontal band.
        val d = PaneFit.cover(640, 480, 1600.0, 600.0)
        assertEquals(0.0, d[0]); assertEquals(1.0, d[2])
        assertEquals(0.25, d[1], 1e-9); assertEquals(0.75, d[3], 1e-9)
        assertEquals(listOf(0.0, 0.0, 1.0, 1.0), PaneFit.cover(0, 0, 10.0, 10.0).toList(), "size unknown yet: all of it")
    }

    @Test fun aWindowsPlaceOnTheWall() {
        val r = PaneFit.rect(Pane("a", x = -0.5, y = 0.0, w = 0.25, h = 0.5), 1920, 1080)
        assertEquals(480.0 - 240.0, r.l, 1e-9); assertEquals(480.0 + 240.0, r.r, 1e-9)
        assertEquals(270.0, r.b, 1e-9); assertEquals(810.0, r.t, 1e-9)
        val g = PaneFit.glass(Pane("a", style = Style.PVC), r, 1920)
        assertTrue(g.w < r.w && g.h < r.h, "the frame takes its profile")
        assertEquals(2, PaneFit.sashes(PaneFit.Rect(0.0, 0.0, 800.0, 400.0)))
        assertEquals(1, PaneFit.sashes(PaneFit.Rect(0.0, 0.0, 400.0, 500.0)))
        // Full screen: the whole picture, no frame, whatever its stored place.
        val full = Pane("a", x = 0.7, w = 0.2, style = Style.FULL)
        val f = PaneFit.rect(full, 1920, 1080)
        assertEquals(listOf(0.0, 0.0, 1920.0, 1080.0), listOf(f.l, f.b, f.r, f.t))
        assertEquals(f, PaneFit.glass(full, f, 1920))
        assertEquals(full, Windows.panes(Windows.encode(listOf(full))).single())
    }

    @Test fun theSmallStreamUnlessTheWindowIsBiggerThanIt() {
        val p = Pane("backyard")
        assertFalse(PaneFit.useMain(p, hasMain = true, glassW = 600.0, subW = 640))
        assertTrue(PaneFit.useMain(p, hasMain = true, glassW = 960.0, subW = 640))
        assertFalse(PaneFit.useMain(p, hasMain = false, glassW = 960.0, subW = 640), "no main stream: the small one")
        assertFalse(PaneFit.useMain(p, hasMain = true, glassW = 960.0, subW = 0), "its size not known yet")
        assertTrue(PaneFit.useMain(p.copy(quality = Quality.MAIN), true, 10.0, 640))
        assertFalse(PaneFit.useMain(p.copy(quality = Quality.SUB), true, 4000.0, 640))
    }

    @Test fun oneVoicePerWall() {
        val sources = mapOf("a" to cam.copy(id = "a"), "b" to cam.copy(id = "b"), "mute" to cam.copy(id = "mute", sound = false))
        val panes = listOf(Pane("a", w = 0.3, h = 0.3), Pane("b", w = 0.5, h = 0.5), Pane("mute", w = 0.9, h = 0.9))
        assertEquals(1, PaneFit.voice(panes, sources), "the biggest one with sound")
        assertEquals(0, PaneFit.voice(listOf(panes[0], panes[1].copy(sound = false)), sources))
        assertEquals(-1, PaneFit.voice(listOf(panes[2]), sources))
        assertEquals(1, PaneFit.voice(listOf(panes[1], Pane("a", w = 0.1, h = 0.1, style = Style.FULL)), sources), "full screen is the biggest")
    }

    @Test fun anAddressFoundThroughASessionApi() {
        val steps = listOf(
            Step("https://relay.example/ses.api?cmd=init&oid=CID_X&document=https%3A%2F%2Fexample.org", mapOf("sid" to "session.id")),
            Step("https://relay.example/ses.api?cmd=open&oid={sid}&format=M3U8", mapOf("url" to "output.source")),
        )
        val asked = mutableListOf<String>()
        val url = Resolve.run(steps, { u ->
            asked += u
            if ("cmd=init" in u) """{"session":{"id":"SID_7 a"}}""" else """{"output":{"source":"https://usw01.example/hls/p.m3u8","time":300}}"""
        })
        assertEquals("https://usw01.example/hls/p.m3u8", url)
        assertEquals("https://relay.example/ses.api?cmd=open&oid=SID_7+a&format=M3U8", asked[1], "values are URL-encoded in the query")
        assertFailsWith<IllegalStateException> { Resolve.run(steps.take(1), { """{"session":{"id":"x"}}""" }) }
        assertFailsWith<IllegalStateException> { Resolve.run(listOf(Step("https://a.example/x", mapOf("url" to "u"))), { """{"u":"file:///x"}""" }) }
        assertEquals("v", Resolve.path(MiniJson.parse("""{"a":[{"b":"v"}]}"""), "a.0.b"))
        assertNull(Resolve.path(MiniJson.parse("""{"a":[]}"""), "a.3.b"))
    }

    @Test fun theNvrsCamerasBecomeSources() {
        val config = MiniJson.obj("""{
          "go2rtc": {"streams": {"backyard": ["x"], "backyard_main": ["x"], "intercom": ["x"], "street": ["x"], "street_sub": ["x"], "garage": ["x"]},
                     "rtsp": {"listen": ":8654"}},
          "cameras": {
            "backyard": {"enabled": true, "live": {"streams": {"Main Stream": "backyard_main", "Sub Stream": "backyard"}}},
            "street": {"live": {"streams": {"Main Stream": "street", "Sub Stream": "street_sub"}}},
            "intercom": {"live": {"streams": {"intercom": "intercom"}}},
            "garage": {},
            "old_cam": {"enabled": false, "live": {"streams": {"old": "old"}}},
            "kinect_p1": {"live": {"streams": {"kinect_p1": "kinect_p1"}}},
            "nowhere": {}
          }}""")
        val s = FrigateImport.sources(config, "http://nvr.lan:5000/", taken = setOf("street"))
        assertEquals(listOf("backyard", "street-2", "intercom", "garage"), s.map { it.id }, "disabled, stream-less and the projectors' own Kinect cameras are left out")
        val b = s[0]
        assertEquals("rtsp://nvr.lan:8654/backyard", b.url)
        assertEquals("rtsp://nvr.lan:8654/backyard_main", b.main)
        assertEquals("http://nvr.lan:5000/api/backyard/latest.jpg?h=360", b.still)
        assertEquals(Origin.NVR, b.origin); assertEquals("backyard", b.nvr)
        assertEquals("rtsp://nvr.lan:8654/street_sub", s[1].url, "the Sub stream is the small one whatever its name")
        assertEquals("", s[2].main, "one stream: no main")
        assertEquals("rtsp://nvr.lan:8654/garage", s[3].url, "no live view: the go2rtc stream of its name")
        assertEquals(8554, FrigateImport.rtspPort(emptyMap()))
        assertEquals("Front yard", FrigateImport.pretty("front_yard"))
    }

    @Test fun theCatalogIsSourcesMarkedAsCatalog() {
        val text = """{"version":1,"sources":[
            {"id":"maui","name":"Maui, Wailea","url":"https://a.example/p.m3u8","place":"Hawaii","sound":false},
            {"id":"maui","name":"dup","url":"https://a.example/q.m3u8"},
            {"id":"bad","url":"ftp://x"}]}"""
        val c = WindowsCatalog.parse(text)
        assertEquals(listOf("maui"), c.map { it.id })
        assertEquals(Origin.CATALOG, c[0].origin); assertFalse(c[0].sound); assertEquals("Hawaii", c[0].place)
        assertEquals(emptyList(), WindowsCatalog.parse("nope"))
    }

    // ---- 2026-12-12: the window opens, the monitor says where and when, aquaria get a porthole ----------------------

    private val maui = Source("maui-wailea", "Maui, Wailea", "https://cdn.example/maui.m3u8", place = "Maui, Hawaii", origin = Origin.CATALOG,
        tz = "Pacific/Honolulu", lat = 20.684, lon = -156.443)

    @Test fun placesAndAquariaSurviveTheDocument() {
        val reef = maui.copy(id = "reef", underwater = true)
        assertEquals(reef, Windows.source(Windows.encode(reef)))
        assertEquals(cam, Windows.source(Windows.encode(cam)), "no place: NaN stays unknown")
        assertFalse(cam.located)
        assertEquals("", Windows.source("""{"id":"x","url":"rtsp://a/b","tz":"Mars/Olympus"}""")?.tz, "an unknown time zone is dropped")
        assertTrue(Windows.source("""{"id":"x","url":"rtsp://a/b","lat":123,"lon":5}""")!!.lat.isNaN(), "out of range")
        assertEquals(Style.PORTHOLE, Windows.defaultStyle(reef))
        assertEquals(Style.PVC, Windows.defaultStyle(maui))
        val p = Windows.panes(Windows.encode(listOf(Pane("reef", style = Style.PORTHOLE))))
        assertEquals(Style.PORTHOLE, p[0].style)
    }

    @Test fun theMonitorSaysWhereAndWhenNotOurClock() {
        val noon = java.time.ZonedDateTime.of(2026, 12, 12, 22, 0, 0, 0, java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals("Maui, Hawaii · 12:00 · 24°", PlaceLine.text(maui, noon, 23.6))
        assertEquals("Maui, Hawaii · 12:00", PlaceLine.text(maui, noon, null))
        assertEquals("", PlaceLine.text(cam, noon, 5.0), "the home's own cameras say nothing")
        assertNull(PlaceLine.weatherUrl(cam))
        assertEquals("https://api.open-meteo.com/v1/forecast?latitude=20.684&longitude=-156.443&current=temperature_2m", PlaceLine.weatherUrl(maui))
        assertEquals(23.4, PlaceLine.temperature("""{"latitude":20.7,"current":{"time":"2026-12-12T12:00","temperature_2m":23.4}}"""))
        assertNull(PlaceLine.temperature("""{"error":true}"""))
        assertNull(PlaceLine.temperature("<html>"))
    }

    @Test fun aCameraAddedBeforeTheCatalogKnewItsPlaceLearnsIt() {
        val old = maui.copy(tz = "", lat = Double.NaN, lon = Double.NaN, place = "")
        val got = WindowsCatalog.enrich(old, mapOf(maui.id to maui.copy(underwater = true)))
        assertEquals("Pacific/Honolulu", got.tz)
        assertEquals(20.684, got.lat)
        assertEquals("Maui, Hawaii", got.place)
        assertTrue(got.underwater)
        assertEquals(cam, WindowsCatalog.enrich(cam, mapOf(cam.id to maui)), "never a home camera")
        val typed = old.copy(origin = Origin.OWN)
        assertEquals("Pacific/Honolulu", WindowsCatalog.enrich(typed, mapOf(maui.id to maui)).tz, "the same camera typed in by hand")
        assertEquals("", WindowsCatalog.enrich(typed.copy(url = "rtsp://elsewhere/x"), mapOf(maui.id to maui)).tz, "same name, another camera")
        assertEquals("Pacific/Honolulu", WindowsCatalog.parse("""{"version":1,"sources":[${Windows.encode(maui)}]}""")[0].tz)
    }

    @Test fun aPortholeIsRoundInItsSquare() {
        val r = PaneFit.Rect(100.0, 100.0, 700.0, 500.0)
        val g = PaneFit.glass(Pane("a", style = Style.PORTHOLE), r, 1920)
        assertEquals(g.w, g.h, 1e-9)
        assertEquals(400.0, g.cx, 1e-9); assertEquals(300.0, g.cy, 1e-9)
        assertEquals(200.0 * PaneFit.PORTHOLE_GLASS * 2, g.w, 1e-9)
    }

    @Test fun theSashSwingsSoftlyAndStops() {
        var x = 0.0
        repeat(5) { x = PaneFit.sashStep(x, true, PaneFit.OPEN_MS / 4) }
        assertEquals(1.0, x, "open after its time, never past it")
        assertEquals(Math.toRadians(70.0), PaneFit.swing(x), 1e-9)
        assertEquals(0.0, PaneFit.swing(0.0))
        assertTrue(PaneFit.swing(0.1) < 0.1 * Math.toRadians(70.0), "it starts softly")
        x = PaneFit.sashStep(x, false, PaneFit.OPEN_MS / 2)
        assertEquals(0.5, x, 1e-9)
    }
}
