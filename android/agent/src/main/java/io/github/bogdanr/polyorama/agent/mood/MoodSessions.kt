package io.github.bogdanr.polyorama.agent.mood

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.mood.MoodPack
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/**
 * Mood sessions (content packs v5, MCP fix): a draft kept on the projector between calls, so an
 * outside agent (Claude Code over `/mcp`) or the Studio only sends what changes — one file, one
 * edit, one asset — instead of the whole pack (up to 24 MB) on every call.
 *
 * A session is a folder `files/mood-sessions/<id>/` with the pack files and `.meta.json` (label,
 * who opened it, revision, knob values). Every change bumps the revision and publishes a
 * `mood_session` event, which is how the Studio follows an agent's work live.
 *
 * Kept small on purpose: at most [MAX] sessions (the oldest untouched one goes first), each
 * dropped after [TTL_MS] without a change. Only this unit holds a session; nothing is replicated.
 */
class MoodSessions(root: File) {
    private val dir = File(root, "mood-sessions").apply { mkdirs() }
    private val rnd = SecureRandom()

    class Meta(val id: String, val label: String, val by: String, val rev: Long, val updated: Long, val params: Map<String, String>) {
        fun json(files: List<Pair<String, Int>>? = null): Json.Obj = Json.obj(
            "id" to id, "label" to label, "by" to by, "rev" to rev, "updated_ms" to updated, "settings" to params,
            "files" to files?.map { Json.obj("name" to it.first, "bytes" to it.second) },
        )
    }

    @Synchronized
    fun create(files: Map<String, ByteArray>, label: String, by: String): Meta {
        prune()
        val id = newId()
        val d = File(dir, id).apply { mkdirs() }
        for ((n, b) in files) { require(MoodPack.nameOk(n)) { "file name not allowed: $n" }; File(d, n).writeBytes(b) }
        val m = Meta(id, label.take(60).ifEmpty { "Untitled mood" }, by.take(20), 1, System.currentTimeMillis(), emptyMap())
        writeMeta(m)
        AgentLog.add("moods: session $id opened by $by (${files.size} files)")
        publish(m, "open", null)
        return m
    }

    fun list(): List<Meta> = dir.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { meta(it.name) }
        .filter { System.currentTimeMillis() - it.updated < TTL_MS }.sortedByDescending { it.updated }

    fun meta(id: String): Meta? {
        if (!ID.matches(id)) return null
        val f = File(File(dir, id), META)
        if (!f.isFile) return null
        return try {
            val o = JSONObject(f.readText())
            val p = o.optJSONObject("settings")
            Meta(id, o.optString("label"), o.optString("by"), o.optLong("rev"), o.optLong("updated"),
                p?.keys()?.asSequence()?.associateWith { p.get(it).toString() }.orEmpty())
        } catch (e: Exception) { null }
    }

    /** Files of session [id] by name (null: no such session). */
    fun files(id: String): Map<String, ByteArray>? {
        meta(id) ?: return null
        return File(dir, id).listFiles().orEmpty().filter { it.isFile && MoodPack.nameOk(it.name) }
            .sortedBy { it.name }.associate { it.name to it.readBytes() }
    }

    fun pack(id: String): MoodPack? = files(id)?.let { MoodPack(it) }

    fun file(id: String, name: String): ByteArray? {
        if (meta(id) == null || !MoodPack.nameOk(name)) return null
        return File(File(dir, id), name).takeIf { it.isFile }?.readBytes()
    }

    /** Writes one file; returns the new meta. Enforces the pack limits on the whole session. */
    @Synchronized
    fun put(id: String, name: String, bytes: ByteArray, by: String): Meta {
        val m = meta(id) ?: throw IllegalArgumentException("no session $id (open_session first)")
        require(MoodPack.nameOk(name)) { "file name not allowed: $name (letters, digits, . _ -; types ${MoodPack.TYPES.joinToString(",")})" }
        val d = File(dir, id)
        val others = d.listFiles().orEmpty().filter { it.isFile && it.name != name && MoodPack.nameOk(it.name) }
        require(others.size + 1 <= MoodPack.MAX_FILES) { "more than ${MoodPack.MAX_FILES} files" }
        require(others.sumOf { it.length() } + bytes.size <= MoodPack.MAX_BYTES) { "pack larger than ${MoodPack.MAX_BYTES / 1048576} MB" }
        val tmp = File(d, ".$name.tmp")
        tmp.writeBytes(bytes)
        require(tmp.renameTo(File(d, name))) { "could not write $name" }
        return bump(m, "put", name, by)
    }

    @Synchronized
    fun remove(id: String, name: String, by: String): Meta {
        val m = meta(id) ?: throw IllegalArgumentException("no session $id")
        val f = File(File(dir, id), name)
        require(MoodPack.nameOk(name) && f.isFile) { "no file $name" }
        f.delete()
        return bump(m, "delete", name, by)
    }

    @Synchronized
    fun setParams(id: String, params: Map<String, String>, by: String): Meta {
        val m = meta(id) ?: throw IllegalArgumentException("no session $id")
        return bump(Meta(m.id, m.label, m.by, m.rev, m.updated, m.params + params), "settings", null, by)
    }

    @Synchronized
    fun close(id: String): Boolean {
        val m = meta(id) ?: return false
        File(dir, id).deleteRecursively()
        publish(m, "close", null)
        return true
    }

    private fun bump(m: Meta, op: String, file: String?, by: String): Meta {
        val n = Meta(m.id, m.label, m.by, m.rev + 1, System.currentTimeMillis(), m.params)
        writeMeta(n)
        publish(n, op, file, by)
        return n
    }

    private fun writeMeta(m: Meta) {
        val o = JSONObject().put("label", m.label).put("by", m.by).put("rev", m.rev).put("updated", m.updated)
            .put("settings", JSONObject(m.params as Map<*, *>))
        File(File(dir, m.id), META).writeText(o.toString())
    }

    /** `mood_session` event: the Studio fetches only the file that changed. */
    private fun publish(m: Meta, op: String, file: String?, by: String = m.by) {
        try {
            Events.publish("mood_session", Json.write(Json.obj("id" to m.id, "label" to m.label, "by" to by, "op" to op, "file" to file, "rev" to m.rev, "settings" to m.params)))
        } catch (e: Throwable) { /* no event bus (tests) */ }
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        val all = dir.listFiles().orEmpty().filter { it.isDirectory }
        for (d in all) {
            val m = meta(d.name)
            if (m == null || now - m.updated > TTL_MS) d.deleteRecursively()
        }
        val live = list()
        if (live.size >= MAX) live.drop(MAX - 1).forEach { File(dir, it.id).deleteRecursively() }
    }

    private fun newId(): String {
        val a = "abcdefghjkmnpqrstuvwxyz23456789"
        return "s" + (1..9).map { a[rnd.nextInt(a.length)] }.joinToString("")
    }

    companion object {
        const val MAX = 8
        const val TTL_MS = 7L * 24 * 3600 * 1000
        private const val META = ".meta.json"
        val ID = Regex("^s[a-z0-9]{9}$")
    }
}
