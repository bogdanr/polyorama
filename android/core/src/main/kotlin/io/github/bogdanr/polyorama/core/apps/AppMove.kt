package io.github.bogdanr.polyorama.core.apps

/**
 * An app moves from one projector to another (owner 2026-12-03: "How can we move youtube from one
 * projector to another? Ideally the video should resume playback from the same location").
 *
 * The projector it leaves reads what plays from the app's media session; the one it goes to opens
 * the app on a link to the same thing at the same place. Only apps whose link we know resume;
 * any other app just opens there. Pure rules, tested on the host.
 */
object AppMove {
    const val YOUTUBE_TV = "com.google.android.youtube.tv"
    const val YOUTUBE = "com.google.android.youtube"

    private val ID = "[A-Za-z0-9_-]{11}"
    private val IN_URL = listOf(
        Regex("[?&]v=($ID)(?:[&#]|$)"), Regex("/vi(?:_webp)?/($ID)/"), Regex("youtu\\.be/($ID)(?:[?&#/]|$)"),
        Regex("/(?:embed|shorts|live)/($ID)(?:[?&#/]|$)"),
    )
    private val BARE = Regex(ID)

    /**
     * The YouTube video among what a media session says about itself ([hints]: its media id, its
     * media and picture addresses; the picture of a video is `i.ytimg.com/vi/<id>/...`), or null.
     */
    fun youtubeId(hints: List<String?>): String? {
        for (h in hints) {
            val s = h?.trim().orEmpty()
            if (s.isEmpty()) continue
            if (BARE.matches(s)) return s
            for (r in IN_URL) r.find(s)?.let { return it.groupValues[1] }
        }
        return null
    }

    /**
     * The link that opens in [pkg] what its session plays, [posMs] in (of [durMs], 0 = unknown),
     * or null when we cannot tell what plays. It starts a little earlier than where it stopped:
     * the other projector takes a few seconds to open, and nobody minds hearing a sentence twice.
     * Near the start or the end there is no place to resume: the video starts over.
     */
    fun link(pkg: String, hints: List<String?>, posMs: Long, durMs: Long): String? {
        if (pkg != YOUTUBE_TV && pkg != YOUTUBE) return null
        val id = youtubeId(hints) ?: return null
        val s = (posMs - BACK_MS).coerceAtLeast(0) / 1000
        val ended = durMs > 0 && posMs >= durMs - END_MS
        return "https://www.youtube.com/watch?v=$id" + (if (s >= 5 && !ended) "&t=${s}s" else "")
    }

    /** A link we would open in [pkg]: ours ([link]), nothing else (the address comes over the network). */
    fun accepts(pkg: String, url: String): Boolean =
        (pkg == YOUTUBE_TV || pkg == YOUTUBE) && Regex("https://www\\.youtube\\.com/watch\\?v=$ID(&t=\\d{1,6}s)?").matches(url)

    // ---- YouTube on a projector says the title and the channel, not the video (seen 2026-12-03:
    // its session holds ALBUM, ART, ARTIST, DURATION, TITLE). So the video is looked up by name
    // and taken only when YouTube itself says that video has this very title and channel.

    /** Where to search for a video by [title] and [channel] (the page lists videos, best match first). */
    fun searchUrl(title: String, channel: String?): String =
        "https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(listOfNotNull(title, channel).joinToString(" "), "UTF-8")

    /** The videos a search page lists, in its order, each once; at most [max]. */
    fun searchIds(page: String, max: Int = 5): List<String> =
        Regex("\"videoRenderer\":\\{\"videoId\":\"($ID)\"").findAll(page).map { it.groupValues[1] }.distinct().take(max).toList()

    /** A video of a search page: its id and how long the page says it is (ms, 0 = not said: a live stream). */
    data class Found(val id: String, val lengthMs: Long)

    /** [searchIds] with each video's length ("30:02", "1:02:03"). */
    fun searchVideos(page: String, max: Int = 5): List<Found> {
        val starts = Regex("\"videoRenderer\":\\{\"videoId\":\"($ID)\"").findAll(page).toList()
        val out = ArrayList<Found>()
        for ((i, m) in starts.withIndex()) {
            val id = m.groupValues[1]
            if (out.any { it.id == id }) continue
            val end = minOf(starts.getOrNull(i + 1)?.range?.first ?: page.length, m.range.first + 20_000)
            val len = Regex("\"lengthText\":\\{.{0,300}?\"simpleText\":\"([0-9:]{3,10})\"").find(page.substring(m.range.first, end))
                ?.groupValues?.get(1)?.split(':')?.fold(0L) { a, p -> a * 60 + (p.toLongOrNull() ?: 0) } ?: 0L
            out += Found(id, len * 1000)
            if (out.size >= max) break
        }
        return out
    }

    /**
     * The session plays something else than the video of [lengthMs] (0 = unknown, so nobody can
     * tell): an advert, which carries the video's title and its own length and position.
     */
    fun advert(sessionDurMs: Long, lengthMs: Long): Boolean =
        lengthMs > 0 && sessionDurMs > 0 && kotlin.math.abs(sessionDurMs - lengthMs) > LENGTH_SLACK_MS

    /** A page says "30:02" for a video the app says is 1 801 581 ms long. */
    const val LENGTH_SLACK_MS = 3_000L

    /** What says who made a video and what it is called (JSON with `title` and `author_name`). */
    fun describeUrl(id: String): String =
        "https://www.youtube.com/oembed?format=json&url=" + java.net.URLEncoder.encode("https://www.youtube.com/watch?v=$id", "UTF-8")

    /** The video YouTube describes as ([foundTitle], [foundChannel]) is the one that plays. */
    fun same(foundTitle: String?, foundChannel: String?, title: String, channel: String?): Boolean =
        norm(foundTitle) == norm(title) && norm(title).isNotEmpty() && (channel.isNullOrBlank() || norm(foundChannel) == norm(channel))

    private fun norm(s: String?) = s.orEmpty().trim().lowercase().replace(Regex("\\s+"), " ")

    /**
     * Where a [link] of ours resumes (ms), or 0 for the start. YouTube on a projector opens the
     * video but starts it over whatever the link says (seen on projector 7, 2026-12-03), so the
     * projector that opened it seeks there itself once the video plays.
     */
    fun startMs(link: String): Long = Regex("&t=(\\d{1,6})s$").find(link)?.groupValues?.get(1)?.toLong()?.times(1000) ?: 0L

    const val BACK_MS = 3_000L
    const val END_MS = 15_000L
}
