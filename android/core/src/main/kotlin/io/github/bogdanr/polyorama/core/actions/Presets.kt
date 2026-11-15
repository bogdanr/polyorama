package io.github.bogdanr.polyorama.core.actions

import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Named presets (plan web-ui v1 W3.2, v2 W5'.5): an ordered list of catalogue actions with the
 * walls they apply to and a delay, e.g. "Intrare" (wake + wake sweep) or "Liniște"
 * (standby). A PIR automation calls one preset instead of scripting the steps.
 *
 * A run is leaderless: the unit that receives it picks a start time slightly in the future on the
 * shared show clock and hands the same (preset, start) to every unit. Each unit then runs, on
 * its own wall, only the steps meant for it ([plan]); [Scope.SHARED] steps run on the unit that
 * received the call (the lead), since the cluster transport already shows them everywhere.
 */
data class Step(
    val action: String,
    val params: Map<String, String> = emptyMap(),
    /** Wall indices (0 = left); empty = every wall. */
    val walls: List<Int> = emptyList(),
    val delayMs: Long = 0,
) {
    fun appliesTo(wall: Int) = walls.isEmpty() || wall in walls
}

data class Preset(val id: String, val name: String, val steps: List<Step>)

/**
 * Every preset of the cluster, replicated last-writer-wins like the launcher state: newer =
 * higher [rev], then higher [writer] (a unit id). Each unit stores the newest book it has seen.
 */
data class PresetBook(val rev: Long, val writer: String, val presets: List<Preset>) {
    fun newerThan(o: PresetBook) = rev > o.rev || (rev == o.rev && writer > o.writer)

    fun byId(id: String) = presets.firstOrNull { it.id == id }

    /** A new revision written by [writer], with [presets] as the whole list. */
    fun edit(writer: String, presets: List<Preset>) = PresetBook(rev + 1, writer, presets)
}

object Presets {
    const val MAX_PRESETS = 32
    const val MAX_STEPS = 16
    const val MAX_DELAY_MS = 10 * 60_000L
    const val MAX_WALLS = io.github.bogdanr.polyorama.core.cluster.Walls.MAX + 1

    /** Lead time of a run: every unit gets the call before the start, even in Wi-Fi power save. */
    const val LEAD_MS = 1500L

    /** Shipped presets (rev 0: any edit anywhere replaces them). Names are user data, not UI text. */
    val DEFAULTS = PresetBook(0, "", listOf(
        Preset("intrare", "Intrare", listOf(
            Step(Actions.WAKE),
            Step(Actions.SWEEP, delayMs = 4000),
        )),
        Preset("liniste", "Liniște", listOf(
            Step(Actions.STANDBY),
        )),
    ))

    /** "Liniște de seară" -> "liniste_de_seara": stable ids for HA entities and URLs. */
    fun slug(name: String): String {
        val ascii = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return ascii.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(32).ifEmpty { "preset" }
    }

    /** Null if [p] is valid, else why not (for a 400). Parameters are checked against the catalogue. */
    fun validate(p: Preset): String? {
        if (!p.id.matches(Regex("[a-z0-9_]{1,32}"))) return "id '${p.id}': 1-32 of a-z 0-9 _"
        if (p.name.isBlank() || p.name.length > 40 || p.name.any { it < ' ' }) return "${p.id}: name must be 1-40 characters"
        if (p.steps.isEmpty() || p.steps.size > MAX_STEPS) return "${p.id}: 1-$MAX_STEPS steps"
        for ((i, s) in p.steps.withIndex()) {
            val def = Actions.byId(s.action) ?: return "${p.id} step ${i + 1}: unknown action '${s.action}'"
            if (def.coming) return "${p.id} step ${i + 1}: '${s.action}' is not available yet"
            Actions.resolve(s.action, s.params).second?.let { return "${p.id} step ${i + 1}: $it" }
            if (s.delayMs !in 0..MAX_DELAY_MS) return "${p.id} step ${i + 1}: delay 0..${MAX_DELAY_MS / 1000} s"
            if (s.walls.any { it !in 0 until MAX_WALLS }) return "${p.id} step ${i + 1}: walls 0..${MAX_WALLS - 1}"
        }
        return null
    }

    fun validate(list: List<Preset>): String? {
        if (list.size > MAX_PRESETS) return "at most $MAX_PRESETS presets"
        val dup = list.groupBy { it.id }.filterValues { it.size > 1 }.keys.firstOrNull()
        if (dup != null) return "preset id '$dup' used twice"
        return list.firstNotNullOfOrNull(::validate)
    }

    /** One step due at [atMs] (shared show time) on this unit. */
    data class Due(val atMs: Long, val index: Int, val step: Step)

    /**
     * The steps unit [wall] runs for a run starting at [startMs]: those addressed to its wall,
     * minus the [Scope.SHARED] ones unless it is the [lead]. In start order (stable for ties).
     */
    fun plan(p: Preset, wall: Int, startMs: Long, lead: Boolean): List<Due> =
        p.steps.withIndex()
            .filter { (_, s) -> s.appliesTo(wall) }
            .filter { (_, s) -> lead || Actions.byId(s.action)?.scope != Scope.SHARED }
            .map { (i, s) -> Due(startMs + s.delayMs, i, s) }
            .sortedWith(compareBy({ it.atMs }, { it.index }))

    // ---- Text codec (files/presets.txt and peer sync): one record per line, fields URL-encoded.
    //   book <rev> <writer>
    //   preset <id> <name>
    //   step <action> <delayMs> <walls|-> <k=v&k=v|->

    fun encode(b: PresetBook): String = buildString {
        append("book ${b.rev} ${enc(b.writer.ifEmpty { "-" })}\n")
        for (p in b.presets) {
            append("preset ${enc(p.id)} ${enc(p.name)}\n")
            for (s in p.steps) {
                val walls = if (s.walls.isEmpty()) "-" else s.walls.joinToString(",")
                val params = if (s.params.isEmpty()) "-" else s.params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
                append("step ${enc(s.action)} ${s.delayMs} $walls $params\n")
            }
        }
    }

    /** Null if the text is not a valid book (a corrupt file or a bad peer: keep what we have). */
    fun decode(text: String): PresetBook? = try {
        decodeOrThrow(text)
    } catch (e: RuntimeException) {
        null
    }

    private fun decodeOrThrow(text: String): PresetBook? {
        var rev = -1L
        var writer = ""
        val presets = mutableListOf<Preset>()
        var cur: Preset? = null
        fun flush() { cur?.let { presets += it }; cur = null }
        for (line in text.lines()) {
            val f = line.trim().split(' ')
            when (f[0]) {
                "" -> {}
                "book" -> { rev = f[1].toLong(); writer = dec(f[2]).let { if (it == "-") "" else it } }
                "preset" -> { flush(); cur = Preset(dec(f[1]), dec(f[2]), emptyList()) }
                "step" -> {
                    val c = cur ?: return null
                    val walls = if (f[3] == "-") emptyList() else f[3].split(',').map { it.toInt() }
                    val params = if (f[4] == "-") emptyMap() else f[4].split('&').associate { kv ->
                        dec(kv.substringBefore('=')) to dec(kv.substringAfter('=', ""))
                    }
                    cur = c.copy(steps = c.steps + Step(dec(f[1]), params, walls, f[2].toLong()))
                }
                else -> return null
            }
        }
        flush()
        val kept = migrate(presets)
        return if (rev < 0 || validate(kept) != null) null else PresetBook(rev, writer, kept)
    }

    /**
     * Presets written before an action was retired ([Actions.RETIRED]): drop those steps, and a
     * preset left without steps. Retired parameter values are mapped by [Param.parse] already.
     */
    fun migrate(list: List<Preset>): List<Preset> =
        list.map { p -> p.copy(steps = p.steps.filter { it.action !in Actions.RETIRED }) }.filter { it.steps.isNotEmpty() }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
}

/**
 * Cluster identity (plan web-ui v2 W5'.2): every unit starts with its own random id and adopts
 * the smallest id it sees among its peers, so a cluster converges on one id without a leader.
 * Home Assistant uses it to group the walls under one cluster device.
 */
object ClusterId {
    fun valid(id: String?) = id != null && id.matches(Regex("[0-9a-f]{16}"))

    /** The id a unit holding [mine] keeps after seeing [theirs]. */
    fun merge(mine: String, theirs: String?): String =
        if (valid(theirs) && (!valid(mine) || theirs!! < mine)) theirs!! else mine
}
