package io.github.bogdanr.polyorama.agent.mood

import android.util.Base64
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.scene.ScenePreview
import io.github.bogdanr.polyorama.agent.scene.WallShot
import io.github.bogdanr.polyorama.core.mood.MoodPack
import io.github.bogdanr.polyorama.core.mood.MoodRegistry
import io.github.bogdanr.polyorama.core.scene.SceneDef
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * `/api/moods` (content packs v5): what the Studio, the `poly` tool and agents (MCP) use.
 *
 *   GET  /api/moods                         installed moods, this panel, the frame budgets
 *   POST /api/moods/check[?measure=1]       lint + compile here (+ cost here): nothing installed
 *   POST /api/moods/install                 check, store, compile, announce: every wall fetches it
 *   POST /api/moods/trial[?target=self|all&ttl=&seed=&<setting>=]   a draft on the walls, not installed
 *   POST /api/moods/trial?stop=1[&target=all]
 *   POST /api/moods/frame?t=&seed=&w=&h=&wall=&walls=&<setting>=   one frame drawn here, PNG
 *   GET  /api/moods/shot[?unit=&w=]         the frame this wall (or [unit]) really shows, PNG
 *   GET  /api/moods/<id>                    one mood (manifest, files, bench here)
 *   GET  /api/moods/<id>/pack[?sha=]        the `.polypack` (walls fetch from each other)
 *   GET  /api/moods/<id>/files/<name>       one file (remix in the Studio)
 *   POST /api/moods/<id>/bench              measure it again here
 *   POST /api/moods/<id>/delete             uninstall on every wall
 *   POST /api/moods/relay                   a call to an allowed AI/asset service for the Studio
 *
 * Sessions (a draft kept here between calls; MCP agents and the Studio send only what changes):
 *   GET  /api/moods/sessions                                   open sessions
 *   POST /api/moods/sessions[?from_mood=|from_example=&label=&by=]  open one (body: optional pack)
 *   GET  /api/moods/sessions/<s>                               label, rev, settings, files
 *   GET  /api/moods/sessions/<s>/files/<name>                  one file
 *   POST /api/moods/sessions/<s>/files/<name>[?delete=1]       write (raw bytes) or delete one file
 *   POST /api/moods/sessions/<s>/settings?<key>=<value>        preview setting values
 *   POST /api/moods/sessions/<s>/(check|frame|sheet|trial|install|close)   as above, on the session's files
 * Every change publishes a `mood_session` event (the Studio follows an agent live).
 *
 * A pack body is a `.polypack` (zip) or JSON `{"files": {"mood.json": "…", "atlas.webp": "data:…;base64,…"}}`.
 */
class MoodHttp(private val svc: AgentService) {
    class Out(
        val code: Int, val body: ByteArray, val type: String = "application/json",
        val stream: (OutputStream.() -> Unit)? = null,
    ) {
        constructor(code: Int, json: String) : this(code, json.toByteArray())
    }

