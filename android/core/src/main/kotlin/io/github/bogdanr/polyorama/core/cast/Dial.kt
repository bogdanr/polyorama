package io.github.bogdanr.polyorama.core.cast

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/**
 * DIAL (Discovery and Launch, dial-multiscreen.org, v2.1) for one app, YouTube: what lets a phone's
 * YouTube or YouTube Music list a wall as a TV and start the wall's YouTube app by itself (owner
 * 2026-12-09: "A user can't just start casting from the phone without pressing anything"). It is
 * how phones cast to TVs without Google Cast (Roku, LG, Samsung, Fire TV); a wall has no Cast
 * device key, so Google's Cast receiver dies on it (plan cast-v1 C0).
 *
 * The phone finds the wall with SSDP ([ssdpReply]), reads [deviceDescription] and its
 * `Application-URL` header, asks the app's state ([appStatus]), and POSTs its pairing code. The wall
 * opens the YouTube app with [youtubeLaunchUrl]; the app registers the code with YouTube, and the
 * phone then talks to it through YouTube's servers (the "lounge"). Nothing else crosses the network
 * here: no video, no account.
 */
object Dial {
    const val ST = "urn:dial-multiscreen-org:service:dial:1"
    const val YOUTUBE = "YouTube"
    const val SSDP_PORT = 1900
    const val SSDP_GROUP = "239.255.255.250"
    /** Longest launch body we pass on (YouTube's is ~200 bytes). */
    const val MAX_PAYLOAD = 4096
    /** Longest additional data the YouTube app may leave with us (DIAL 6.3 asks for >= 4096). */
    const val MAX_ADDITIONAL = 4096

    /** One stable id per install, from the unit id: the phone remembers a TV by it. */
    fun uuid(unitId: String): String = UUID.nameUUIDFromBytes("polyorama-dial:$unitId".toByteArray()).toString()

    /** The name the phone lists: the wall's name, with "Polyorama" in front unless it has it. */
    fun friendlyName(wallName: String?, wallNumber: Int): String {
        val n = wallName?.trim().orEmpty().replace(Regex("[\\p{Cntrl}<>&\"]"), "")
        return when {
            n.isEmpty() -> "Polyorama $wallNumber"
            n.contains("polyorama", ignoreCase = true) -> n
            else -> "Polyorama $n"
        }.take(60)
    }

    /**
     * The answer to one SSDP datagram, or null when it is not an M-SEARCH for DIAL (or for
     * everything). [location] is the device description's absolute URL.
     */
    fun ssdpReply(datagram: String, location: String, uuid: String): String? {
        val lines = datagram.split("\r\n", "\n")
        if (!lines.firstOrNull().orEmpty().trim().startsWith("M-SEARCH", ignoreCase = true)) return null
        val h = headers(lines.drop(1))
        if (h["man"]?.trim('"', ' ')?.equals("ssdp:discover", ignoreCase = true) != true) return null
        val st = h["st"]?.trim() ?: return null
        if (!st.equals(ST, ignoreCase = true) && !st.equals("ssdp:all", ignoreCase = true)) return null
        return "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "EXT:\r\n" +
            "LOCATION: $location\r\n" +
            "SERVER: Android/11 UPnP/1.1 Polyorama/1.0\r\n" +
            "ST: $ST\r\n" +
            "USN: uuid:$uuid::$ST\r\n" +
            "BOOTID.UPNP.ORG: 1\r\n" +
            "CONFIGID.UPNP.ORG: 1\r\n\r\n"
    }

