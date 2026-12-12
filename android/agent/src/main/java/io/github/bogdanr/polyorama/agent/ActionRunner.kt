package io.github.bogdanr.polyorama.agent

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.launcher.LauncherPrefs
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.core.actions.ActionDef
import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.actions.Availability
import io.github.bogdanr.polyorama.core.actions.Kind
import io.github.bogdanr.polyorama.core.actions.Param
import io.github.bogdanr.polyorama.core.actions.Resolved
import io.github.bogdanr.polyorama.core.actions.Scope
import io.github.bogdanr.polyorama.core.actions.UnitState
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Runs catalogue actions ([Actions], plan web-ui v1 W3.1) on this unit, and group calls on the
 * whole cluster: a group call reaches every wall and **each unit runs it on itself**
 * ([Scope.WALL]); [Scope.SHARED] actions run once, here, and the cluster transport shows them
 * everywhere. Power goes through the same [io.github.bogdanr.polyorama.core.api.PowerPolicy] as
 * `POST /api/power`.
 */
class ActionRunner(private val svc: AgentService) {
    /** What one unit did with a call. */
    data class Result(val ok: Boolean, val result: String, val conflict: Boolean = false) {
        fun json(who: String) = Json.obj("unit" to who, "ok" to ok, "result" to result)
    }

    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "action-fanout").apply { isDaemon = true } }

    fun unitState() = UnitState(
        standbyProblem = svc.lampProblem(),
        interactive = svc.power.interactive,
        launcherInFront = HomeActivity.current != null,
    )

    // ---- Catalogue (GET /api/actions) -----------------------------------------------------------

    fun catalogue(): Json.Obj {
        val u = unitState()
        val open = svc.adultOrNull?.unlocked == true
        // 18+ actions and gallery collections only while the section is unlocked (adult plan v2,
        // lock plan v3). The revision follows what is listed, so Home Assistant rebuilds its
        // options when content is labelled, locked or unlocked and never keeps a hidden one.
        val list = if (open) Actions.all + Actions.adult else Actions.all.filter { !Actions.isAdult(it.id) }.map(::visibleOptions)
        val shown = list.joinToString(";") { a -> a.id + a.params.joinToString("") { "|" + it.options.joinToString(",") } }
        return Json.obj(
            "revision" to Actions.revision + (if (open) "-a" else "") + "-%08x".format(shown.hashCode()),
            "unit_id" to svc.store.unitId,
            "actions" to list.map { def(it, Actions.availability(it, u)) },
        )
    }

    /** [d] without its 18+ options (a labelled gallery collection); the default moves if it was one. */
    private fun visibleOptions(d: ActionDef): ActionDef {
        if (d.params.none { p -> p.options.any { Actions.isAdultOption(d, p.key, it) } }) return d
        return d.copy(params = d.params.map { p ->
            val keep = p.options.indices.filter { !Actions.isAdultOption(d, p.key, p.options[it]) }
            if (keep.size == p.options.size || keep.isEmpty()) p
            else keep.map { p.options[it] }.let { opts ->
                p.copy(options = opts, labels = keep.map { p.labels[it] }, aliases = p.aliases.filterValues { it in opts },
                    default = keep.indexOf(p.default).takeIf { it >= 0 } ?: 0)
            }
        })
    }

    private fun def(d: ActionDef, a: Availability) = Json.obj(
        "id" to d.id, "label" to d.label, "icon" to d.icon,
        "kind" to d.kind.name.lowercase(), "scope" to d.scope.name.lowercase(),
        "duration_ms" to d.durationMs,
        "params" to d.params.map(::param),
        "available" to a.state.name.lowercase(), "reason" to a.reason,
    )

    private fun param(p: Param) = Json.obj(
        "key" to p.key, "label" to p.label, "options" to p.options, "labels" to p.labels,
        "default" to p.options[p.default], "required" to p.required,
    )

    // ---- Running -------------------------------------------------------------------------------

    /** Parameters the unit remembers (scene settings), used when a call leaves them out. */
    fun storedDefaults(def: ActionDef): Map<String, String> {
        val scene = if (def.kind == Kind.SCENE) Scenes.byId(def.id.removePrefix(Actions.SCENE_PREFIX)) else null
        if (scene != null) {
            val p = ScenePrefs(svc).params(scene)
            return scene.settings.mapIndexed { i, s -> s.key to s.options[p.getOrElse(i) { s.default }] }.toMap()
        }
        val prefs = svc.cluster.prefs
        return when (def.id) {
            Actions.DISPLAY -> mapOf("mode" to prefs.display.name.lowercase())
            Actions.IDLE -> mapOf("mode" to prefs.idle.name.lowercase())
            else -> emptyMap()
        }
    }

    /**
     * Runs [r] on this wall. [atShowMs]: shared show time to start effects at (a group call starts
     * every wall together), null = now. [exempt]: a person at the remote (no automation limits).
     */
    fun runLocal(r: Resolved, atShowMs: Long?, exempt: Boolean, who: String): Result {
        val d = r.def
        // Ending the colour test is tidying up (a page being left, a room-wide end): a wall whose lamp
        // is off has no test any more and must not light up for it.
        if (d.id == Actions.COLOUR_TEST && r.values["colour"] == io.github.bogdanr.polyorama.core.colour.ColourTest.OFF && (svc.lamp.off || !svc.power.interactive)) {
            svc.colourTest(io.github.bogdanr.polyorama.core.colour.ColourTest.OFF)
            return Result(true, "ok")
        }
        // Any other action is someone using the wall (lamp plan 2026-10-18): the lamp comes on first.
        if (d.kind != Kind.POWER && (svc.lamp.off || !svc.power.interactive)) {
            svc.lamp.on("action ${d.id} by $who")
            Thread.sleep(400) // the black lamp-off screen closes: the launcher is back in front
        } else svc.lamp.touch("action ${d.id}")
        val a = Actions.availability(d, unitState())
        if (!a.ok) return Result(false, a.reason, conflict = true)
        val res = try {
            when (d.kind) {
                Kind.POWER -> power(d.id, exempt, who)
                Kind.LAUNCHER -> launcher(d, r.values)
                Kind.OVERLAY -> overlay(d.id)
                Kind.EFFECT -> effect(d, atShowMs)
                Kind.SCENE -> scene(d, r.values)
                Kind.VIDEO -> scene(Actions.sceneAction(Scenes.VIDEO), r.values)
            }
        } catch (e: Exception) {
            Result(false, "${e.javaClass.simpleName}: ${e.message}")
        }
        AgentLog.add("action ${d.id}${if (r.values.isEmpty()) "" else " " + r.values} by $who: ${res.result}")
        Events.publish("action", Json.write(Json.obj("id" to d.id, "params" to Json.obj(r.values.toList()), "ok" to res.ok, "result" to res.result, "by" to who)))
        return res
    }

    /**
     * Runs [r] on every wall: here, then each peer runs it on itself (`target=self`). SHARED
     * actions run once, here. Effects start together, [LEAD_MS] from now on the shared clock.
     * A non-[exempt] caller (an automation) is relayed with `ext=1`: peers apply its power limits too.
     */
    fun runAll(r: Resolved, exempt: Boolean, who: String, self: Boolean = true, only: Set<String>? = null): List<Pair<String, Result>> {
        val mineAllowed = self && (only == null || svc.store.unitId in only)
        val at = svc.showMs() + LEAD_MS
        val peers = if (r.def.scope == Scope.SHARED) {
            // Preserve whole-home automation semantics after playback transport became room-local.
            io.github.bogdanr.polyorama.core.cluster.RoomDispatch.leads(
                svc.store.members().filter { self || it.unitId != svc.store.unitId }, svc.store.unitId, only, svc.store::online)
                .filter { it.unitId != svc.store.unitId }.mapNotNull { svc.store.addrOf(it.unitId) }
        } else svc.store.peerAddrs().filter { only == null || svc.store.unitAt(it)?.let { u -> u in only } == true }
        val form = buildString {
            append("id=").append(enc(r.def.id)).append("&target=self&at=").append(at)
            if (!exempt) append("&ext=1")
            for ((k, v) in r.values) append('&').append(enc(k)).append('=').append(enc(v))
        }
        val remote = peers.map { ip -> ip to pool.submit(Callable { Peers.call(ip, "POST", "/api/actions/run", 6000, form) }) }
        val mine = if (mineAllowed) listOf("self" to runLocal(r, at, exempt, who)) else emptyList()
        return mine + remote.map { (ip, f) -> (svc.store.unitAt(ip) ?: ip) to peerResult(runCatching { f.get(8, TimeUnit.SECONDS) }.getOrElse { "error: timeout" }) }
    }

    /** A peer's JSON reply (or a transport error) as a [Result]. */
    fun peerResult(body: String): Result {
        if (body.startsWith("error:")) return Result(false, "unreachable (${body.removePrefix("error:").trim()})")
        return try {
            val o = org.json.JSONObject(body)
            val r = o.optJSONArray("results")?.optJSONObject(0) ?: o
            Result(r.optBoolean("ok", false), r.optString("result", r.optString("error", body.take(120))))
        } catch (e: Exception) {
            Result(false, body.take(120))
        }
    }

    /**
     * `standby` = lamp off, `wake` = lamp on (lamp plan 2026-10-18): the fast path, Android stays
     * awake. The same [io.github.bogdanr.polyorama.core.api.PowerPolicy] limits for automations.
     */
    private fun power(id: String, exempt: Boolean, who: String): Result {
        val lamp = svc.lamp
        val now = SystemClock.elapsedRealtime()
        val d = if (id == Actions.STANDBY) {
            svc.powerPolicy.standby(now, lamp.lit, svc.lampProblem(), exempt)
        } else {
            svc.powerPolicy.wake(now, lamp.lit, exempt)
        }
        if (!d.ok) return Result(false, d.reason, conflict = true)
        if (!d.run) return Result(true, d.reason)
        if (id != Actions.STANDBY) return Result(true, lamp.on("by $who"))
        // A wall that stayed lit says so: "Standby all" names it instead of counting it as done.
        val r = lamp.off("by $who", manual = true)
        return Result(lamp.off || !svc.power.interactive, r)
    }

    private fun launcher(d: ActionDef, v: Map<String, String>): Result {
        val p = svc.cluster.prefs
        when (d.id) {
            Actions.IDENTIFY -> {
                // The accent frame + number show over whatever this wall is playing (its own overlay),
                // so Identify works even when the launcher is not in front. Only where we may not draw
                // over apps do we fall back to the launcher's own tag (which does need it in front).
                return if (svc.identifyHere()) Result(true, "ok")
                else Result(false, "the launcher is not in front on this wall", conflict = true)
            }
            Actions.COLOUR_TEST -> {
                return if (svc.colourTest(v.getValue("colour"))) Result(true, "ok")
                else Result(false, "this wall may not draw over other apps", conflict = true)
            }
            Actions.GEOMETRY -> {
                val h = HomeActivity.current ?: return Result(false, "the launcher is not in front on this wall", conflict = true)
                h.runOnUiThread { h.openGeometry() }
                return Result(true, "ok")
            }
            Actions.DISPLAY -> p.display = LauncherPrefs.Display.valueOf(v.getValue("mode").uppercase())
            Actions.IDLE -> p.idle = LauncherPrefs.Idle.valueOf(v.getValue("mode").uppercase())
            else -> return Result(false, "not a launcher action")
        }
        svc.cluster.reconfigure()
        svc.publishLauncher()
        return Result(true, "ok")
    }

    private fun overlay(id: String): Result {
        val c = svc.cluster
        when (id) {
            Actions.SHOW_AMBIENT -> c.setOverlay(Overlay.AMBIENT)
            Actions.MENU -> if (c.view().state.overlay == Overlay.SCENE) c.stopScene() else c.setOverlay(Overlay.MENU)
        }
        return Result(true, "ok")
    }

    private fun effect(d: ActionDef, at: Long?): Result {
        val h = HomeActivity.current ?: return Result(false, "the launcher is not in front on this wall", conflict = true)
        val delay = ((at ?: svc.showMs()) - svc.showMs()).coerceIn(0, 10_000)
        h.runOnUiThread { h.effect(d.id, delay) }
        return Result(true, "ok")
    }

    private fun scene(d: ActionDef, v: Map<String, String>): Result {
        val def = Scenes.byId(d.id.removePrefix(Actions.SCENE_PREFIX)) ?: return Result(false, "no scene ${d.id}")
        val params = def.settings.map { s -> s.options.indexOf(v[s.key]).takeIf { it >= 0 } ?: s.default }
        if (!svc.cluster.startScene(def, params, java.util.Random().nextLong() and 0xFFFF_FFFFL)) {
            return Result(false, io.github.bogdanr.polyorama.core.adult.AdultGate.LOCKED)
        }
        return Result(true, "ok")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    companion object {
        /** Lead time of a group call: every wall gets it before the shared start. */
        const val LEAD_MS = 1200L
    }
}