    private fun ok(o: Any?) = Out(200, Json.write(o) + "\n")
    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))

    private val store get() = svc.moods

    fun handle(m: String, p: String, q: Map<String, String>, body: ByteArray, type: String?): Out = try {
        val rest = p.removePrefix("/api/moods").trim('/')
        when {
            m == "GET" && rest == "" -> ok(overview())
            m == "POST" && rest == "check" -> pack(body, type).let { ok(store.check(it, q["measure"] == "1").json()) }
            m == "POST" && rest == "install" -> pack(body, type).let { pk ->
                val r = store.install(pk)
                Out(if (r.ok) 200 else 422, Json.write(r.json()) + "\n")
            }
            m == "POST" && rest == "trial" -> trial(q, body, type)
            m == "POST" && rest == "frame" -> frame(pack(body, type), q)
            m == "GET" && rest == "shot" -> shot(q)
            // The phone's "Play on this phone" (plan phone-ui v5 round 2): an installed pack by id, as a
            // query (the phone allow-list is by path). 18+ moods don't exist while locked.
            m == "GET" && rest == "pack" -> packById(q["id"].orEmpty())
            m == "POST" && rest == "relay" -> Relay.call(body)
            rest == "sessions" || rest.startsWith("sessions/") -> session(m, rest.removePrefix("sessions").trim('/'), q, body, type)
            else -> one(m, rest, q)
        }
    } catch (e: IllegalArgumentException) {
        err(400, e.message ?: "bad request")
    }

    private fun packById(id: String): Out {
        if (io.github.bogdanr.polyorama.core.adult.AdultLabels.sceneHidden(id)) return err(404, "no mood $id")
        val pk = store.get(id) ?: return err(404, "no mood $id here")
        return Out(200, pk.zip(), "application/octet-stream")
    }

    private fun overview(): Json.Obj {
        val lab = MoodLab.instance
        return Json.obj(
            "engine" to ENGINE,
            "unit" to svc.store.unitId,
            "panel" to lab?.panel?.let { "${it.first}x${it.second}" },
            "budget_ms" to Json.obj("60" to MoodLab.budget(60), "30" to MoodLab.budget(30), "20" to MoodLab.budget(20), "15" to MoodLab.budget(15)),
            // No mood is slowed under this by the projector while a smaller background can save it (core MoodBench).
            "floor_fps" to io.github.bogdanr.polyorama.core.mood.MoodBench.FLOOR_FPS,
            "limits" to Json.obj("files" to MoodPack.MAX_FILES, "bytes" to MoodPack.MAX_BYTES, "atlas_bytes" to MoodLab.ATLAS_MAX, "types" to MoodPack.TYPES.sorted()),
            "trial" to ScenePreview.active(svc.showMs())?.let { t -> Json.obj("id" to t.def.id, "draft" to (t.pack != null), "left_s" to (t.untilMs - svc.showMs()) / 1000) },
            "moods" to store.json(),
        )
    }

    private fun one(m: String, rest: String, q: Map<String, String>): Out {
        val id = rest.substringBefore('/')
        val sub = rest.substringAfter('/', "")
        val e = MoodRegistry.get(id)
        // An 18+ mood doesn't exist while locked (adult lock plan v3).
        if (io.github.bogdanr.polyorama.core.adult.AdultLabels.sceneHidden(id)) return err(404, "no mood $id")
        return when {
            m == "GET" && sub == "" -> store.json().firstOrNull { it["id"] == id }?.let { ok(it) } ?: err(404, "no mood $id")
            m == "GET" && sub == "pack" -> {
                val pk = store.get(id) ?: return err(404, "no mood $id here")
                if (q["sha"] != null && q["sha"] != pk.sha) return err(409, "have ${pk.sha}, not ${q["sha"]}")
                Out(200, pk.zip(), "application/octet-stream")
            }
            m == "GET" && sub.startsWith("files/") -> {
                val f = store.file(id, sub.removePrefix("files/")) ?: return err(404, "no such file")
                Out(200, f.readBytes(), mime(f.name))
            }
            m == "POST" && sub == "bench" -> {
                val pk = store.get(id) ?: return err(404, "no mood $id here")
                ok(store.check(pk, measure = true).json())
            }
            m == "POST" && sub == "delete" -> {
                if (e == null && store.get(id) == null) return err(404, "no mood $id")
                svc.adult.forget(io.github.bogdanr.polyorama.core.adult.AdultLabels.scene(id))
                ok(Json.obj("deleted" to store.delete(id)))
            }
            else -> err(404, "unknown /api/moods route")
        }
    }

    // ---- Sessions -----------------------------------------------------------------------------

    private val sessions get() = Companion.sessions(svc)

    private fun session(m: String, rest: String, q: Map<String, String>, body: ByteArray, type: String?): Out {
        val by = q["by"]?.takeIf { it.isNotBlank() } ?: "studio"
        if (rest == "") return when (m) {
            "GET" -> ok(Json.obj("sessions" to sessions.list().map { it.json() }))
            "POST" -> {
                val files: Map<String, ByteArray> = when {
                    q["from_mood"] != null -> store.get(q["from_mood"]!!)?.files ?: return err(404, "no mood ${q["from_mood"]}")
                    q["from_example"] != null -> example(q["from_example"]!!) ?: return err(404, "no example ${q["from_example"]}")
                    body.isNotEmpty() -> pack(body, type).files
                    else -> emptyMap()
                }
                val s = sessions.create(files, q["label"] ?: q["from_mood"] ?: q["from_example"] ?: "", by)
                ok(s.json(listing(s.id)))
            }
            else -> err(405, "GET or POST")
        }
        val id = rest.substringBefore('/')
        val sub = rest.substringAfter('/', "")
        val meta = sessions.meta(id) ?: return err(404, "no session $id (it may have expired: open_session again)")
        fun pk() = sessions.pack(id)!!
        return when {
            m == "GET" && sub == "" -> ok(meta.json(listing(id)))
            m == "GET" && sub.startsWith("files/") -> {
                val n = sub.removePrefix("files/")
                sessions.file(id, n)?.let { Out(200, it, mime(n)) } ?: err(404, "no file $n")
            }
            m == "POST" && sub.startsWith("files/") -> {
                val n = sub.removePrefix("files/")
                val s = if (q["delete"] == "1") sessions.remove(id, n, by) else sessions.put(id, n, body, by)
                ok(s.json(listing(id)))
            }
            m == "POST" && sub == "settings" -> {
                val keys = pk().manifest?.sceneDef()?.settings?.map { it.key }?.toSet().orEmpty()
                ok(sessions.setParams(id, q.filterKeys { it in keys }, by).json())
            }
            m == "POST" && sub == "close" -> ok(Json.obj("closed" to sessions.close(id)))
            m == "POST" && sub == "check" -> ok(store.check(pk(), q["measure"] == "1").json())
            m == "POST" && sub == "frame" -> frame(pk(), meta.params + q)
            m == "POST" && sub == "sheet" -> sheet(pk(), meta.params + q)
            m == "POST" && sub == "trial" -> trial(meta.params + q, pk().zip(), "application/zip")
            m == "POST" && sub == "install" -> store.install(pk()).let { r -> Out(if (r.ok) 200 else 422, Json.write(r.json()) + "\n") }
            else -> err(404, "unknown session route $sub")
        }
    }

    private fun listing(id: String) = sessions.files(id).orEmpty().map { it.key to it.value.size }

    /** An example mood from the APK (`web/studio/examples/<id>/`). */
    private fun example(id: String): Map<String, ByteArray>? {
        val idx = io.github.bogdanr.polyorama.agent.Assets.text(svc, "studio/examples/files.json") ?: return null
        val names = JSONObject(idx).optJSONArray(id) ?: return null
        return (0 until names.length()).associate { i ->
            val n = names.getString(i)
            n to (io.github.bogdanr.polyorama.agent.Assets.get(svc, "studio/examples/$id/$n", false)?.bytes ?: return null)
        }
    }

    /**
     * One contact sheet (the same picture the Studio's render_mood gives): rows = moments
     * (`times=5,60,600`), columns = walls side by side (`walls=3`), drawn on this GPU.
     */
    private fun sheet(pk: MoodPack, q: Map<String, String>): Out {
        val lab = MoodLab.instance ?: return err(503, "no GL lab on this unit")
        if (!pk.ok) return Out(422, Json.write(store.check(pk, false).json()) + "\n")
        val def = pk.manifest!!.sceneDef()
        val times = q["times"]?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }?.take(6)?.ifEmpty { null } ?: listOf(5.0, 60.0, 600.0)
        val walls = (q["walls"]?.toIntOrNull() ?: 3).coerceIn(1, 6)
        val (pw, ph) = lab.panel
        val w = (q["w"]?.toIntOrNull() ?: (1440 / walls).coerceAtMost(480)).coerceIn(120, 640)
        val h = w * ph / pw
        val label = 18
        val out = android.graphics.Bitmap.createBitmap(w * walls + (walls - 1) * 2, times.size * (h + label), android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(android.graphics.Color.rgb(24, 24, 28))
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.rgb(200, 200, 210); textSize = 13f; isAntiAlias = true }
        val params = params(def, q)
        val seed = q["seed"]?.toLongOrNull() ?: 7L
        for ((row, t) in times.withIndex()) {
            val y = row * (h + label)
            c.drawText("t = ${t}s", 4f, y + 14f, paint)
            for (wall in 0 until walls) {
                val png = lab.frame(pk, params, t, seed, w, h, wall.toDouble(), 1.0, walls.toDouble()).getOrElse {
                    out.recycle(); return err(422, it.message ?: "could not draw")
                }
                val b = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size) ?: continue
                c.drawBitmap(b, (wall * (w + 2)).toFloat(), (y + label).toFloat(), null)
                b.recycle()
            }
        }
        val bos = java.io.ByteArrayOutputStream()
        out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, bos)
        out.recycle()
        return Out(200, bos.toByteArray(), "image/jpeg")
    }

    // ---- Drafts on the walls ------------------------------------------------------------------

    private fun trial(q: Map<String, String>, body: ByteArray, type: String?): Out {
        val all = q["target"] == "all"
        if (q["stop"] == "1") {
            ScenePreview.stop()
            HomeActivity.current?.sceneTrialChanged()
            if (all) forward("/api/moods/trial?stop=1&target=self", null, null)
            return ok(Json.obj("active" to false))
        }
        val pk = pack(body, type)
        val res = store.check(pk, measure = false)
        if (!res.ok) return Out(422, Json.write(res.json()) + "\n")
        val def = pk.manifest!!.sceneDef()
        val params = params(def, q)
        val seed = q["seed"]?.toLongOrNull() ?: (java.util.Random().nextLong() and 0xFFFF_FFFFL)
        val t0 = q["t0"]?.toLongOrNull() ?: svc.showMs()
        val ttl = (q["ttl"]?.toLongOrNull() ?: 900L).coerceIn(5L, 14_400L)
        val home = HomeActivity.current ?: return err(409, "launcher not in front")
        ScenePreview.start(def, params, seed, t0, ttl * 1000, pk)
        home.sceneTrialChanged()
        AgentLog.add("moods: draft ${def.id} ${pk.sha} on this wall (${ttl}s)")
        val walls = if (all) {
            // The same draft, seed and start on every wall: they compute the same room.
            val extra = q.filterKeys { it !in setOf("target", "seed", "t0", "ttl", "token") }
                .entries.joinToString("") { "&${enc(it.key)}=${enc(it.value)}" }
            forward("/api/moods/trial?target=self&seed=$seed&t0=$t0&ttl=$ttl$extra", pk.zip(), "application/zip")
        } else emptyMap()
        return ok(Json.obj("active" to true, "id" to def.id, "sha" to pk.sha, "seed" to seed, "t0_ms" to t0, "ttl_s" to ttl,
            "issues" to res.json()["issues"], "walls" to walls))
    }

    /** Sends to every other wall in parallel; unit address -> HTTP code (-1: unreachable). */
    private fun forward(target: String, body: ByteArray?, type: String?): Map<String, Int> {
        val addrs = svc.store.peerAddrs()
        val out = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val ts = addrs.map { a ->
            Thread {
                val r = Peers.request(a, "POST", target, 20_000, body ?: ByteArray(0), type ?: "application/x-www-form-urlencoded")
                out[a] = r.code
            }.apply { isDaemon = true; start() }
        }
        ts.forEach { it.join(25_000) }
        return out
    }

    // ---- Pictures for the Studio and agents ---------------------------------------------------

    private fun frame(pk: MoodPack, q: Map<String, String>): Out {
        val lab = MoodLab.instance ?: return err(503, "no GL lab on this unit")
        if (!pk.ok) return Out(422, Json.write(store.check(pk, false).json()) + "\n")
        val def = pk.manifest!!.sceneDef()
        val (pw, ph) = lab.panel
        val w = q["w"]?.toIntOrNull() ?: pw
        val h = q["h"]?.toIntOrNull() ?: (w * ph / pw)
        val walls = (q["walls"]?.toIntOrNull() ?: 1).coerceIn(1, 12)
        val wall = (q["wall"]?.toIntOrNull() ?: 0).coerceIn(0, walls - 1)
        val r = lab.frame(pk, params(def, q), q["t"]?.toDoubleOrNull() ?: 10.0, q["seed"]?.toLongOrNull() ?: 7L,
            w, h, wall.toDouble(), 1.0, walls.toDouble())
        return r.fold({ Out(200, it, "image/png") }, { err(422, it.message ?: "could not draw") })
    }

    private fun shot(q: Map<String, String>): Out {
        val unit = q["unit"]
        if (unit != null && unit != svc.store.unitId) {
            val a = svc.store.addrOf(unit) ?: return err(404, "unknown unit $unit")
            val r = Peers.request(a, "GET", "/api/moods/shot?w=${q["w"] ?: 1280}", 8000)
            return if (r.ok) Out(200, r.body, "image/png") else err(502, "$unit: HTTP ${r.code}")
        }
        val png = WallShot.png((q["w"]?.toIntOrNull() ?: 1280).coerceIn(64, 1920))
            ?: return err(409, "nothing is drawn on this wall now (start a mood or a trial)")
        return Out(200, png, "image/png")
    }

    // ---- Bodies -------------------------------------------------------------------------------

    /** Values by setting key (`waves=storm`) or index; other keys are ignored here. */
    private fun params(def: SceneDef, q: Map<String, String>): List<Int> {
        val p = def.defaults().toMutableList()
        for ((k, v) in q) {
            val i = def.index(k)
            if (i < 0) continue
            val opts = def.settings[i].options
            p[i] = opts.indexOf(v).takeIf { it >= 0 } ?: v.toIntOrNull()?.takeIf { it in opts.indices }
                ?: throw IllegalArgumentException("$k=${opts.joinToString("|")}")
        }
        return p
    }

    private fun pack(body: ByteArray, type: String?): MoodPack {
        require(body.isNotEmpty()) { "send the pack: a .polypack (zip) or {\"files\": {name: text | data URL}}" }
        val zip = body.size > 4 && body[0] == 'P'.code.toByte() && body[1] == 'K'.code.toByte()
        if (zip || type?.startsWith("application/zip") == true) return MoodPack.unzip(body)
        val o = try { JSONObject(String(body, Charsets.UTF_8)) } catch (e: Exception) { throw IllegalArgumentException("body: not JSON (${e.message})") }
        val fs = o.optJSONObject("files") ?: throw IllegalArgumentException("body: missing \"files\"")
        val files = LinkedHashMap<String, ByteArray>()
        var total = 0
        for (n in fs.keys()) {
            require(MoodPack.nameOk(n)) { "file name not allowed: $n (letters, digits, . _ -; types ${MoodPack.TYPES.joinToString(",")})" }
            val v = fs.getString(n)
            val b = if (v.startsWith("data:") && v.contains(";base64,")) Base64.decode(v.substringAfter(";base64,"), Base64.DEFAULT)
                else v.toByteArray(Charsets.UTF_8)
            total += b.size
            require(total <= MoodPack.MAX_BYTES) { "pack larger than ${MoodPack.MAX_BYTES / 1048576} MB" }
            files[n] = b
        }
        require(files.size <= MoodPack.MAX_FILES) { "more than ${MoodPack.MAX_FILES} files" }
        return MoodPack(files)
    }

    companion object {
        /** The pack contract this APK draws (manifest `engine`). */
        const val ENGINE = 1

        @Volatile private var shared: MoodSessions? = null

        /** The one session store of this unit (ApiServer and McpServer share it). */
        fun sessions(svc: AgentService): MoodSessions = shared ?: synchronized(this) {
            shared ?: MoodSessions(svc.filesDir).also { shared = it }
        }

        private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

        fun mime(n: String) = when (n.substringAfterLast('.').lowercase()) {
            "png" -> "image/png"; "webp" -> "image/webp"; "jpg", "jpeg" -> "image/jpeg"
            "ogg", "opus" -> "audio/ogg"; "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "wav" -> "audio/wav"
            "json" -> "application/json"; "glsl", "md", "txt" -> "text/plain"
            else -> "application/octet-stream"
        }
    }
}

