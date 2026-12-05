package io.github.bogdanr.polyorama.agent.mood

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.mood.MoodRegistry
import io.github.bogdanr.polyorama.core.mood.MoodSync
import java.io.File
import java.util.concurrent.Executors

/**
 * The mood packs on this projector (content packs v5): `files/moods/<id>/` holds the pack's
 * files plus `.sha`. Installing checks the pack ([MoodPack]), asks the GL lab to compile and
 * measure it ([MoodLab]), stores it, updates [MoodRegistry] (so it appears in every list) and
 * writes `mood.<id>` to the cluster document; the other walls then fetch it from us.
 *
 * Only what can't run is refused (no visual, a compile error, far too slow on this GPU, out of
 * memory). Everything else is advice in the reply.
 */
class MoodStore(private val svc: AgentService) {
    private val dir = File(svc.filesDir, "moods").apply { mkdirs() }
    private val fetchPool = Executors.newSingleThreadExecutor { r -> Thread(r, "mood-fetch").apply { isDaemon = true } }
    /** Last benchmark per id (from install or a later `bench`). */
    private val benches = java.util.concurrent.ConcurrentHashMap<String, MoodLab.Bench>()

    /** Asks again for the packs that could not be fetched (core MoodSync.retryInS). */
    private val retry = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mood-retry").apply { isDaemon = true } }
    /** How many times fetching a pack failed, by id and sha. */
    private val failed = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun start() {
        reload()
        svc.store.onChange { es -> if (es.any { it.key.startsWith(Keys.MOOD) }) fetchPool.execute { sync() } }
        fetchPool.execute { sync() }
    }

    /** Installed packs (id -> sha). */
    fun local(): Map<String, String> = dir.listFiles().orEmpty().filter { it.isDirectory }
        .mapNotNull { d -> File(d, SHA).takeIf { it.exists() }?.readText()?.trim()?.let { d.name to it } }.toMap()

    fun get(id: String): MoodPack? {
        val d = File(dir, id)
        if (!d.isDirectory || !File(d, SHA).exists()) return null
        return MoodPack(d.listFiles().orEmpty().filter { it.isFile && MoodPack.nameOk(it.name) }.associate { it.name to it.readBytes() })
    }

    fun bench(id: String): MoodLab.Bench? = benches[id]

    /** What this projector's bench chose for [id]: background scale and fps (kept across reboots). */
    class Tuning(val scale: Float, val fps: Int)

    fun tuning(id: String): Tuning? {
        benches[id]?.let { if (it.verdict != io.github.bogdanr.polyorama.core.mood.MoodBench.Verdict.REFUSE) return Tuning(it.scale, it.fps) }
        val f = File(File(dir, id), TUNING)
        val p = (if (f.exists()) f.readText().trim().split(' ') else return null)
        val s = p.getOrNull(0)?.toFloatOrNull() ?: return null
        val fps = p.getOrNull(1)?.toIntOrNull() ?: return null
        return Tuning(s, fps)
    }

    /** A file of an installed pack (sound loops, served to the Studio). */
    fun file(id: String, name: String): File? =
        File(File(dir, id), name).takeIf { MoodPack.nameOk(name) && it.isFile && local().containsKey(id) }

    /** Reads every pack and replaces the registry. */
    @Synchronized
    fun reload() {
        val entries = local().mapNotNull { (id, sha) ->
            val p = get(id) ?: return@mapNotNull null
            val m = p.manifest ?: return@mapNotNull null
            if (m.id != id) return@mapNotNull null
            MoodRegistry.Entry(m, sha)
        }
        MoodRegistry.set(entries, Catalog.reserved)
        Events.publish("moods", Json.write(Json.obj("moods" to entries.map { Json.obj("id" to it.manifest.id, "sha" to it.sha) })))
    }

    class Result(val ok: Boolean, val pack: MoodPack, val issues: List<io.github.bogdanr.polyorama.core.mood.MoodIssue>, val bench: MoodLab.Bench?, val error: String? = null) {
        fun json(): Json.Obj = Json.obj(
            "ok" to ok, "id" to pack.manifest?.id, "sha" to pack.sha, "bytes" to pack.size(),
            "error" to error,
            "issues" to issues.map { Json.obj("level" to it.level.name.lowercase(), "file" to it.file, "line" to it.line, "message" to it.message) },
            "bench" to bench?.json(),
        )
    }

    /**
     * Checks [p] without installing: lint, compile on this GPU, and (if [measure]) the cost here.
     * The verdict is the same one [install] would give.
     */
    fun check(p: MoodPack, measure: Boolean): Result {
        if (!p.ok) return Result(false, p, p.issues, null, "the pack has errors")
        val m = p.manifest!!
        if (m.id in Catalog.reserved) return Result(false, p, p.issues, null, "\"${m.id}\" is a built-in scene; pick another id")
        val lab = MoodLab.instance ?: return Result(true, p, p.issues, null) // no GL lab (tests): lint only
        val c = lab.compile(p)
        val issues = p.issues + c.issues
        if (!c.ok) return Result(false, p, issues, null, "does not compile on this projector")
        if (!measure) return Result(true, p, issues, null)
        val b = lab.bench(p)
        return when {
            b == null -> Result(true, p, issues, null)
            b.verdict == io.github.bogdanr.polyorama.core.mood.MoodBench.Verdict.REFUSE -> Result(false, p, issues, b, b.why)
            else -> Result(true, p, issues, b)
        }
    }

