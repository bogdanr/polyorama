package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.agent.Sys
import io.github.bogdanr.polyorama.core.audio.AudioCare
import io.github.bogdanr.polyorama.synth.Synth
import java.io.File
import kotlin.math.pow

/**
 * The room's live output ([Synth.Live]) seen from the agent: may it run now, on which device, and what it needs while
 * it does. [RoomAudio] opens it when the synth is what plays (VMS-1, an instrument, a game) and falls back to an
 * Android track whenever this cannot be.
 *
 * It takes the USB card for itself. So it only opens on a rooted projector (the card's node belongs to the system),
 * when no other sound is on that card, and it gives the card back when one comes (a film's; not a key's click): the
 * room is then heard through Android again, some 50 ms later than live.
 *
 * **Android must never try the card meanwhile** (p3, 2026-12-22). Its USB output counts what it could not write as
 * played: each second it was refused leaves its clock a second behind for good, and every film after that has its
 * sound behind its picture until the audio services start again. So while this runs, Android's media goes to the
 * projector's own speaker ([SoundRoute]), where it is lost: a key's click, and a film's first tenth of a second.
 */
class LiveOut(private val svc: AgentService) {
    private val am get() = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler by lazy { android.os.Handler(android.os.HandlerThread("room-live-players").apply { start() }.looper) }
    private val prefs = svc.getSharedPreferences("agent", Context.MODE_PRIVATE)

