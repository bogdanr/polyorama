package io.github.bogdanr.polyorama.agent.video

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.cluster.Entry
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.seedVersion
import io.github.bogdanr.polyorama.core.video.ClipEdit
import io.github.bogdanr.polyorama.core.video.VideoBook
import io.github.bogdanr.polyorama.core.video.VideoClip

/**
 * What the editor did to each clip (trim, crop, look, loop, sound), once for the whole home: the
 * cluster document, one key per clip (`video.<file>`, [ClipEdit.encode]). The owner: 'I want our
 * simple editor to be tied to the clip, not to the projector.' A projector's playlist keeps the
 * clip's place on its own wall; whatever else its line says is what the clip looked like before it
 * had a shared edit (an older build still plays from it).
 *
 * The newest edit of a clip wins; a projector that was off catches up when it is back.
 */
object VideoEdits {
    /** One clip's edit and the version of it in the document (the editor tells its own save from someone else's by it). */
    class Shared(val edit: ClipEdit, val ver: String)

    @Volatile private var svc: AgentService? = null
    @Volatile private var all: Map<String, Shared> = emptyMap()

    /** Bumped on every change: what was built from the edits (the room's clip list) is stale. */
    @Volatile var rev = 0L
        private set

    fun start(svc: AgentService) {
        this.svc = svc
        load(svc)
        svc.store.onChange { es ->
            if (es.any { it.key.startsWith(Keys.VIDEO) }) {
                load(svc)
                // The player takes the new edit on its next frame; the pages ask again.
                VideoLibrary.touch()
                Events.publish("video", Json.write(Json.obj("files" to es.filter { it.key.startsWith(Keys.VIDEO) }.map { it.key.removePrefix(Keys.VIDEO) })))
            }
        }
        migrate(svc)
    }

    private fun load(svc: AgentService) {
        all = svc.store.doc.live(Keys.VIDEO).mapNotNull { e ->
            val edit = ClipEdit.decode(e.value) ?: return@mapNotNull null
            e.key.removePrefix(Keys.VIDEO) to Shared(edit, e.ver.encode())
        }.toMap()
        rev++
    }

    fun of(file: String): Shared? = all[file]

    fun all(): Map<String, Shared> = all

    /** The playlist entry as it plays: the clip's shared edit on this wall's placement. */
    fun apply(c: VideoClip): VideoClip = all[c.file]?.let { c.with(it.edit) } ?: c

    fun apply(book: VideoBook): VideoBook = if (all.isEmpty()) book else book.copy(clips = book.clips.map(::apply))

    /** Saves [edit] as [file]'s edit on every projector. */
    fun put(file: String, edit: ClipEdit, who: String?) {
        val svc = svc ?: return
        svc.store.put(Keys.video(file), edit.encode(), "video: $file edited by ${who ?: "?"}")
    }

    /** [from] was renamed [to]: its edit goes with it, in one write. */
    fun moved(from: String, to: String) {
        val svc = svc ?: return
        if (from == to) return
        val value = svc.store.doc.get(Keys.video(from)) ?: return
        svc.store.put(mapOf(Keys.video(from) to null, Keys.video(to) to value), "video: $from renamed $to")
    }

    /** The clip is gone from every projector. */
    fun forget(file: String) {
        val svc = svc ?: return
        if (svc.store.doc.get(Keys.video(file)) != null) svc.store.put(Keys.video(file), null, "video: $file deleted")
    }

    /**
     * Before clips had a shared edit each projector kept its own: what this one has becomes the
     * clip's, unless the clip has one already. Written as a seeded version, so it never replaces an
     * edit made since (or a delete) however late this projector is updated.
     */
    private fun migrate(svc: AgentService) {
        val doc = svc.store.doc
        val seed = seedVersion(svc.store.unitId)
        val entries = VideoLibrary.readBook(svc).clips
            .filter { !it.edit().untouched && doc.entry(Keys.video(it.file)) == null }
            .distinctBy { it.file }
            .map { Entry(Keys.video(it.file), it.edit().encode(), seed) }
        if (entries.isEmpty()) return
        svc.store.merge(entries, "this projector's playlist")
        AgentLog.add("video: ${entries.size} clip edit(s) of this projector are the room's now: ${entries.joinToString(", ") { it.key.removePrefix(Keys.VIDEO) }}")
    }
}
