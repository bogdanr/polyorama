package io.github.bogdanr.polyorama.agent.photos

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.gallery.ArtPack
import io.github.bogdanr.polyorama.core.gallery.ArtShelf
import io.github.bogdanr.polyorama.core.photos.Gallery
import io.github.bogdanr.polyorama.core.photos.PhotoSelection
import io.github.bogdanr.polyorama.core.photos.RecentIds
import io.github.bogdanr.polyorama.core.photos.WallPlaylist

/**
 * Which photos one wall of the "Galerie" shows (photo gallery plan v1 D4), fetched on its own
 * thread so the GL thread only reads ([idAt]).
 *
 *  - A collection (`c1..c8`): the list resolved by [ImmichService.resolve], frozen at the hour
 *    the scene started, so every wall gets the same list; this wall takes its [Gallery.share] and
 *    plays it as a [WallPlaylist] (reshuffled every pass). Nothing is sent between the walls.
 *  - An art collection (`a1..a32`, art gallery plan): its works, from the replicated file, dealt
 *    like a collection; the images come from the offline cache ([io.github.bogdanr.polyorama.agent.gallery.ArtCache]).
 *  - The whole library (`all`): each wall draws its own random photos (no shared list of tens of
 *    thousands), remembers the last ones shown and skips exclusions. Play index -> photo is
 *    assigned once and kept while the scene [need]s it, so a frame never flips by itself.
 */
class GalleryFeed(
    private val immich: ImmichService,
    private val art: io.github.bogdanr.polyorama.agent.gallery.ArtStore,
    val slot: String,
    private val seed: Long,
    private val t0Ms: Long,
    private val wall: Int,
    private val walls: Int,
) {
    enum class Status { LOADING, READY, NOT_CONFIGURED, NO_COLLECTION, EMPTY, OFFLINE }

    @Volatile var status = Status.LOADING
        private set
    /** Photos in the collection (all walls), or assigned so far in library mode. */
    @Volatile var photos = 0
        private set
    @Volatile var lastError: String? = null
        private set

    val collectionName: String? get() = when {
        slot == Gallery.ALL -> null
        isArt -> pack?.title(lang)
        else -> try { immich.book().slot(slot)?.name } catch (e: Exception) { null }
    }

    /** An art collection (`a1..a32`, art gallery plan): its works come from [art], not Immich. */
    val isArt = ArtShelf.isSlot(slot)
    /** The art collection as this run plays it (null: Immich, or not found yet). */
    @Volatile var pack: ArtPack? = null
        private set
    @Volatile var lang = "en"

    private val library = slot == Gallery.ALL
    @Volatile private var playlist: WallPlaylist? = null
    private val assigned = HashMap<Long, String>()
    @Volatile private var needed = LongArray(0)
    private val recent = RecentIds(RECENT)
    private val pool = ArrayDeque<String>()
    private var excluded: Set<String> = emptySet()
    private var excludedAtMs = 0L
    private val lock = Object()
    @Volatile private var running = true
    private val worker = Thread({ loop() }, "gallery-feed").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }

    /** The photo at play index [index] of this wall, or null (not known yet). GL thread. */
    fun idAt(index: Long): String? =
        if (library) synchronized(assigned) { assigned[index] } else playlist?.at(index)

    /** Library mode: the play indexes the scene shows or shows next (the rest is forgotten). */
    fun need(indexes: LongArray) {
        if (!library || indexes.contentEquals(needed)) return
        needed = indexes.copyOf()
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
                if (isArt) { artStep(); continue }
                if (!immich.client.configured) { status = Status.NOT_CONFIGURED; pause(5000); continue }
                if (library) libraryStep() else {
                    if (playlist == null) {
                        val ids = immich.resolve(slot, t0Ms - t0Ms % 3_600_000L)
                        if (ids.isEmpty()) { status = Status.EMPTY; pause(60_000); continue }
                        playlist = WallPlaylist(Gallery.share(ids, seed, walls, wall), PhotoSelection.mix(seed, wall.toLong()))
                        photos = ids.size
                        status = Status.READY
                        AgentLog.add("gallery: $slot = ${ids.size} photos, wall ${wall + 1}/$walls")
                    }
                    pause(60_000) // the list stays frozen for this run
                }
                lastError = null
            } catch (e: ImmichClient.ApiError) {
                lastError = e.message
                when {
                    e.code == 404 -> { status = Status.NO_COLLECTION; pause(15_000) }
                    e.code == 0 -> { status = Status.NOT_CONFIGURED; pause(5000) }
                    e.code == 401 || e.code == 403 -> { status = Status.OFFLINE; pause(60_000) } // key refused
                    else -> { if (playlist == null && !(library && photos > 0)) status = Status.OFFLINE; pause(maxOf(5000L, immich.client.backoffMs())) }
                }
            } catch (e: Exception) {
                if (!running) break
                lastError = e.message ?: e.javaClass.simpleName
                if (status != Status.READY) status = Status.OFFLINE
                pause(10_000)
            }
        }
    }

    /**
     * Art mode: this wall's share of the collection's works, shuffled per pass or in the curator's
     * order. Every wall reads the same file (replicated), so they agree without talking. An edited
     * collection (new sha) is dealt again.
     */
    private fun artStep() {
        val p = art.bySlot(slot)
        if (p == null) { pack = null; playlist = null; status = Status.NO_COLLECTION; pause(10_000); return }
        if (p.sha != pack?.sha) {
            val ids = p.items.map { it.key }
            val mine = if (p.look.sequence) {
                if (ids.size >= walls) ids.filterIndexed { i, _ -> i % walls == wall } else ids.drop(wall % ids.size) + ids.take(wall % ids.size)
            } else Gallery.share(ids, seed, walls, wall)
            playlist = WallPlaylist(mine, PhotoSelection.mix(seed, wall.toLong()), p.look.sequence)
            pack = p
            photos = ids.size
            status = Status.READY
            AgentLog.add("gallery: $slot = art ${p.id} (${ids.size} works), wall ${wall + 1}/$walls")
        }
        pause(30_000)
    }

    /** Library mode: assign a random photo to every needed index that has none, forget the rest. */
    private fun libraryStep() {
        val now = System.currentTimeMillis()
        if (now - excludedAtMs > 3_600_000L) { excluded = immich.exclusions(); excludedAtMs = now }
        val want = needed
        val missing = synchronized(assigned) {
            assigned.keys.retainAll(want.toHashSet())
            want.filter { it !in assigned }.sorted()
        }
        if (missing.isEmpty()) {
            if (status != Status.READY && photos > 0) status = Status.READY
            pause(2000)
            return
        }
        if (pool.size < missing.size) {
            val got = immich.client.random(BATCH)
            for (item in got) {
                if (item.id in recent || item.id in excluded || item.id in pool) continue
                if (!PhotoSelection.wallWorthy(item.fileName, item.width, item.height)) continue
                pool.addLast(item.id)
            }
            if (pool.isEmpty()) { pause(3000); return }
        }
        synchronized(assigned) {
            for (i in missing) {
                val id = pool.removeFirstOrNull() ?: break
                assigned[i] = id
                recent.add(id)
                photos++
            }
        }
        status = Status.READY
    }

    private companion object {
        const val BATCH = 48
        const val RECENT = 2000
    }
}