/**
 * The Studio's relay (content packs v5, Connections): a few services refuse calls straight from
 * a browser page (no CORS). The Studio then asks the projector, which makes the call and streams
 * the answer back. The key travels in that one request and is never stored or logged; only the
 * hosts below are reachable (no open proxy into the home network).
 */
object Relay {
    val HOSTS = setOf(
        "api.anthropic.com", "api.openai.com", "generativelanguage.googleapis.com",
        "api.elevenlabs.io", "api.sketchfab.com", "sketchfab.com", "media.sketchfab.com",
        "api.polyhaven.com", "dl.polyhaven.org", "cdn.polyhaven.com", "ambientcg.com", "acg-download.struffelproductions.com",
        "freesound.org", "cdn.freesound.org", "api.stability.ai", "api.replicate.com", "replicate.delivery",
    )
    const val MAX_OUT = 48 * 1024 * 1024

    fun call(body: ByteArray): MoodHttp.Out {
        val o = JSONObject(String(body, Charsets.UTF_8))
        val url = URL(o.getString("url"))
        require(url.protocol == "https") { "relay: https only" }
        require(url.host in HOSTS) { "relay: ${url.host} is not an allowed service (${HOSTS.joinToString(", ")})" }
        val c = url.openConnection() as HttpURLConnection
        c.requestMethod = o.optString("method", "GET").uppercase().also { require(it in setOf("GET", "POST")) { "relay: GET or POST" } }
        c.connectTimeout = 10_000
        c.readTimeout = 180_000
        c.instanceFollowRedirects = true
        o.optJSONObject("headers")?.let { h -> for (k in h.keys()) c.setRequestProperty(k, h.getString(k)) }
        val send = when {
            o.has("body_base64") -> Base64.decode(o.getString("body_base64"), Base64.DEFAULT)
            o.has("body") -> o.get("body").let { if (it is String) it else it.toString() }.toByteArray(Charsets.UTF_8)
            else -> null
        }
        if (send != null) {
            c.doOutput = true
            c.setFixedLengthStreamingMode(send.size)
            c.outputStream.use { it.write(send) }
        }
        val code = c.responseCode
        val type = c.contentType ?: "application/octet-stream"
        AgentLog.add("moods: relay ${c.requestMethod} ${url.host}${url.path} -> $code")
        return MoodHttp.Out(code, ByteArray(0), type, stream = {
            try {
                val inp = if (code < 400) c.inputStream else c.errorStream
                val buf = ByteArray(32 * 1024)
                var total = 0
                while (inp != null) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_OUT) break
                    write(buf, 0, n)
                    flush()
                }
            } finally { c.disconnect() }
        })
    }
}
