package io.github.bogdanr.polyorama.core.audio

/**
 * The sound's threads come first on a rooted projector (owner 2026-12-17, Plex crackling on p3).
 *
 * Neither model has Android's fast path, so the mixer (`AudioOut_*` in audioserver) and the HAL's
 * `writer` run as ordinary threads while the compositor and the app's main thread are real-time:
 * measured on p3 under a film, the mixer stalled up to 90 ms (the speaker's cushion is 20-40 ms).
 * With the CPU about 88 % busy, a remote key then starved the video app's own audio feed (its
 * player loop, codec loops and the software decoder): its track ran empty and the sound dropped.
 * Real-time priority for both ends it: [SYSTEM_PRIO] for the mixer and the writer, always;
 * [FEED_PRIO] for the feed of the video app that plays. The kernel keeps 5 % for everything else
 * (RT throttling), so a thread that spins can't take the wall.
 *
 * Only the named threads: `chrt -R` (reset on fork), else every thread they start is real-time too. ExoPlayer's
 * loop starts its loaders and Plex's demuxer, and at FIFO 2 those starved the video decoder on each download
 * (p3, 2026-12-26, a heavy film: 200 late frames a minute and 16 shown of 24 a second; without it 60 and 24).
 *
 * Pure: the agent's `AudioPriority` runs [script] with root and reads its lines.
 */
object AudioCare {
    /** Above the compositor (FIFO 2 on these projectors), as Android's own fast mixer would be. */
    const val SYSTEM_PRIO = 3
    const val FEED_PRIO = 2

    /** While a video app plays its threads are looked at this often (a new film, a seek: new threads). */
    const val FEED_EVERY_MS = 15_000L
    /** After a start the HAL's writer may not exist yet (it comes with the first sound): looked at again. */
    const val SYSTEM_AGAIN_MS = 60_000L

    /** Thread names (as /proc shows them, 15 characters) of the mixer and the HAL's writer. */
    val SYSTEM_THREADS = listOf("AudioOut_*", "writer")
    /**
     * In the audio HAL alone: an effect's work, which the mixer waits for in each of its rounds (the room
     * receiver, [ReceiverPlan]: at an ordinary priority it would hold a real-time mixer back).
     */
    val HAL_THREADS = listOf("effect")
    /** The video app's own feed: ExoPlayer's loop, MediaCodec's loops, a callback AudioTrack. */
    val APP_THREADS = listOf("ExoPlayer:Playb*", "MediaCodec_loop*", "CodecLooper*", "AudioTrack*")
    /** Software audio decoders in media.swcodec (`c2.android.aac.decoder` shows as `oid.aac.decoder`); never a video one. */
    val DECODER_THREADS = listOf("aac", "ac3", "eac3", "mp3", "opus", "vorbis", "flac", "raw").map { "*$it.decoder*" }

    /**
     * The USB ports' turn at the memory, as high as the picture's (Allwinner's interconnect, `nsi`; a reboot puts it
     * back). The factory has USB last (0; the video engine 2, the display 3), and a USB sound card needs its data every
     * millisecond: under a video the USB controller got it too late, and each packet lost is a click. p3 under a YouTube
     * video, 2026-12-27, packets of 5 ms lost in 45 s: about 2600 with 0, at most 3 with 3. By name: the numbers differ
     * between processors. Prints nothing.
     */
    const val USB_MEMORY = "for P in /sys/class/nsi-pmu/hwmon*/port_prio; do [ -w \$P ] || continue; " +
        "sed -n 's/^master\\[ *\\([0-9]*\\)\\]:usb[0-9]* *read_prio:[0-2] .*/\\1/p' \$P | while read -r i; do echo \"\$i 3 3\" > \$P; done; done\n"

    data class State(
        val systemAtMs: Long = -1, val feedAtMs: Long = -1, val feedFor: String? = null, val startMs: Long = -1,
        val wasPlaying: Boolean = false,
    )

    /** What to run now: the system threads, the feed of [video] (a playing video app's package), both or nothing. */
    data class Due(val system: Boolean, val feed: String?) { val any get() = system || feed != null }

