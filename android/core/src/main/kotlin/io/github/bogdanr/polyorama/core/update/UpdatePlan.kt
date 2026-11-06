package io.github.bogdanr.polyorama.core.update

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.time.Instant

/**
 * Automatic updates (plan updates-v1): `updates/latest.json` on the Polyorama bucket, written by
 * `tools/release/publish_update.py` (CI):
 *
 *     {"format": "polyorama.updates", "version": 1,
 *      "channels": {"beta": R, "prod": R}}
 *     R = {"versionCode", "versionName", "published" (ISO-8601 UTC), "hold", "min_sdk",
 *          "apps": {"agent": {"path", "size", "sha256"}, "probe": {...}},
 *          "notes": {"en": [line, ..], "ro": [..]}}
 *
 * [decide] is the whole policy, pure so it is tested on the host.
 */
data class UpdateManifest(val channels: Map<String, Release>) {
    data class Apk(val path: String, val size: Long, val sha256: String)

    data class Release(
        val versionCode: Int,
        val versionName: String,
        val publishedMs: Long,
        val hold: Boolean,
        val minSdk: Int,
        val apps: Map<String, Apk>,
        val notes: Map<String, List<String>>,
    ) {
        fun notes(lang: String): List<String> = notes[lang] ?: notes["en"] ?: notes.values.firstOrNull().orEmpty()
    }

    companion object {
        const val FORMAT = "polyorama.updates"
        const val VERSION = 1
        val APPS = setOf("agent", "probe")
        private val PATH = Regex("^updates[a-z0-9-]*/[a-z0-9_/.-]{1,200}\\.apk$")
        private val SHA = Regex("^[0-9a-f]{64}$")

        private fun num(x: Any?): Long? = (x as? Number)?.toLong()

        /** Throws on a file that isn't a manifest; a bad channel is left out, never the whole file. */
        fun parse(json: String): UpdateManifest {
            val o = MiniJson.obj(json)
            require(o["format"] == FORMAT) { "not an update manifest" }
            val v = num(o["version"])?.toInt() ?: 0
            require(v in 1..VERSION) { "manifest version $v (this APK reads $VERSION)" }
            val chans = (o["channels"] as? Map<*, *>).orEmpty().mapNotNull { (k, x) ->
                val name = k as? String ?: return@mapNotNull null
                val m = x as? Map<*, *> ?: return@mapNotNull null
                val code = num(m["versionCode"])?.toInt()?.takeIf { it > 0 } ?: return@mapNotNull null
                val published = (m["published"] as? String)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                    ?: return@mapNotNull null
                val apps = (m["apps"] as? Map<*, *>).orEmpty().mapNotNull { (ak, av) ->
                    val app = (ak as? String)?.takeIf { it in APPS } ?: return@mapNotNull null
                    val a = av as? Map<*, *> ?: return@mapNotNull null
                    val path = (a["path"] as? String)?.takeIf { PATH.matches(it) && !it.contains("..") } ?: return@mapNotNull null
                    val size = num(a["size"])?.takeIf { it in 1024..500_000_000 } ?: return@mapNotNull null
                    val sha = (a["sha256"] as? String)?.takeIf { SHA.matches(it) } ?: return@mapNotNull null
                    app to Apk(path, size, sha)
                }.toMap()
                if ("agent" !in apps) return@mapNotNull null
                val notes = (m["notes"] as? Map<*, *>).orEmpty().mapNotNull { (lk, lv) ->
                    (lk as? String)?.let { l -> (lv as? List<*>)?.filterIsInstance<String>()?.map { it.take(200) }?.take(12)?.let { l to it } }
                }.toMap()
                name to Release(code, (m["versionName"] as? String).orEmpty().take(60), published,
                    m["hold"] == true, num(m["min_sdk"])?.toInt() ?: 0, apps, notes)
            }.toMap()
            return UpdateManifest(chans)
        }
    }
}

