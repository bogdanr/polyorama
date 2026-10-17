package io.github.bogdanr.polyorama.agent.journey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.photos.ImmichClient
import io.github.bogdanr.polyorama.agent.photos.ImmichService
import io.github.bogdanr.polyorama.core.journey.Choice
import io.github.bogdanr.polyorama.core.journey.JPhoto
import io.github.bogdanr.polyorama.core.journey.Journey
import io.github.bogdanr.polyorama.core.journey.PeakDetector
import io.github.bogdanr.polyorama.core.journey.Plan
import io.github.bogdanr.polyorama.core.journey.Rhythm
import io.github.bogdanr.polyorama.core.journey.Story
import io.github.bogdanr.polyorama.core.photos.PhotoCollection
import io.github.bogdanr.polyorama.core.photos.PhotoSelection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One story's photos on this unit (life journey plan v4, S2/F2/F3), fetched on its own thread:
 * one Immich search per person (so we know who is in each photo), frozen at the hour the scene
 * started, screenshots and exclusions dropped, duplicates merged. Every wall does the same and
 * gets the same list, the same [Journey] and the same base [Plan]: nothing but the song's clock
 * and the live cues are sent between the walls.
 *
 * The plan needs the song's length: [song] sets it (the story remembers it after the first play;
 * the hero's media session tells it within a second of the song starting).
 */
class JourneyFeed(private val immich: ImmichService, val story: Story, private val seed: Long, private val t0Ms: Long) {
    enum class Status { LOADING, READY, NOT_CONFIGURED, EMPTY, OFFLINE }

    @Volatile var status = Status.LOADING
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var photos: List<JPhoto> = emptyList()
        private set
    /** Person id -> name (only the story's people). */
    @Volatile var names: Map<String, String> = emptyMap()
        private set

    /** The story laid out for one song length (built on this feed's thread). */
    class Built(val songMs: Long, val journey: Journey, val plan: Plan, val fixedBig: Boolean)

    @Volatile var built: Built? = null
        private set
    @Volatile private var songMs = story.songMs ?: 0L
    private val lock = Object()
    @Volatile private var running = true
    private val worker = Thread({ loop() }, "journey-feed").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }

    /** The song's length as now known (0 = not yet): the plan is (re)built for it. */
    fun song(ms: Long) {
        if (ms <= 0 || ms == songMs) return
        songMs = ms
        synchronized(lock) { lock.notifyAll() }
    }

    fun close() {
        running = false
        worker.interrupt()
    }

    private fun pause(ms: Long) {
        try { synchronized(lock) { lock.wait(ms) } } catch (_: InterruptedException) {}
    }

    private fun loop() {
        while (running) {
            try {
                if (!immich.client.configured) { status = Status.NOT_CONFIGURED; pause(5000); continue }
                if (status != Status.READY) fetch()
                val ms = songMs
                if (status == Status.READY && ms > 0 && built?.songMs != ms) build(ms)
                pause(2000)
            } catch (e: ImmichClient.ApiError) {
                lastError = e.message
                if (status != Status.READY) status = if (e.code == 0) Status.NOT_CONFIGURED else Status.OFFLINE
                pause(maxOf(5000L, immich.client.backoffMs()))
            } catch (e: Exception) {
                if (!running) break
                lastError = e.message ?: e.javaClass.simpleName
                if (status != Status.READY) status = Status.OFFLINE
                pause(10_000)
            }
        }
    }

    private fun fetch() {
        val t0 = System.currentTimeMillis()
        val before = iso(t0Ms - t0Ms % 3_600_000L)
        val who = HashMap<String, MutableSet<String>>()
        val items = HashMap<String, ImmichClient.Item>()
        for (p in story.people) {
            for (it in immich.client.search(PhotoCollection.Query(listOf(p), false, null, null, before))) {
                if (!PhotoSelection.wallWorthy(it.fileName, it.width, it.height)) continue
                items[it.id] = it
                who.getOrPut(it.id) { HashSet() } += p
            }
        }
        val excluded = immich.exclusions(before = before)
        val kept = PhotoSelection.dedupe(items.values.filter { it.id !in excluded }.map { it.id to it.duplicateId })
        val list = kept.mapNotNull { id ->
            val it = items[id] ?: return@mapNotNull null
            val ms = Choice.localMs(it.localDateTime) ?: return@mapNotNull null
            JPhoto(id, ms, who[id].orEmpty(), it.favorite)
        }
        names = try {
            immich.client.people().filter { it.id in story.people }.associate { it.id to it.name }
        } catch (e: ImmichClient.ApiError) { emptyMap() }
        photos = list
        status = if (list.isEmpty()) Status.EMPTY else Status.READY
        AgentLog.add("journey: ${list.size} photos for ${story.people.size} people (${System.currentTimeMillis() - t0} ms)")
    }

    private fun build(ms: Long) {
        val t0 = System.currentTimeMillis()
        val j = Choice.choose(photos, story.people, Choice.fit(ms))
        val curve = story.loudness?.takeIf { it.durationMs >= ms * 9 / 10 }
        val plan = Rhythm.plan(j, ms, seed, PeakDetector.bigAt(curve, ms), curve)
        built = Built(ms, j, plan, curve != null)
        AgentLog.add("journey: plan ${plan.slots.size} photos (${plan.dropped.size} dropped) for ${ms / 1000} s, ${System.currentTimeMillis() - t0} ms")
    }

    private fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
}
