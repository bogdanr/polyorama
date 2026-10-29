package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.actions.Preset
import io.github.bogdanr.polyorama.core.actions.PresetBook
import io.github.bogdanr.polyorama.core.actions.Presets
import io.github.bogdanr.polyorama.core.actions.Step
import io.github.bogdanr.polyorama.core.cluster.Keys
import org.json.JSONArray
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Named presets of the cluster (plan web-ui v1 W3.2, cluster plan v1 C3.3).
 *
 *  - The [PresetBook] is one key of the replicated cluster document ([Keys.PRESETS]); an edit on
 *    any wall is a new version of that key, replicated like every cluster setting. The old
 *    whole-book sync (`/api/presets/sync`) is only accepted from agents not yet updated.
 *  - A run: the receiving unit (lead) picks a start on the shared show clock, sends the preset
 *    itself to every member (so an older book there doesn't matter), and each unit schedules
 *    only its own steps ([Presets.plan]).
 */
class PresetStore(private val svc: AgentService, private val runner: ActionRunner) {
    private val sched = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "presets").apply { isDaemon = true } }

    val book: PresetBook
        get() = svc.store.doc.get(Keys.PRESETS)?.let(Presets::decode) ?: Presets.DEFAULTS

    val clusterId: String get() = svc.store.identity.clusterId

    init {
        svc.store.onChange { es -> if (es.any { it.key == Keys.PRESETS }) Events.publish("presets", Json.write(json())) }
    }

    fun stop() = sched.shutdownNow()

    // ---- Book ------------------------------------------------------------------------------------

    /** A book from an agent that still uses the whole-book sync: adopted if newer. */
    @Synchronized
    fun offer(b: PresetBook, from: String): Boolean {
        if (!b.newerThan(book)) return false
        svc.store.put(Keys.PRESETS, Presets.encode(b), "presets rev ${b.rev} from $from")
        return true
    }

    /** Replaces the whole list (web UI, HA): a new revision, replicated to every wall. */
    @Synchronized
    fun replace(list: List<Preset>): String? {
        Presets.validate(list)?.let { return it }
        val b = book.edit(svc.store.unitId, list)
        svc.store.put(Keys.PRESETS, Presets.encode(b), "presets rev ${b.rev}")
        return null
    }

    // ---- Runs ------------------------------------------------------------------------------------

    /**
     * Runs [p] with this unit as the lead: every peer gets the preset and the start time and runs
     * its own steps. Returns per-unit results of the hand-off (steps run later, on time).
     */
    fun runAll(p: Preset, exempt: Boolean, who: String, self: Boolean = true, only: Set<String>? = null): List<Pair<String, ActionRunner.Result>> {
        val start = svc.showMs() + Presets.LEAD_MS
        val one = Presets.encode(PresetBook(book.rev, book.writer, listOf(p)))
        val form = "id=${enc(p.id)}&target=self&start=$start&book=${enc(one)}" + if (exempt) "" else "&ext=1"
        val leads = io.github.bogdanr.polyorama.core.cluster.RoomDispatch.leads(
            svc.store.members().filter { self || it.unitId != svc.store.unitId }, svc.store.unitId, only, svc.store::online).map { it.unitId }.toSet()
        val futures = svc.store.peerAddrs().filter { only == null || svc.store.unitAt(it)?.let { u -> u in only } == true }.map { ip ->
            val roomLead = svc.store.unitAt(ip) in leads
            ip to java.util.concurrent.CompletableFuture.supplyAsync { Peers.call(ip, "POST", "/api/presets/run", 4000, form + if (roomLead) "&room_lead=1" else "") }
        }
        val mine = if (self && (only == null || svc.store.unitId in only))
            listOf("self" to runLocal(p, start, lead = true, exempt = exempt, who = who)) else emptyList()
        return mine + futures.map { (ip, f) ->
            (svc.store.unitAt(ip) ?: ip) to runner.peerResult(runCatching { f.get(6, TimeUnit.SECONDS) }.getOrElse { "error: timeout" })
        }
    }

    /** Schedules this wall's steps of [p] from [startMs] (shared show time). */
    fun runLocal(p: Preset, startMs: Long, lead: Boolean, exempt: Boolean, who: String): ActionRunner.Result {
        val due = Presets.plan(p, svc.cluster.prefs.wall, startMs, lead)
        AgentLog.add("preset ${p.id} by $who: ${due.size} step(s) on this wall from $startMs")
        Events.publish("preset", Json.write(Json.obj("id" to p.id, "name" to p.name, "steps" to due.size, "start_ms" to startMs, "by" to who)))
        for (d in due) {
            val delay = (d.atMs - svc.showMs()).coerceAtLeast(0)
            sched.schedule({
                // An 18+ step is skipped while locked (adult lock plan v3), logged like any refusal.
                val open = svc.adultOrNull?.unlocked == true
                val def = Actions.byId(d.step.action, open)
                val (r, err) = Actions.resolve(d.step.action, d.step.params, def?.let { runner.storedDefaults(it) }.orEmpty(), withAdult = open)
                if (r == null) AgentLog.add("preset ${p.id} step ${d.index + 1}: $err")
                else runner.runLocal(r, d.atMs, exempt, "preset:${p.id}")
            }, delay, TimeUnit.MILLISECONDS)
        }
        return ActionRunner.Result(true, "${due.size} step(s) scheduled")
    }

    // ---- JSON ------------------------------------------------------------------------------------

    fun json() = Json.obj(
        "rev" to book.rev,
        "writer" to book.writer,
        "presets" to book.presets.map(::presetJson),
    )

    private fun presetJson(p: Preset) = Json.obj(
        "id" to p.id, "name" to p.name,
        "steps" to p.steps.map { s ->
            Json.obj("action" to s.action, "params" to Json.obj(s.params.toList()), "walls" to s.walls, "delay_ms" to s.delayMs)
        },
    )

    /**
     * `[{"id"?,"name","steps":[{"action","params"?,"walls"?,"delay_ms"?}]}]` -> presets; a
     * missing id becomes the slug of the name. Throws on malformed input (-> 400).
     */
    fun parse(json: String): List<Preset> {
        val a = JSONArray(json)
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val name = o.getString("name").trim()
            val st = o.getJSONArray("steps")
            Preset(o.optString("id").ifEmpty { Presets.slug(name) }, name, (0 until st.length()).map { j ->
                val s = st.getJSONObject(j)
                val params = s.optJSONObject("params")?.let { po -> po.keys().asSequence().associateWith { po.get(it).toString() } } ?: emptyMap()
                val walls = s.optJSONArray("walls")?.let { w -> (0 until w.length()).map { w.getInt(it) } } ?: emptyList()
                Step(s.getString("action"), params, walls, s.optLong("delay_ms", 0))
            })
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