/** The `updates` setting. [waitMs] = how old a release must be before a unit takes it by itself. */
enum class UpdateChannel(val id: String, val waitMs: Long) {
    PROD("prod", 7 * UpdatePlan.DAY_MS),
    BETA("beta", UpdatePlan.DAY_MS),
    OFF("off", 0);

    companion object {
        val DEFAULT = PROD
        fun of(id: String?): UpdateChannel = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

object UpdatePlan {
    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 24 * HOUR_MS
    /** Units spread their installs over this window (a cluster never goes dark all at once). */
    const val SPREAD_MS = 4 * HOUR_MS
    /** Back on the wall's question = ask again after this. */
    const val SNOOZE_MS = 3 * DAY_MS

    /** What this unit runs and where it stands. [installed]: versionCode per installed app (absent = not installed). */
    data class Unit(
        val unitId: String,
        val sdk: Int,
        val installed: Map<String, Int>,
        val rooted: Boolean,
        /** The wall is idle: lamp off, or nothing playing / no scene / no key for a while. */
        val idle: Boolean,
        /** This APK is a debug build (a dev lane): updated only when the channel was set by hand. */
        val debugBuild: Boolean = false,
        val channelSetByHand: Boolean = false,
        /** Installed from Play: Play updates it, never we (Play policy). */
        val fromPlay: Boolean = false,
        /** The wall's question was answered "later" until then. */
        val snoozedUntilMs: Long = 0,
        /** Test override of the channel's wait (debug.polyorama.update_wait_s), null = the channel's. */
        val waitOverrideMs: Long? = null,
    )

    sealed class Decision {
        /** Nothing to do, and why (shown in GET /api/update). */
        data class None(val why: String) : Decision()
        /** A newer release, not yet: [untilMs] (0 = when the wall is idle), [why]. */
        data class Wait(val release: UpdateManifest.Release, val untilMs: Long, val why: String) : Decision()
        /** Install [apps] now: silently (root), or by asking at the wall ([ask]). */
        data class Go(val release: UpdateManifest.Release, val apps: List<String>, val ask: Boolean) : Decision()
    }

    /** A stable 0..[SPREAD_MS) offset for [unitId]. */
    fun offsetMs(unitId: String): Long {
        var h = 0x811c9dc5.toInt()
        for (c in unitId) h = (h xor c.code) * 16777619
        return (h.toLong() and 0x7fffffff) % SPREAD_MS
    }

    fun decide(m: UpdateManifest?, channel: UpdateChannel, u: Unit, nowMs: Long): Decision {
        if (u.fromPlay) return Decision.None("installed from Play: Play updates it")
        if (channel == UpdateChannel.OFF) return Decision.None("updates off")
        if (u.debugBuild && !u.channelSetByHand) return Decision.None("debug build: set the channel by hand to update it")
        if (m == null) return Decision.None("no manifest yet")
        val r = m.channels[channel.id] ?: return Decision.None("nothing published on ${channel.id}")
        val agent = u.installed["agent"] ?: return Decision.None("agent not installed")
        if (r.versionCode <= agent) return Decision.None("up to date")
        if (r.hold) return Decision.None("${r.versionName} is on hold")
        if (u.sdk < r.minSdk) return Decision.None("${r.versionName} needs Android SDK ${r.minSdk}")
        val apps = r.apps.keys.filter { a -> u.installed[a]?.let { it < r.versionCode } == true }.sortedBy { if (it == "agent") 1 else 0 }
        val ready = r.publishedMs + (u.waitOverrideMs ?: channel.waitMs) + (if (u.waitOverrideMs != null) 0 else offsetMs(u.unitId))
        if (nowMs < ready) return Decision.Wait(r, ready, "too new")
        if (!u.rooted) {
            if (nowMs < u.snoozedUntilMs) return Decision.Wait(r, u.snoozedUntilMs, "later (asked)")
            return Decision.Go(r, apps, ask = true)
        }
        if (!u.idle) return Decision.Wait(r, 0, "waiting for the wall to be idle")
        return Decision.Go(r, apps, ask = false)
    }
}