    /**
     * The system threads at the start, once more [SYSTEM_AGAIN_MS] later and whenever something starts to
     * play; the feed when a video app starts to play and every [FEED_EVERY_MS] while it does.
     */
    fun due(s: State, nowMs: Long, playing: Boolean, video: String?): Pair<State, Due> {
        val start = if (s.startMs < 0) nowMs else s.startMs
        val newFeed = video != null && video != s.feedFor
        val feed = video != null && (newFeed || nowMs - s.feedAtMs >= FEED_EVERY_MS)
        val again = s.systemAtMs in 0 until start + SYSTEM_AGAIN_MS && nowMs >= start + SYSTEM_AGAIN_MS
        val system = s.systemAtMs < 0 || again || feed || (playing && !s.wasPlaying)
        return State(
            systemAtMs = if (system) nowMs else s.systemAtMs,
            feedAtMs = if (feed) nowMs else s.feedAtMs,
            feedFor = video, startMs = start, wasPlaying = playing,
        ) to Due(system, video.takeIf { feed })
    }

    /** A player another app holds: [uid], its process, what it is (`AudioTrack`, `MediaPlayer`) and its state. */
    data class Player(val uid: Int, val pid: Int, val type: String, val state: String)

    /**
     * The players other apps hold now, read from `dumpsys audio` (its `players:` list; Java only, it does not
     * touch the audio HAL). A restart of the audio services under one of them is mended by Android out of the
     * app's sight (`restoreTrack_l`), and a video player then keeps a wrong count of what was heard: its sound
     * stays behind its picture until the film is started again. So a restart that can wait, waits while any is
     * there, started or not: a paused film and one that is still loading hold their player too, in silence.
     * Not counted: our own ([ownUid]), the system's (uid under 10000: key clicks), a `SoundPool` (short
     * sounds, no clock), a player that was released.
     */
    fun otherPlayers(dump: String, ownUid: Int): List<Player> =
        PLAYER.findAll(dump).mapNotNull { m ->
            val (type, uid, pid, state) = m.destructured
            val u = uid.toIntOrNull() ?: return@mapNotNull null
            if (u < 10_000 || u == ownUid || type.endsWith("SoundPool") || state == "released" || state == "unknown") null
            else Player(u, pid.toIntOrNull() ?: 0, type.substringAfterLast('.'), state)
        }.toList()

    private val PLAYER = Regex("""AudioPlaybackConfiguration piid:\d+ .*?type:(\S+) u/pid:(\d+)/(\d+) state:(\w+)""")

    /** Package names only: the script runs as root. */
    fun safePackage(p: String) = p.isNotEmpty() && p.all { it.isLetterOrDigit() || it == '.' || it == '_' }

    /**
     * A shell script for `su -c`: sets the priorities and prints one `name:tid` line per thread it
     * holds at real-time priority (so the caller can tell when the set changed).
     */
    fun script(d: Due): String {
        val sb = StringBuilder()
        // The patterns are written into each `case`: a `|` that comes from a variable is not an alternative.
        fun rt(process: String, prio: Int, names: List<String>) {
            sb.append("for p in \$(pidof $process); do for t in /proc/\$p/task/*; do read n < \$t/comm 2>/dev/null || continue; ")
                .append("case \"\$n\" in ${names.joinToString("|")}) chrt -R -f -p \${t##*/} $prio >/dev/null 2>&1 && echo \"\$n:\${t##*/}\";; esac; done; done\n")
        }
        if (d.system) {
            sb.append(USB_MEMORY)
            rt("audioserver", SYSTEM_PRIO, SYSTEM_THREADS)
            rt("android.hardware.audio.service", SYSTEM_PRIO, SYSTEM_THREADS + HAL_THREADS)
        }
        val feed = d.feed?.takeIf { safePackage(it) }
        if (feed != null) {
            rt(feed, FEED_PRIO, APP_THREADS)
            rt("media.swcodec", FEED_PRIO, DECODER_THREADS)
        }
        return sb.toString()
    }
}
