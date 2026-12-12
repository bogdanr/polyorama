package io.github.bogdanr.polyorama.agent.windows

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.windows.PlaceLine
import io.github.bogdanr.polyorama.core.windows.Source
import io.github.bogdanr.polyorama.core.windows.WindowsCatalog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * What the walls know of the places the cameras look at (owner 2026-12-12: a monitor shows where the camera is, the
 * time and the weather there, not our clock): the public catalog (time zones, coordinates, which are under water) and
 * the temperature at each catalog place (Open-Meteo, at most every 30 minutes, only while a window shows it).
 *
 * Never fetched on the GL thread: [enrich] and [tempC] answer from what is here and ask for the rest in the background.
 */
object WindowsPlaces {
    const val CATALOG_URL = "https://polyorama.vpn.cafe/windows/catalog.json"
    private const val CATALOG_MS = 30 * 60_000L
    private const val WEATHER_MS = 30 * 60_000L
    /** A failed weather call is not tried again sooner than this. */
    private const val WEATHER_RETRY_MS = 5 * 60_000L

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "windows-places").apply { isDaemon = true } }
    @Volatile private var catalog: Pair<Long, List<Source>>? = null
    @Volatile private var catalogById: Map<String, Source> = emptyMap()
    @Volatile private var catalogAsked = 0L
    private class Temp(val at: Long, val c: Double?)
    private val temps = ConcurrentHashMap<String, Temp>()
    private val asking = ConcurrentHashMap.newKeySet<String>()

    /** The catalog, fetched now when it is older than 30 minutes (a network call: never on the GL thread). */
    fun catalogSources(): List<Source> {
        val now = SystemClock.elapsedRealtime()
        catalog?.takeIf { now - it.first < CATALOG_MS }?.let { return it.second }
        val list = WindowsCatalog.parse(LiveFeed.get(CATALOG_URL, 6000))
        catalog = now to list
        catalogById = list.associateBy { it.id }
        return list
    }

    /** [s] with the catalog's time zone, place and coordinates when it lacks them; the catalog is fetched in the background. */
    fun enrich(s: Source): Source {
        val now = SystemClock.elapsedRealtime()
        if (catalog.let { it == null || now - it.first > CATALOG_MS } && now - catalogAsked > 60_000L) {
            catalogAsked = now
            io.execute { try { catalogSources() } catch (e: Exception) { AgentLog.add("windows: the catalog did not come (${e.message})") } }
        }
        return WindowsCatalog.enrich(s, catalogById)
    }

    /** The temperature at [s]'s place, when known; asked for in the background when it is old. */
    fun tempC(s: Source): Double? {
        val url = PlaceLine.weatherUrl(s) ?: return null
        val now = SystemClock.elapsedRealtime()
        val t = temps[s.id]
        val stale = t == null || now - t.at > (if (t.c == null) WEATHER_RETRY_MS else WEATHER_MS)
        if (stale && asking.add(s.id)) io.execute {
            val c = try { PlaceLine.temperature(LiveFeed.get(url, 6000)) } catch (e: Exception) { null }
            temps[s.id] = Temp(SystemClock.elapsedRealtime(), c ?: t?.c)
            asking.remove(s.id)
        }
        return t?.c
    }
}
