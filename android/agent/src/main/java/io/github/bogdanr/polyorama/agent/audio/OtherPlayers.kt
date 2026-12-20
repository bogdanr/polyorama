package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import io.github.bogdanr.polyorama.core.audio.AudioCare
import java.util.concurrent.TimeUnit

/**
 * The players other apps hold now ([AudioCare.otherPlayers] has why it matters): asked before a restart of the
 * audio services that can wait. `dumpsys audio` is AudioService's own list (Java; it does not go to the audio
 * HAL, whose dump can crash on an H726) and needs the DUMP permission `hy300-install` grants. About 100 ms:
 * call it when a restart is due, never in a loop.
 */
object OtherPlayers {
    /** Null when it cannot be told (no DUMP permission, no answer): the caller then goes by silence alone. */
    fun now(): List<AudioCare.Player>? = runCatching {
        val p = ProcessBuilder("dumpsys", "audio").redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroy(); return null }
        if ("players:" !in out) null else AudioCare.otherPlayers(out, android.os.Process.myUid())
    }.getOrNull()

    /** "Plex (paused)" for a log line and a state. */
    fun name(ctx: Context, p: AudioCare.Player): String {
        val pkg = runCatching { ctx.packageManager.getPackagesForUid(p.uid)?.firstOrNull() }.getOrNull()
        val label = pkg?.let { runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(it, 0)).toString() }.getOrNull() }
        return "${label ?: pkg ?: "uid ${p.uid}"} (${if (p.state == "idle") "loading" else p.state})"
    }
}
