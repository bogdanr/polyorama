package io.github.bogdanr.polyorama.agent.mood

import android.util.Base64
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Assets
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.MusicLibrary
import io.github.bogdanr.polyorama.core.room.RoomPlan
import io.github.bogdanr.polyorama.core.scene.MusicSync
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * `POST /mcp` (content packs v5): the projector as an MCP server (Streamable HTTP, JSON answers),
 * so an agent the user already runs (Claude Code, Claude Desktop) makes moods on the real walls.
 *
 *   claude mcp add --transport http polyorama http://<projector>:8400/mcp --header "Authorization: Bearer <token>"
 *
 * The tools are defined once in `web/engine/tools.json` (the Studio's agent reads the same file);
 * this class only binds an implementation to every tool marked `"on": [..., "mcp"]`.
 *
 * Work happens on a session ([MoodSessions]): the draft stays on the projector between calls, so a
 * call only carries what changes (one file, one edit, a URL), and the Studio shows it live.
 */
class McpServer(private val svc: AgentService) {
    private val http by lazy { MoodHttp(svc) }
    private val sessions get() = MoodHttp.sessions(svc)

    /** Tool definitions for MCP, from tools.json. */
    private val tools: List<JSONObject> by lazy {
        val txt = Assets.text(svc, "engine/tools.json") ?: error("engine/tools.json missing from this APK")
        val arr = JSONObject(txt).getJSONArray("tools")
        (0 until arr.length()).map { arr.getJSONObject(it) }.filter { t ->
            val on = t.optJSONArray("on")
            on != null && (0 until on.length()).any { on.getString(it) == "mcp" }
        }.onEach { require(it.getString("name") in BOUND) { "tools.json lists ${it.getString("name")} for mcp but McpServer has no implementation" } }
    }

    fun handle(m: String, body: ByteArray, @Suppress("UNUSED_PARAMETER") accept: String?): MoodHttp.Out {
        if (m == "GET") return MoodHttp.Out(405, Json.of("error" to "POST JSON-RPC to /mcp (no server-sent stream)"))
        if (m != "POST") return MoodHttp.Out(405, Json.of("error" to "POST only"))
        val txt = String(body, Charsets.UTF_8).trim()
        if (txt.startsWith("[")) {
            val arr = JSONArray(txt)
            val out = JSONArray()
            for (i in 0 until arr.length()) one(arr.getJSONObject(i))?.let { out.put(it) }
            return if (out.length() == 0) MoodHttp.Out(202, ByteArray(0)) else MoodHttp.Out(200, out.toString())
        }
        val r = try { JSONObject(txt) } catch (e: Exception) {
            return MoodHttp.Out(400, rpcError(null, -32700, "parse error").toString())
        }
        return one(r)?.let { MoodHttp.Out(200, it.toString()) } ?: MoodHttp.Out(202, ByteArray(0))
    }

    /** One JSON-RPC message: a reply, or null for a notification. */
    private fun one(r: JSONObject): JSONObject? {
        val id = r.opt("id")
        val method = r.optString("method")
        if (id == null || id == JSONObject.NULL) return null // notifications/initialized, cancelled…
        return try {
            val res = when (method) {
                "initialize" -> JSONObject()
                    .put("protocolVersion", r.optJSONObject("params")?.optString("protocolVersion")?.takeIf { it.isNotEmpty() } ?: "2025-03-26")
                    .put("capabilities", JSONObject().put("tools", JSONObject()))
                    .put("serverInfo", JSONObject().put("name", "polyorama").put("version", "${MoodHttp.ENGINE}"))
                    .put("instructions", INSTRUCTIONS)
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", JSONArray(tools.map { t ->
                    JSONObject().put("name", t.getString("name")).put("description", t.getString("description"))
                        .put("inputSchema", t.getJSONObject("input_schema"))
                }))
                "tools/call" -> call(r.getJSONObject("params"))
                else -> return rpcError(id, -32601, "unknown method $method")
            }
            JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", res)
        } catch (e: Exception) {
            rpcError(id, -32603, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun rpcError(id: Any?, code: Int, msg: String) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", msg))

    private fun call(params: JSONObject): JSONObject {
        val name = params.getString("name")
        val a = params.optJSONObject("arguments") ?: JSONObject()
        if (tools.none { it.getString("name") == name }) throw IllegalArgumentException("unknown tool $name")
        return try { run(name, a) } catch (e: IllegalArgumentException) { text(e.message ?: "bad arguments", error = true) }
    }

    /** The session this call works on: the one named, or the only/most recent one. */
    private fun sid(a: JSONObject): String {
        a.optString("session").takeIf { it.isNotEmpty() }?.let {
            require(sessions.meta(it) != null) { "no session $it (expired?): call open_session" }
            return it
        }
        return sessions.list().firstOrNull { it.by == BY }?.id ?: throw IllegalArgumentException("no session yet: call open_session first")
    }

    private fun get(path: String, q: Map<String, String> = emptyMap()) = http.handle("GET", path, q, ByteArray(0), null)
    private fun post(path: String, q: Map<String, String> = emptyMap(), body: ByteArray = ByteArray(0), type: String? = null) =
        http.handle("POST", path, q + ("by" to BY), body, type)

    private fun settings(a: JSONObject): Map<String, String> {
        val q = LinkedHashMap<String, String>()
        a.optJSONObject("settings")?.let { s -> for (k in s.keys()) q[k] = s.get(k).toString() }
        return q
    }

    private fun run(name: String, a: JSONObject): JSONObject {
        val S = "/api/moods/sessions"
        return when (name) {
            "contract" -> text(Assets.text(svc, "engine/CONTRACT.md") ?: "CONTRACT.md missing from this APK")
            "open_session" -> {
                val cont = a.optString("session")
                if (cont.isNotEmpty()) return result(get("$S/$cont")).withHint(cont)
                val q = LinkedHashMap<String, String>()
                a.optString("from_mood").takeIf { it.isNotEmpty() }?.let { q["from_mood"] = it }
                a.optString("from_example").takeIf { it.isNotEmpty() }?.let { q["from_example"] = it }
                a.optString("label").takeIf { it.isNotEmpty() }?.let { q["label"] = it }
                val o = post(S, q)
                if (o.code >= 400) return result(o)
                val id = JSONObject(String(o.body)).getString("id")
                result(o).withHint(id)
            }
            "list_sessions" -> result(get(S))
            "list_files" -> result(get("$S/${sid(a)}"))
            "read_file" -> {
                val n = a.getString("name")
                val b = sessions.file(sid(a), n) ?: throw IllegalArgumentException("no file $n")
                require(isText(n)) { "$n is not a text file" }
                text(String(b, Charsets.UTF_8))
            }
            "write_file" -> {
                val s = sid(a); val n = a.getString("name")
                require(isText(n)) { "write_file is for text files; use add_asset (URL) or the upload_url for $n" }
                writeAndCheck(s, n, a.getString("text").toByteArray())
            }
            "edit_file" -> {
                val s = sid(a); val n = a.getString("name")
                val old = sessions.file(s, n)?.toString(Charsets.UTF_8) ?: throw IllegalArgumentException("no file $n")
                val find = a.getString("find")
                val at = old.indexOf(find)
                require(at >= 0) { "find text not in $n (it must match exactly, whitespace too)" }
                require(old.indexOf(find, at + 1) < 0) { "find text occurs more than once in $n: include more context" }
                writeAndCheck(s, n, (old.substring(0, at) + a.getString("replace") + old.substring(at + find.length)).toByteArray())
            }
            "delete_file" -> result(post("$S/${sid(a)}/files/${a.getString("name")}", mapOf("delete" to "1")))
            "add_asset" -> addAsset(sid(a), a)
            "render_mood" -> {
                val q = LinkedHashMap(settings(a))
                a.optJSONArray("times")?.let { t -> q["times"] = (0 until t.length()).joinToString(",") { t.getDouble(it).toString() } }
                q["walls"] = a.optInt("walls", 3).coerceIn(1, 6).toString()
                result(post("$S/${sid(a)}/sheet", q))
            }
            "check_mood" -> result(post("$S/${sid(a)}/check", mapOf("measure" to "1")))
            "set_knobs" -> setKnobs(sid(a), a)
            "try_mood" -> {
                val q = LinkedHashMap<String, String>()
                q["target"] = if (a.optBoolean("all_walls", true)) "all" else "self"
                if (a.has("minutes")) q["ttl"] = (a.getDouble("minutes") * 60).toLong().toString()
                result(post("$S/${sid(a)}/trial", q))
            }
            "stop_trial" -> result(post("/api/moods/trial", mapOf("stop" to "1", "target" to "all")))
            "wall_photo" -> result(get("/api/moods/shot", a.optString("unit").takeIf { it.isNotEmpty() }?.let { mapOf("unit" to it) } ?: emptyMap()))
            "list_moods" -> result(get("/api/moods"))
            "get_mood_file" -> result(get("/api/moods/${a.getString("id")}/files/${a.getString("name")}"))
            "list_examples" -> {
                val idx = JSONObject(Assets.text(svc, "studio/examples/files.json") ?: "{}")
                val out = JSONArray()
                for (k in idx.keys()) {
                    val m = Assets.text(svc, "studio/examples/$k/mood.json")?.let { runCatching { JSONObject(it) }.getOrNull() }
                    out.put(JSONObject().put("id", k).put("files", idx.getJSONArray(k))
                        .put("about", m?.optString("description")?.ifEmpty { null } ?: m?.optString("technique")))
                }
                text(out.toString(2))
            }
            "read_example" -> {
                val id = a.getString("id")
                val names = JSONObject(Assets.text(svc, "studio/examples/files.json") ?: "{}").optJSONArray(id)
                    ?: throw IllegalArgumentException("no example $id")
                text((0 until names.length()).joinToString("\n\n") { i ->
                    val n = names.getString(i)
                    "=== $n ===\n" + (Assets.text(svc, "studio/examples/$id/$n") ?: "(missing)")
                })
            }
            "install_mood" -> result(post("$S/${sid(a)}/install"))
            "delete_mood" -> result(post("/api/moods/${a.getString("id")}/delete"))
            // ---- The room's 3D plan (one-app plan P2) ----
            "room_plan" -> svc.room.plan()?.let { p -> text(JSONObject().put("rev", p.rev).put("doc", JSONObject(p.json)).toString(2)) }
                ?: text("No room plan yet (rev 0): the user draws the room in the web UI › Room › 3D plan, or you write a new " +
                    "document {format: \"polyorama.room3d\", version: 2, room: {height, corners: [{x, y}…]} …} with save_room_plan rev 0.")
            "save_room_plan" -> when (val r = svc.room.savePlan(a.getJSONObject("doc").toString(), a.getLong("rev"), BY)) {
                is RoomPlan.Save.Ok -> text("Saved: rev ${r.next.rev}. The walls change only when the user applies it (Room › 3D plan › Apply to walls).")
                is RoomPlan.Save.Conflict -> text("Someone saved the plan meanwhile (rev ${r.current.rev}); nothing was changed. Theirs:\n" +
                    JSONObject(r.current.json).toString(2), error = true)
                is RoomPlan.Save.Bad -> text(r.error, error = true)
            }
            // ---- Music visuals (projectM presets) ----
            "music_visuals" -> {
                val lib = MusicLibrary.load(svc)
                val favs = MusicLibrary.favs(svc)
                val now = lib.current(svc.cluster.view().state, favs, svc.showMs())
                text(JSONObject().put("playing", now ?: JSONObject.NULL).put("visuals", JSONArray(lib.visuals.map { v ->
                    JSONObject().put("file", v.file).put("title", v.title).put("mood", v.mood).put("fav", v.file in favs)
                })).toString(2))
            }
            "play_music_visual" -> {
                val lib = MusicLibrary.load(svc)
                val e = MusicLibrary.play(svc, lib, a.getString("file"), a.optString("group").ifEmpty { MusicSync.ALL })
                if (e == null) text("Playing ${a.getString("file")} on every wall.") else text(e, error = true)
            }
            "set_music_mood" -> {
                val r = MusicLibrary.setMood(svc, a.getString("file"), a.getString("mood"), everywhere = true)
                val missed = r.walls.filterValues { it !in 200..299 }.keys
                if (r.error != null) text(r.error, error = true)
                else text("${a.getString("file")} is ${a.getString("mood")} on this wall" +
                    (if (r.walls.isEmpty()) "." else if (missed.isEmpty()) " and the ${r.walls.size} others." else "; not reached: ${missed.joinToString()}."))
            }
            else -> throw IllegalArgumentException("unknown tool $name")
        }
    }

    /** Writes a file and answers with the compile verdict, like the Studio does. */
    private fun writeAndCheck(s: String, n: String, b: ByteArray): JSONObject {
        val w = post("/api/moods/sessions/$s/files/$n", body = b, type = "application/octet-stream")
        if (w.code >= 400) return result(w)
        if (!sessions.files(s).orEmpty().containsKey("mood.json")) return text("saved $n (${b.size} bytes); write mood.json next")
        return result(post("/api/moods/sessions/$s/check"))
    }

    private fun setKnobs(s: String, a: JSONObject): JSONObject {
        a.optJSONObject("look")?.let { look ->
            val mj = sessions.file(s, "mood.json")?.toString(Charsets.UTF_8) ?: throw IllegalArgumentException("write mood.json first")
            val o = JSONObject(mj)
            val cur = o.optJSONObject("look") ?: JSONObject()
            for (k in look.keys()) cur.put(k, look.get(k))
            o.put("look", cur)
            post("/api/moods/sessions/$s/files/mood.json", body = o.toString(2).toByteArray(), type = "application/octet-stream")
        }
        return result(post("/api/moods/sessions/$s/settings", settings(a)))
    }

    /** add_asset: fetch an https URL (public hosts only) into the session and credit it. */
    private fun addAsset(s: String, a: JSONObject): JSONObject {
        val n = a.getString("name")
        val url = URL(a.getString("url"))
        require(url.protocol == "https") { "https URLs only" }
        val host = url.host.lowercase()
        require(!host.endsWith(".local") && !host.endsWith(".lan") && '.' in host && !host.matches(Regex("^[0-9.]+$")) && ':' !in host) {
            "public https hosts only (upload local files to the upload_url instead)"
        }
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 60_000; c.instanceFollowRedirects = true
        val bytes = try {
            require(c.responseCode in 200..299) { "${url.host}: HTTP ${c.responseCode}" }
            c.inputStream.use { inp ->
                val bos = java.io.ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val k = inp.read(buf); if (k < 0) break
                    bos.write(buf, 0, k)
                    require(bos.size() <= io.github.bogdanr.polyorama.core.mood.MoodPack.MAX_BYTES) { "asset too large" }
                }
                bos.toByteArray()
            }
        } finally { c.disconnect() }
        val w = post("/api/moods/sessions/$s/files/$n", body = bytes, type = "application/octet-stream")
        if (w.code >= 400) return result(w)
        sessions.file(s, "mood.json")?.toString(Charsets.UTF_8)?.let { mj ->
            val o = JSONObject(mj)
            val cr = o.optJSONArray("credits") ?: JSONArray()
            cr.put(JSONObject().put("file", n).put("source", a.optString("source").ifEmpty { url.toString() })
                .put("author", a.optString("author")).put("license", a.optString("license")))
            o.put("credits", cr)
            post("/api/moods/sessions/$s/files/mood.json", body = o.toString(2).toByteArray(), type = "application/octet-stream")
        }
        return text("added $n (${bytes.size} bytes), credited in mood.json")
    }

    /** Adds the upload hint and Studio link to an open_session answer. */
    private fun JSONObject.withHint(id: String): JSONObject {
        getJSONArray("content").put(JSONObject().put("type", "text").put("text",
            "session: $id — pass it to every tool. Follow it live: /studio/#session=$id\n" +
            "Upload a local file (image, sound): POST its raw bytes to /api/moods/sessions/$id/files/<name> on this projector " +
            "with the same Authorization header, e.g. curl --data-binary @owl.webp -H 'Authorization: Bearer …' http://<projector>:8400/api/moods/sessions/$id/files/owl.webp"))
        return this
    }

    private fun result(o: MoodHttp.Out): JSONObject {
        val content = JSONArray()
        if (o.type.startsWith("image/")) {
            content.put(JSONObject().put("type", "image").put("mimeType", o.type).put("data", Base64.encodeToString(o.body, Base64.NO_WRAP)))
        } else {
            content.put(JSONObject().put("type", "text").put("text", String(o.body, Charsets.UTF_8)))
        }
        return JSONObject().put("content", content).put("isError", o.code >= 400)
    }

    private fun text(s: String, error: Boolean = false) =
        JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", s))).put("isError", error)

    companion object {
        const val BY = "mcp"

        /** Every tool this server implements; tools.json must not list another one for mcp. */
        val BOUND = setOf(
            "contract", "open_session", "list_sessions", "list_files", "read_file", "write_file", "edit_file", "delete_file",
            "add_asset", "render_mood", "check_mood", "set_knobs", "try_mood", "stop_trial", "wall_photo", "list_moods",
            "get_mood_file", "list_examples", "read_example", "install_mood", "delete_mood",
            "room_plan", "save_room_plan", "music_visuals", "play_music_visual", "set_music_mood",
        )

        fun isText(n: String) = n.substringAfterLast('.').lowercase() in setOf("json", "glsl", "md", "txt")

        const val INSTRUCTIONS = "Polyorama projectors show 'moods': immersive scenes across 1-6 walls. A mood is a few text " +
            "files (mood.json + GLSL). Call `contract` first, then `open_session` (empty, from_example or from_mood). " +
            "The draft stays on the projector: write_file / edit_file send only what changes and answer with compile errors. " +
            "`render_mood` returns one contact sheet (rows = moments, columns = walls) — look at it. Then `check_mood` (cost on " +
            "the real GPU), `try_mood` on the real walls, `wall_photo`, and `install_mood` only when the user asks. " +
            "Also: `room_plan` / `save_room_plan` (the room in 3D: walls, openings, furniture, projectors, Kinects; saving " +
            "doesn't move the walls, the user applies it) and the music visuals (`music_visuals`, `play_music_visual`, " +
            "`set_music_mood`; never play strobe ones unless asked)."
    }
}