    @Volatile var on = false; private set
    /** Another sound wants the card: [RoomAudio] closes this and goes on through Android. */
    @Volatile var yield = false; private set
    @Volatile var stats = Synth.Live.Stats(DoubleArray(13)); private set
    @Volatile private var error = ""
    @Volatile private var rt = "no"
    @Volatile private var volume = -1f
    private var care: Thread? = null
    // The moment another player starts, not at the next look: the card refuses it until then, and a film whose first
    // half second went nowhere has its sound behind its picture from there on.
    private val players = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>?) { if (on) leaveIfOthers() }
    }
    private fun leaveIfOthers() {
        if (yield || !others()) return
        yield = true
        AgentLog.add("sound: another sound on the card; the room goes through Android")
    }
    @Volatile private var failedAt = 0L

    /** Blocks the card holds: two, one more each time it was not enough. Kept (a set does not start with a crackle to learn it again). */
    private var periods: Int
        get() = prefs.getInt("live_card_blocks", MIN_PERIODS).coerceIn(MIN_PERIODS, MAX_PERIODS)
        set(v) { prefs.edit().putInt("live_card_blocks", v).apply() }

    private fun node(d: AudioDeviceInfo): String? = ADDRESS.find(d.address)?.let { "/dev/snd/pcmC${it.groupValues[1]}D${it.groupValues[2]}p" }

    private val route = SoundRoute(svc)
    private fun hold(): Boolean = route.speaker().also { Volume.outputSwitched(svc) }
    private fun release() { route.back(); Volume.outputSwitched(svc) }

    /** Ahead of time (the helper takes a second to start): the first live output then opens at once. */
    fun prepare() { if (android.os.Build.VERSION.SDK_INT == 34 && File(Sys.SU).exists()) route.ready() }

    /**
     * Sounds on the USB card beyond [own] of ours (clicks and notices do not count: they are not worth a film's way out).
     * Android tells an ordinary app that somebody plays, and as what, but neither who nor on which device; so ours are
     * counted off, and where such a sound goes is asked apart.
     */
    fun others(own: Int = 0): Boolean = try {
        val worthy = am.activePlaybackConfigurations.filter { it.audioAttributes.usage !in NOT_WORTH }
        worthy.size > own && worthy.any { c ->
            // (the speaker: where such a sound is while we hold the card)
            am.getAudioDevicesForAttributes(c.audioAttributes).any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }
    } catch (e: Exception) { false }

    /** Whether it is worth trying now ([open] may still find the card taken); [own]: Android tracks of ours that play. */
    fun may(dev: AudioDeviceInfo?, own: Int): Boolean = dev != null && android.os.Build.VERSION.SDK_INT == 34 && (failedAt == 0L || SystemClock.elapsedRealtime() - failedAt > RETRY_MS) && File(Sys.SU).exists() && node(dev) != null && !others(own)

    /** Opens on [dev] with [channels]; waits up to [WAIT_MS] for Android to let go of the card. */
    fun open(dev: AudioDeviceInfo, channels: Int, plan: ByteArray, wanted: () -> Boolean): Boolean {
        val node = node(dev) ?: return false
        if (!File(node).canWrite()) runCatching { Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "chmod 666 $node", timeoutS = 5) }
        val t0 = SystemClock.elapsedRealtime()
        if (!hold()) {
            error = "Android's sound could not be moved off the card"; failedAt = SystemClock.elapsedRealtime()
            AgentLog.add("sound: no live output ($error); through Android")
            release()
            return false
        }
        var r: Int
        var waiting = false
        while (true) {
            r = Synth.Live.open(node, channels, PERIOD, periods, plan)
            if (r == -EBUSY && !waiting) {
                // Android keeps the card for two seconds after its last sound (a key's click). Until then the synth's
                // clock goes on in a new stream of its own (the one it may have is on the card, and keeps it open); it is
                // not heard: this projector's own speaker is dead to Android while a USB card is there.
                waiting = true
                Synth.redirectToRoom(true); Synth.redirectToRoom(false)
            }
            if (r != -EBUSY || SystemClock.elapsedRealtime() - t0 > WAIT_MS || !wanted()) break
            Thread.sleep(60)
        }
        // Left before it opened: nothing failed.
        if (r != 0 && !wanted()) { release(); return false }
        failedAt = if (r == 0) 0 else SystemClock.elapsedRealtime()
        if (r != 0) {
            error = when (r) { -EBUSY -> "the card is in use"; -EACCES -> "not allowed to open $node"; else -> "error ${-r}" }
            AgentLog.add("sound: no live output ($error); through Android")
            release()
            return false
        }
        error = ""; yield = false; on = true
        runCatching { am.registerAudioPlaybackCallback(players, handler) }
        realTime()
        volumeNow()
        Synth.redirectToRoom(true)
        AgentLog.add("sound: live output open ($node, $channels channels, $periods x $PERIOD frames, after ${SystemClock.elapsedRealtime() - t0} ms)")
        care = Thread({ care() }, "room-live-care").apply { isDaemon = true; start() }
        return true
    }

    fun close() {
        if (!on) return
        on = false
        runCatching { am.unregisterAudioPlaybackCallback(players) }
        care?.interrupt(); care = null
        val s = Synth.Live.stats()
        Synth.Live.close()
        release()
        // A long set without a gap: one block less the next time (what made it grow may be gone).
        if (s.xruns == 0 && s.frames > CLEAN_S * RoomAudio.RATE && periods > MIN_PERIODS) periods -= 1
        AgentLog.add("sound: live output closed (${s.frames / RoomAudio.RATE} s, ${s.xruns} gaps${if (s.state == 2) ", the card failed: ${s.error}" else ""})")
    }

    /** Android's media volume, as its mixer would apply it to this card. */
    private fun volumeNow() {
        val v = try {
            // (not Android's own answer: that is the volume of the output it is on now, not this card's)
            val i = Volume.index(svc) ?: am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (i <= 0) 0f else 10.0.pow(am.getStreamVolumeDb(AudioManager.STREAM_MUSIC, i, AudioDeviceInfo.TYPE_USB_DEVICE) / 20.0).toFloat()
        } catch (e: Exception) { return }
        if (v != volume && !v.isNaN()) { volume = v; Synth.Live.volume(v.coerceIn(0f, 1f)) }
    }

    private fun realTime() {
        rt = "asking"
        var tid = 0
        for (k in 0 until 50) { tid = Synth.Live.tid; if (tid != 0) break; Thread.sleep(1) }
        if (tid != 0 && route.realTime(tid, AudioCare.SYSTEM_PRIO)) { rt = "yes"; return }
        val r = runCatching { Sys.exec(Sys.SU, "-c", MagiskQuiet.prefix() + "chrt -f -p $tid ${AudioCare.SYSTEM_PRIO}", timeoutS = 5) }.getOrNull()
        rt = if (tid != 0 && r?.code == 0) "yes" else "failed"
    }

    private fun care() {
        try {
            Synth.Live.stats(reset = true)
            var tick = 0
            while (on) {
                Thread.sleep(100)
                volumeNow()
                if (tick % 10 == 0) leaveIfOthers()
                if (++tick % 20 != 0) continue
                stats = Synth.Live.stats(reset = true)
                if (stats.periods > periods) { // (it ran dry twice in half a minute and took one more by itself)
                    periods = stats.periods
                    AgentLog.add("sound: live output ran dry; $periods blocks in hand from now on")
                }
            }
        } catch (_: InterruptedException) {}
    }

    fun json(): Json.Obj {
        val s = stats
        return Json.obj("on" to on, "real_time" to rt, "error" to error, "period" to PERIOD, "periods" to (if (on) Synth.Live.stats().periods else periods),
            "delay_ms" to r2(if (on) Synth.Live.stats().delayMs else 0.0), "gaps" to (if (on) Synth.Live.stats() else s).xruns, "feed_gaps" to s.feedShort,
            "block_max_ms" to r2(s.blockMaxMs), "late_max_ms" to r2(s.lateMaxMs), "cpu_pct" to r2(s.cpuPct), "volume" to r2(volume.toDouble()))
    }

    private fun r2(x: Double) = Math.round(x * 100) / 100.0

    companion object {
        /** One block of the synth (AMY's 128 frames, 2.7 ms). */
        const val PERIOD = 128
        private const val MIN_PERIODS = 2
        private const val MAX_PERIODS = 6
        /** Android keeps a card open for two seconds after its last sound. */
        private const val WAIT_MS = 5000L
        private const val RETRY_MS = 20_000L
        private const val CLEAN_S = 600L
        private const val EBUSY = 16
        private const val EACCES = 13
        private val ADDRESS = Regex("""card=(\d+);device=(\d+)""")
        private val NOT_WORTH = setOf(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION, AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.USAGE_NOTIFICATION_EVENT)
    }
}
