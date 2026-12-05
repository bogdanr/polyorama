package io.github.bogdanr.polyorama.core.mood

/**
 * What the cluster document says about moods (content packs v5) and what this projector must do
 * about it. Pure logic, so it is tested on the host; the agent does the fetching and deleting.
 *
 * Document: `mood.<id>` = `<sha> <source unit>`. Installing writes the key; every projector then
 * fetches the pack from the source (or any member that has the same sha) and checks the sha.
 */
object MoodSync {
    data class Want(val id: String, val sha: String, val source: String)

    fun encode(sha: String, source: String) = "$sha $source"

    fun decode(id: String, v: String?): Want? {
        val p = v?.trim()?.split(' ') ?: return null
        if (p.size < 2 || p[0].isEmpty()) return null
        return Want(id, p[0], p[1])
    }

    class Plan(val fetch: List<Want>, val delete: List<String>)

    /**
     * [wanted]: live `mood.*` entries (id -> value); [deleted]: ids whose key is a tombstone;
     * [local]: id -> sha installed here. Fetch what differs, delete what was uninstalled. A mood
     * the document never heard of stays (a pack installed before the cluster formed): the agent
     * announces it instead.
     */
    fun plan(wanted: Map<String, String>, deleted: Set<String>, local: Map<String, String>): Plan {
        val w = wanted.mapNotNull { (id, v) -> decode(id, v) }
        val fetch = w.filter { local[it.id] != it.sha }
        val delete = local.keys.filter { it in deleted && it !in wanted }
        return Plan(fetch, delete)
    }

    /**
     * A pack that could not be fetched is asked for again: after 30 s, 2 min and 10 min, then not
     * until the document changes or the app starts. It was asked for once, when the app started
     * or the document changed, and never again: after every wall of a home was updated at the
     * same moment (2026-12-05) three of eight had no wall to fetch from yet ("no wall had it"), or
     * measured the pack while still starting and refused it, and stayed without the home's moods.
     * [tries]: how many times it failed so far (1 = the first). Null: no more.
     */
    fun retryInS(tries: Int): Long? = RETRY_S.getOrNull(tries - 1)

    private val RETRY_S = listOf(30L, 120L, 600L)

    /** Local moods the document doesn't list at all (neither live nor tombstone): to announce. */
    fun unannounced(wanted: Map<String, String>, deleted: Set<String>, local: Map<String, String>): List<String> =
        local.keys.filter { it !in wanted && it !in deleted }.sorted()
}
