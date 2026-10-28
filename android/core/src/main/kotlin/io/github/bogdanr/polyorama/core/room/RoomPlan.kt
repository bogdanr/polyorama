package io.github.bogdanr.polyorama.core.room

/**
 * The room's 3D plan (one-app plan P2): the Planner's `polyorama.room3d` document, kept in the
 * cluster document as `plan.<room id>` so every wall, phone and browser opens the same room.
 * The walls never read it to draw (that is [Room]); it is the editor's source, and "Apply to
 * walls" turns it into a [Room] edit ([PlannerImport]).
 *
 * Stored as one value: `<rev> <saved ms> <who> <json>`, the JSON compact and on one line. [rev]
 * counts saves, so an editor that started from an older plan gets a conflict instead of
 * overwriting someone else's work.
 */
object RoomPlan {
    const val FORMAT = "polyorama.room3d"
    /** Plans are a few kB; this keeps one inside a cluster-document value with room to spare. */
    const val MAX_CHARS = 96_000

    data class Stored(val rev: Long, val ms: Long, val by: String, val json: String)

    fun encode(s: Stored): String = "${s.rev} ${s.ms} ${clean(s.by)} ${s.json}"

    fun decode(v: String?): Stored? {
        val p = v?.split(' ', limit = 4)?.takeIf { it.size == 4 } ?: return null
        val rev = p[0].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val json = p[3].takeIf { it.startsWith("{") } ?: return null
        return Stored(rev, p[1].toLongOrNull() ?: 0, p[2], json)
    }

    /** Who saved it, as one word (a caller name may have spaces). */
    fun clean(who: String): String = who.trim().replace(Regex("\\s+"), "_").ifEmpty { "-" }.take(60)

    sealed class Save {
        data class Ok(val next: Stored) : Save()
        data class Conflict(val current: Stored) : Save()
        data class Bad(val error: String) : Save()
    }

    /**
     * The next stored plan from [json] (already validated and compacted by the caller), or why
     * not. [baseRev]: the revision the editor started from (0 = it saw no plan; null = don't check,
     * a deliberate "keep mine").
     */
    fun save(cur: Stored?, json: String, baseRev: Long?, who: String, nowMs: Long): Save {
        if (baseRev != null && baseRev != (cur?.rev ?: 0L)) return Save.Conflict(cur ?: return Save.Bad("no plan to replace"))
        if (!json.startsWith("{")) return Save.Bad("doc: a JSON object")
        if (json.length > MAX_CHARS) return Save.Bad("the plan is too big (${json.length} > $MAX_CHARS characters)")
        if (cur != null && cur.json == json) return Save.Ok(cur)
        return Save.Ok(Stored((cur?.rev ?: 0L) + 1, nowMs, clean(who), json))
    }
}
