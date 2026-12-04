package io.github.bogdanr.polyorama.agent.launcher

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import io.github.bogdanr.polyorama.core.apps.AppSync
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Opening apps and listing them (apps plan v2, Phase B). Everything goes through the
 * PackageManager, so it works for any app the owner installs — not only the ones we know.
 *
 * Android 11 package visibility: the agent targets SDK 30, so it only sees apps matching the
 * manifest's `<queries>` (MAIN+LEANBACK_LAUNCHER, MAIN+LAUNCHER, MAIN+HOME). That covers every
 * launchable app and the OEM launcher, without the Play-restricted QUERY_ALL_PACKAGES.
 */
object Apps {
    /** A launchable app on this unit. */
    class App(val packageName: String, val label: String, val system: Boolean, val leanback: Boolean)

    /** The categories a launchable app may declare, leanback (TV) first. */
    private val CATS = listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)

    /** Apps we draw with one of our line icons instead of the real app icon (apps plan v2 §3.5). */
    private val KNOWN = mapOf(
        "com.google.android.youtube.tv" to Icon.PLAY,
        "app.revanced.android.youtube" to Icon.PLAY,
        "com.plexapp.android" to Icon.PLEX,
        "com.tv.browser.open" to Icon.GLOBE,
        "com.android.chrome" to Icon.GLOBE,
        "org.mozilla.firefox" to Icon.GLOBE,
        "com.opera.browser" to Icon.GLOBE,
        "com.brave.browser" to Icon.GLOBE,
    )

    private val artCache = ConcurrentHashMap<String, Art>()

    /** The packages every projector of this room has ([io.github.bogdanr.polyorama.agent.apps.AppSyncer] sets it). */
    @Volatile var shared: () -> Collection<String> = { emptyList() }

    /**
     * This unit's apps, as the wall, the web page and the phone show them (owner 2026-12-03): the
     * shared ones it has, then its own ([AppSync.row]); names are read now, not when the app was added.
     */
    fun row(pm: PackageManager, own: List<String>): List<AppSync.Slot> =
        AppSync.row(shared(), own) { label(pm, it) }.take(Tiles.APPS_MAX)

    /** The app whose screen is in front now (usage events over [windowMs]), or null when unknown. */
    fun front(ctx: android.content.Context, windowMs: Long = 24 * 3600_000L): String? {
        val usm = ctx.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val ev = try { usm.queryEvents(now - windowMs, now) } catch (_: Exception) { return null }
        var front: String? = null
        val e = android.app.usage.UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            when (e.eventType) {
                android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED -> front = e.packageName
                android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED -> if (e.packageName == front) front = null
            }
        }
        return front
    }

    /** The line icon we draw for [pkg], or null when we would fall back to its real icon. */
    fun knownIcon(pkg: String): Icon? = KNOWN[pkg]

    /**
     * The intent that opens [pkg]: the leanback launcher, then the plain launcher, then the first
     * activity declaring either category. Null when the app has no launchable activity (or is not
     * visible). Unlike `getLaunchIntentForPackage`, the explicit query also finds apps that only
     * declare MAIN+LEANBACK_LAUNCHER.
     */
    fun launchIntent(pm: PackageManager, pkg: String): Intent? {
        if (pkg.isEmpty()) return null
        pm.getLeanbackLaunchIntentForPackage(pkg)?.let { return it }
        pm.getLaunchIntentForPackage(pkg)?.let { return it }
        for (cat in CATS) {
            val i = Intent(Intent.ACTION_MAIN).addCategory(cat).setPackage(pkg)
            val a = pm.queryIntentActivities(i, 0).firstOrNull()?.activityInfo ?: continue
            return Intent(Intent.ACTION_MAIN).addCategory(cat).setComponent(ComponentName(a.packageName, a.name))
        }
        return null
    }

    /** Whether [pkg] is installed (and visible to us). */
    fun installed(pm: PackageManager, pkg: String): Boolean =
        pkg.isNotEmpty() && runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess

    /** The app's display name, or null when it is not installed. */
    fun label(pm: PackageManager, pkg: String): String? =
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull()

    /** Every launchable app on this unit (leanback + launcher), deduped; user apps first, by name. */
    fun installedApps(pm: PackageManager, self: String): List<App> {
        val seen = LinkedHashMap<String, App>()
        for ((cat, leanback) in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER to true, Intent.CATEGORY_LAUNCHER to false)) {
            for (ri in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                val pkg = ri.activityInfo.packageName
                if (pkg == self) continue
                val ai = ri.activityInfo.applicationInfo
                seen[pkg] = App(pkg, ai.loadLabel(pm).toString(), (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    leanback || seen[pkg]?.leanback == true)
            }
        }
        return seen.values.sortedWith(compareBy({ it.system }, { it.label.lowercase() }))
    }

    /** The OEM launcher(s): HOME activities that are not us (Stock, folded into the slots). */
    fun homeApps(pm: PackageManager, self: String): List<App> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo }.filter { it.packageName != self }.distinctBy { it.packageName }
            .map { App(it.packageName, it.applicationInfo.loadLabel(pm).toString(), true, false) }

    /**
     * A card's art for [pkg]: our line icon for the apps we know (and any HOME app), the app's
     * real icon otherwise. Real icons are brightness-capped so a white one keeps the "no white
     * areas" rule (Design.kt:16-19). Cached per package.
     */
    fun art(pm: PackageManager, pkg: String): Art {
        artCache[pkg]?.let { return it }
        val a = when {
            KNOWN.containsKey(pkg) -> Art.Line(KNOWN.getValue(pkg))
            homeApps(pm, "").any { it.packageName == pkg } -> Art.Line(Icon.GRID)
            else -> iconBitmap(pm, pkg)?.let { Art.Real(it) } ?: Art.Line(Icon.APP)
        }
        artCache[pkg] = a
        return a
    }

    /**
     * PNG bytes of [pkg]'s real icon (brightness-capped, like the wall), or null when it has none.
     * The web UI fetches these for the apps we don't draw with a line icon (apps plan v2, Phase C).
     */
    fun iconPng(pm: PackageManager, pkg: String, size: Int = 96): ByteArray? {
        val bmp = iconBitmap(pm, pkg, size) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun iconBitmap(pm: PackageManager, pkg: String, size: Int = 96): Bitmap? {
        val d = runCatching { pm.getApplicationIcon(pkg) }.getOrNull() ?: return null
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(bmp))
        return cap(bmp)
    }

    /** Scale the RGB down so no channel exceeds [max]: the launcher never shows pure white. */
    private fun cap(bmp: Bitmap, max: Int = 0xD0): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var hi = 0
        for (p in px) if (Color.alpha(p) != 0) hi = maxOf(hi, Color.red(p), Color.green(p), Color.blue(p))
        if (hi <= max) return bmp
        val f = max.toFloat() / hi
        for (i in px.indices) {
            val p = px[i]
            px[i] = Color.argb(Color.alpha(p), (Color.red(p) * f).toInt(), (Color.green(p) * f).toInt(), (Color.blue(p) * f).toInt())
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp
    }
}