    fun deviceDescription(friendlyName: String, uuid: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
<specVersion><major>1</major><minor>0</minor></specVersion>
<device>
<deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>
<friendlyName>${xml(friendlyName)}</friendlyName>
<manufacturer>Polyorama</manufacturer>
<modelName>Polyorama</modelName>
<UDN>uuid:$uuid</UDN>
<serviceList><service>
<serviceType>$ST</serviceType>
<serviceId>urn:dial-multiscreen-org:serviceId:dial</serviceId>
<controlURL>/dial/control</controlURL>
<eventSubURL>/dial/event</eventSubURL>
<SCPDURL>/dial/scpd.xml</SCPDURL>
</service></serviceList>
</device>
</root>
"""

    /** [additional]: XML the app left at its additionalDataUrl (already checked by [cleanAdditional]). */
    fun appStatus(name: String, running: Boolean, additional: String?): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<service xmlns="urn:dial-multiscreen-org:schemas:dial" dialVer="2.1">
<name>${xml(name)}</name>
<options allowStop="true"/>
<state>${if (running) "running" else "stopped"}</state>
""" + (if (running) "<link rel=\"run\" href=\"run\"/>\n" else "") +
            "<additionalData>${additional.orEmpty()}</additionalData>\n</service>\n"

    /**
     * What the YouTube app may leave for the phone (its screen id, theme, ...): DIAL 6.3 sends it
     * as a form or as XML elements. Kept only when it is plain elements with no markup tricks.
     */
    fun cleanAdditional(body: String): String? {
        val b = body.trim()
        if (b.isEmpty() || b.length > MAX_ADDITIONAL) return null
        if (!b.startsWith("<")) {
            // key=value&...: write it as elements.
            val pairs = form(b) ?: return null
            return pairs.joinToString("") { (k, v) -> "<$k>${xml(v)}</$k>" }
        }
        if (b.contains("<!") || b.contains("<?")) return null
        return b.takeIf { Regex("""(<(/?)[A-Za-z][A-Za-z0-9_]*>|[^<>&]|&(amp|lt|gt|quot|apos);)*""").matches(it) }
    }

    /**
     * The URL that opens the YouTube app paired to the phone: YouTube's own TV page with the
     * launch body (`pairingCode=…&theme=cl&v=…`) and, when we keep it, where the app leaves its
     * additional data. Null when the body is not a plain form. Checked on p5 2026-12-09: the app
     * registers the pairing code with YouTube within 8 s of this launch, from a cold start.
     */
    fun youtubeLaunchUrl(body: String, additionalDataUrl: String?): String? {
        if (body.length > MAX_PAYLOAD) return null
        val pairs = form(body.trim()) ?: return null
        val q = ArrayList<Pair<String, String>>()
        q += "launch" to "dial"
        if (additionalDataUrl != null) q += "additionalDataUrl" to additionalDataUrl
        q += pairs.filter { (k, _) -> k != "launch" && k != "additionalDataUrl" }
        return "https://www.youtube.com/tv?" + q.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
    }

    /**
     * DIAL 6.6: who may launch. The phone apps send no Origin or a `package:` one; a web page sends
     * its site, and only YouTube's own may start YouTube (a page elsewhere must not drive the wall).
     */
    fun originAllowed(origin: String?): Boolean {
        val o = origin?.trim().orEmpty()
        if (o.isEmpty() || o.startsWith("package:") || o == "null") return true
        return o == "https://www.youtube.com" || o == "https://m.youtube.com" || o == "https://music.youtube.com"
    }

    /** `a=1&b=2` -> pairs; null when a key is not a plain name. An empty body is an empty form. */
    fun form(s: String): List<Pair<String, String>>? {
        if (s.isEmpty()) return emptyList()
        return s.split('&').filter { it.isNotEmpty() }.map { kv ->
            val k = dec(kv.substringBefore('='))
            if (!Regex("[A-Za-z][A-Za-z0-9_.-]{0,63}").matches(k)) return null
            k to dec(kv.substringAfter('=', ""))
        }
    }

    private fun headers(lines: List<String>): Map<String, String> = lines.mapNotNull { l ->
        val i = l.indexOf(':')
        if (i <= 0) null else l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim()
    }.toMap()

    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }
}
