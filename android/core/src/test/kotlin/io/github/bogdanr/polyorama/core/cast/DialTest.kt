package io.github.bogdanr.polyorama.core.cast

import java.net.URI
import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DialTest {
    private val loc = "http://10.0.0.11:8410/dial/dd.xml"
    private val id = Dial.uuid("b398c5898807c2fa")

    private fun search(st: String, man: String = "\"ssdp:discover\"") =
        "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: $man\r\nMX: 1\r\nST: $st\r\n\r\n"

    @Test fun answersADialSearchAsYouTubeSendsIt() {
        val r = assertNotNull(Dial.ssdpReply(search(Dial.ST), loc, id))
        assertTrue(r.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue("LOCATION: $loc\r\n" in r)
        assertTrue("ST: ${Dial.ST}\r\n" in r)
        assertTrue("USN: uuid:$id::${Dial.ST}\r\n" in r)
        assertTrue(r.endsWith("\r\n\r\n"))
    }

    @Test fun answersSsdpAllAndLowerCaseHeadersAndBareNewlines() {
        assertNotNull(Dial.ssdpReply(search("ssdp:all"), loc, id))
        assertNotNull(Dial.ssdpReply("M-SEARCH * HTTP/1.1\nhost: 239.255.255.250:1900\nman: ssdp:discover\nst: ${Dial.ST}\n\n", loc, id))
    }

    @Test fun ignoresOtherSearchesAndAnnouncements() {
        assertNull(Dial.ssdpReply(search("urn:schemas-upnp-org:device:MediaRenderer:1"), loc, id))
        assertNull(Dial.ssdpReply(search("upnp:rootdevice"), loc, id))
        assertNull(Dial.ssdpReply(search(Dial.ST, man = "\"ssdp:other\""), loc, id))
        assertNull(Dial.ssdpReply("NOTIFY * HTTP/1.1\r\nNT: ${Dial.ST}\r\nNTS: ssdp:alive\r\n\r\n", loc, id))
        assertNull(Dial.ssdpReply("", loc, id))
    }

    @Test fun uuidIsStablePerUnitAndDiffersBetweenUnits() {
        assertEquals(id, Dial.uuid("b398c5898807c2fa"))
        assertTrue(id != Dial.uuid("0000000000000001"))
    }

    @Test fun friendlyNameSaysPolyoramaOnce() {
        assertEquals("Polyorama Front", Dial.friendlyName("Front", 1))
        assertEquals("Polyorama 3", Dial.friendlyName("  ", 3))
        assertEquals("Polyorama 2", Dial.friendlyName(null, 2))
        assertEquals("polyorama-kitchen", Dial.friendlyName("polyorama-kitchen", 1))
        assertEquals("Polyorama ab", Dial.friendlyName("a<b>", 1))
        assertTrue(Dial.friendlyName("x".repeat(200), 1).length <= 60)
    }

    @Test fun descriptionCarriesNameAndIdEscaped() {
        val d = Dial.deviceDescription("Polyorama R&D", id)
        assertTrue("<friendlyName>Polyorama R&amp;D</friendlyName>" in d)
        assertTrue("<UDN>uuid:$id</UDN>" in d)
        assertTrue("urn:dial-multiscreen-org:device:dial:1" in d)
    }

    @Test fun statusRunningHasRunLinkAndData() {
        val s = Dial.appStatus(Dial.YOUTUBE, true, "<screenId>abc</screenId>")
        assertTrue("<state>running</state>" in s)
        assertTrue("<link rel=\"run\" href=\"run\"/>" in s)
        assertTrue("<additionalData><screenId>abc</screenId></additionalData>" in s)
        val st = Dial.appStatus(Dial.YOUTUBE, false, null)
        assertTrue("<state>stopped</state>" in st)
        assertTrue("rel=\"run\"" !in st)
    }

    @Test fun launchUrlCarriesThePhonesPairingCode() {
        val u = assertNotNull(Dial.youtubeLaunchUrl("pairingCode=6f0c0a6e-1d2b&v=dQw4w9WgXcQ&t=0&theme=cl",
            "http://127.0.0.1:8410/apps/YouTube/dial_data"))
        val uri = URI(u)
        assertEquals("www.youtube.com", uri.host)
        assertEquals("/tv", uri.path)
        val q = uri.rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("dial", q["launch"])
        assertEquals("6f0c0a6e-1d2b", q["pairingCode"])
        assertEquals("cl", q["theme"])
        assertEquals("dQw4w9WgXcQ", q["v"])
        assertEquals("http://127.0.0.1:8410/apps/YouTube/dial_data", q["additionalDataUrl"])
    }

    @Test fun launchUrlCannotBeSteeredElsewhere() {
        // A body cannot change the host, add a fragment, or override launch / additionalDataUrl.
        val u = assertNotNull(Dial.youtubeLaunchUrl("pairingCode=a%26launch%3Devil%23x&launch=x&additionalDataUrl=http://evil/", null))
        val uri = URI(u)
        assertEquals("www.youtube.com", uri.host)
        assertNull(uri.rawFragment)
        assertEquals(1, Regex("(^|&)launch=").findAll(uri.rawQuery).count())
        assertTrue("evil%2F" !in uri.rawQuery.substringBefore("pairingCode"))
        assertTrue("additionalDataUrl" !in uri.rawQuery)
        assertNull(Dial.youtubeLaunchUrl("<xml/>", null))
        assertNull(Dial.youtubeLaunchUrl("a=" + "x".repeat(Dial.MAX_PAYLOAD), null))
        assertEquals("https://www.youtube.com/tv?launch=dial", Dial.youtubeLaunchUrl("", null))
    }

    @Test fun onlyPhoneAppsAndYouTubeMayLaunch() {
        assertTrue(Dial.originAllowed(null))
        assertTrue(Dial.originAllowed(""))
        assertTrue(Dial.originAllowed("package:com.google.android.youtube"))
        assertTrue(Dial.originAllowed("https://www.youtube.com"))
        assertTrue(!Dial.originAllowed("https://evil.example"))
        assertTrue(!Dial.originAllowed("http://www.youtube.com"))
        assertTrue(!Dial.originAllowed("https://www.youtube.com.evil.example"))
    }

    @Test fun additionalDataKeepsOnlyPlainElements() {
        assertEquals("<screenId>abc</screenId><theme>cl</theme>", Dial.cleanAdditional("screenId=abc&theme=cl"))
        assertEquals("<screenId>a&amp;b</screenId>", Dial.cleanAdditional("<screenId>a&amp;b</screenId>"))
        assertNull(Dial.cleanAdditional("<a href=\"x\">y</a>"))
        assertNull(Dial.cleanAdditional("<!DOCTYPE x><a/>"))
        assertNull(Dial.cleanAdditional("<a>&evil;</a>"))
        assertNull(Dial.cleanAdditional(""))
        assertNull(Dial.cleanAdditional("x".repeat(Dial.MAX_ADDITIONAL + 1)))
    }
}