    /** Installs [p] here and (if [announce]) tells the cluster. */
    @Synchronized
    fun install(p: MoodPack, announce: Boolean = true, measure: Boolean = true): Result {
        val r = check(p, measure)
        if (!r.ok) return r
        val id = p.manifest!!.id
        val tmp = File(dir, ".$id.tmp").apply { deleteRecursively(); mkdirs() }
        for ((n, b) in p.files) File(tmp, n).writeBytes(b)
        File(tmp, SHA).writeText(p.sha)
        r.bench?.takeIf { it.verdict != io.github.bogdanr.polyorama.core.mood.MoodBench.Verdict.REFUSE }?.let { File(tmp, TUNING).writeText("${it.scale} ${it.fps}") }
        val d = File(dir, id)
        d.deleteRecursively()
        if (!tmp.renameTo(d)) return Result(false, p, r.issues, r.bench, "could not store the pack")
        r.bench?.let { benches[id] = it }
        MoodLab.instance?.cache(p) // compile now: starting it later is only a program-binary load
        reload()
        AgentLog.add("moods: installed $id ${p.sha} (${p.size() / 1024} KB)${r.bench?.let { ", ${it.summary()}" } ?: ""}")
        if (announce) svc.store.put(Keys.mood(id), MoodSync.encode(p.sha, svc.store.unitId), "mood $id installed")
        return r
    }

    /** Uninstalls here and (if [announce]) on every wall. */
    @Synchronized
    fun delete(id: String, announce: Boolean = true): Boolean {
        val d = File(dir, id)
        val had = d.exists()
        d.deleteRecursively()
        benches.remove(id)
        MoodLab.instance?.forget(id)
        if (had) { reload(); AgentLog.add("moods: removed $id") }
        if (announce && svc.store.doc.get(Keys.mood(id)) != null) svc.store.put(Keys.mood(id), null, "mood $id removed")
        return had
    }

    /** What the document asks for: fetch packs we lack, drop the uninstalled, announce our own. */
    fun sync() {
        val wanted = svc.store.doc.live(Keys.MOOD).associate { it.key.removePrefix(Keys.MOOD) to it.value!! }
        val deleted = svc.store.doc.entries().filter { it.key.startsWith(Keys.MOOD) && it.deleted }.map { it.key.removePrefix(Keys.MOOD) }.toSet()
        val local = local()
        val plan = MoodSync.plan(wanted, deleted, local)
        for (id in plan.delete) delete(id, announce = false)
        var again: Long? = null
        for (w in plan.fetch) {
            val key = "${w.id} ${w.sha}"
            if (fetch(w)) { failed.remove(key); continue }
            val n = (failed[key] ?: 0) + 1
            failed[key] = n
            MoodSync.retryInS(n)?.let { s -> again = minOf(again ?: s, s) }
        }
        again?.let { s ->
            AgentLog.add("moods: asking again in $s s")
            retry.schedule({ fetchPool.execute { sync() } }, s, java.util.concurrent.TimeUnit.SECONDS)
        }
        for (id in MoodSync.unannounced(wanted, deleted, local)) {
            svc.store.put(Keys.mood(id), MoodSync.encode(local.getValue(id), svc.store.unitId), "mood $id found here")
        }
    }

    /** Fetches [w] from its source, else from any wall that has it; checks the hash. True when it is installed here now. */
    private fun fetch(w: MoodSync.Want): Boolean {
        val addrs = (listOfNotNull(svc.store.addrOf(w.source)) + svc.store.peerAddrs()).distinct()
        for (a in addrs) {
            val r = Peers.request(a, "GET", "/api/moods/${w.id}/pack?sha=${w.sha}", 20_000)
            if (!r.ok) continue
            val p = try { MoodPack.unzip(r.body) } catch (e: Exception) { continue }
            if (p.sha != w.sha) continue
            val res = install(p, announce = false)
            if (!res.ok) AgentLog.add("moods: ${w.id} from $a refused here: ${res.error}")
            return res.ok
        }
        AgentLog.add("moods: ${w.id} ${w.sha}: no wall had it")
        return false
    }

    fun json(): List<Json.Obj> = MoodRegistry.all().filter { !AdultLabels.sceneHidden(it.manifest.id) }.map { e ->
        val m = e.manifest
        Json.obj(
            "id" to m.id, "sha" to e.sha, "r18" to AdultLabels.labelled(AdultLabels.scene(m.id)), "version" to m.version, "name" to m.name, "hint" to m.hint, "row" to m.row,
            "fps" to m.fps, "look" to Json.obj("grade" to m.look.grade, "bloom" to m.look.bloom, "exposure" to m.look.exposure, "off" to m.look.off),
            "settings" to m.settings.map { s -> Json.obj("key" to s.key, "options" to s.options, "default" to s.default, "label" to s.label) },
            "files" to (get(m.id)?.files?.mapValues { it.value.size } ?: emptyMap<String, Int>()),
            "bench" to benches[m.id]?.json(),
            "credits" to m.credits,
        )
    }

    companion object {
        const val SHA = ".sha"
        const val TUNING = ".tuning"
    }
}
