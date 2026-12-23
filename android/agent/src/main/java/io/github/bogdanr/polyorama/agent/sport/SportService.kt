package io.github.bogdanr.polyorama.agent.sport

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.learn.LearnSync
import io.github.bogdanr.polyorama.agent.photos.ImmichService.Out
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.sport.Gear
import io.github.bogdanr.polyorama.core.sport.Group
import io.github.bogdanr.polyorama.core.sport.Level
import io.github.bogdanr.polyorama.core.sport.Programme
import io.github.bogdanr.polyorama.core.sport.SportAdult
import io.github.bogdanr.polyorama.core.sport.SportRec
import io.github.bogdanr.polyorama.core.sport.SportState
import io.github.bogdanr.polyorama.core.sport.Who
import java.util.Locale
import kotlin.random.Random

/**
 * Sport on this wall (plan sport-v1): who trains, the house's log ([SportLog]), and the phone's page.
 *
 * The adults are the cluster keys `sport.adult.<id>`; the children are Învățăm's own profiles, read here and never
 * changed except for a confirmed height. Each person's sessions, targets and records come only from the lines that
 * carry their id.
 *
 * HTTP ([handle], routed from the ApiServer):
 *
 *   GET  /api/sport                       the people (today's plan, estimates, sessions), and what the wall shows
 *   POST /api/sport/adult?[id=]&name=[&accent=]   add (no id) or change an adult
 *   POST /api/sport/gear?hand=&vest=&bar=&band=0|1&adjust=0|1   the weights in the house, kg ("5, 7.5, 10" or "2-20/2")
 *   POST /api/sport/forget?id=            drop an adult's profile (their lines stay in the log)
 *   POST /api/sport/open[?who=]           open Sport on this wall, for that person if given
 *   POST /api/sport/close                 leave it
 *   POST /api/sport/move?who=&session=&to=   a session belongs to someone else (to=- deletes it)
 *   GET  /api/sport/log[?writer=&after=]  members only ([LearnSync])
 */
class SportService(private val svc: AgentService) {
    val log: SportLog by lazy { SportLog(svc.filesDir, svc.store.unitId) }
    private val sync = LearnSync(svc, "sport", "/api/sport/log", { log }, ::publish)

    /** The screen is in front: it reads the body itself (no gesture menu meanwhile). */
    val open: Boolean get() = SportActivity.current != null

    fun start() {
        svc.store.onChange { es -> if (es.any { it.key.startsWith(SportAdult.KEY) || it.key == Gear.KEY }) publish() }
        Thread({ try { log } catch (e: Exception) { AgentLog.add("sport: log not read (${e.message})") } }, "sport-log").start()
        sync.start()
    }

    fun hasCamera() = svc.kinect.enabled && svc.kinect.state?.optBoolean("present") == true

    // ---- people -----------------------------------------------------------------------------------

    fun adults(): List<SportAdult> = svc.store.doc.live(SportAdult.KEY)
        .mapNotNull { SportAdult.decode(it.key.removePrefix(SportAdult.KEY), it.value) }.sortedBy { it.name }

    /** Everyone the wall may ask about: the adults, then the children (never a test profile). */
    fun people(): List<Who> = adults().map { Who.Adult(it) } + svc.learn.children().filter { !it.preview }.map { Who.Kid(it) }

    fun person(id: String?): Who? = people().firstOrNull { it.id == id }

    fun putAdult(id: String?, name: String, accent: Int?): SportAdult? {
        val n = Child.cleanName(name) ?: return null
        val old = id?.let { i -> adults().firstOrNull { it.id == i } ?: return null }
        val used = people().map { it.accent }.toSet()
        val a = old?.copy(name = n, accent = accent ?: old.accent) ?: SportAdult(newId(), n, accent ?: (0..5).firstOrNull { it !in used } ?: 0)
        svc.store.put(SportAdult.key(a.id), a.encode(), if (old == null) "sport add adult" else "sport change adult")
        return a
    }

    private fun newId(): String {
        val abc = "abcdefghijkmnpqrstuvwxyz23456789"
        while (true) {
            val id = String(CharArray(8) { abc[Random.nextInt(abc.length)] })
            if (svc.store.doc.get(SportAdult.key(id)) == null && svc.learn.child(id) == null) return id
        }
    }

    /**
     * [w] picked themselves while the camera read [cm]: a sample of their height, when it can be theirs (someone may
     * pick for another, or sit). A grown-up may always be taller than what is kept: the camera errs only downwards.
     */
    fun confirmHeight(w: Who, cm: Int) {
        if (cm !in 80..215) return
        val now = System.currentTimeMillis()
        val known = w.heightCm(now)
        if (known != null && (cm < known - HEIGHT_OFF_CM || cm > known + HEIGHT_OFF_CM && w !is Who.Adult)) return
        when (w) {
            is Who.Adult -> adults().firstOrNull { it.id == w.id }?.let { svc.store.put(SportAdult.key(w.id), it.withStature(now, cm).encode(), "sport height") }
            is Who.Kid -> svc.learn.confirmHeight(w.id, cm)
            is Who.Guest -> Unit
        }
    }

    /** The weights in the house; none known = only what the body alone can do. */
    fun gear(): Gear = Gear.decode(svc.store.doc.get(Gear.KEY))

    fun state(w: Who): SportState = if (w.kept) log.state(w.id) else SportState(emptyList())

    // ---- HTTP ---------------------------------------------------------------------------------------

    private fun ok(o: Any?) = Out(200, Json.write(o) + "\n")
    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))

    fun handle(method: String, path: String, q: Map<String, String>, caller: String?): Out? {
        if (path != "/api/sport" && !path.startsWith("/api/sport/")) return null
        return try {
            when {
                method == "GET" && path == "/api/sport" -> ok(overview())
                method == "GET" && path == "/api/sport/log" -> {
                    if (caller?.startsWith("peer") != true) return err(403, "cluster members only")
                    val w = q["writer"]
                    if (w == null) ok(Json.obj("writer" to log.writer, "writers" to log.writers()))
                    else ok(Json.obj("lines" to log.lines(w, q["after"]?.toLongOrNull() ?: 0L, LearnSync.PAGE)))
                }
                method == "POST" && path == "/api/sport/adult" -> {
                    putAdult(q["id"]?.takeIf { it.isNotEmpty() }, q["name"] ?: "", q["accent"]?.toIntOrNull()?.coerceIn(0, 5)) ?: return err(400, "name= (and a known id= to change someone)")
                    ok(overview())
                }
                method == "POST" && path == "/api/sport/gear" -> {
                    val was = gear()
                    val g = Gear(q["hand"]?.let { Gear.parse(it) } ?: was.hand, q["vest"]?.let { Gear.parse(it) } ?: was.vest,
                        q["bar"]?.let { Gear.parse(it) } ?: was.bar, q["band"]?.let { it == "1" || it == "true" } ?: was.band,
                        q["adjust"]?.let { it == "1" || it == "true" } ?: was.adjust)
                    svc.store.put(Gear.KEY, g.encode(), "sport weights by $caller")
                    ok(overview())
                }
                method == "POST" && path == "/api/sport/forget" -> {
                    val a = adults().firstOrNull { it.id == q["id"] } ?: return err(404, "no such adult")
                    svc.store.put(SportAdult.key(a.id), null, "sport forget by $caller")
                    ok(overview())
                }
                method == "POST" && path == "/api/sport/open" -> {
                    val who = q["who"]?.takeIf { it.isNotEmpty() }
                    if (who != null && person(who) == null) return err(404, "no such person")
                    if (!hasCamera()) return err(409, "this wall has no Kinect")
                    svc.catalog.openSport(who)
                    AgentLog.add("sport: open by $caller")
                    ok(Json.obj("ok" to true))
                }
                method == "POST" && path == "/api/sport/close" -> {
                    val a = SportActivity.current
                    a?.runOnUiThread { a.finish() }
                    ok(Json.obj("ok" to (a != null)))
                }
                method == "POST" && path == "/api/sport/move" -> {
                    val who = q["who"] ?: return err(400, "who=")
                    val s = q["session"]?.toLongOrNull() ?: return err(400, "session=")
                    val to = q["to"]?.takeIf { it == Who.GUEST || person(it) != null } ?: return err(400, "to= a person's id, or - to delete")
                    if (!move(who, s, to)) return err(404, "no such session")
                    ok(overview())
                }
                else -> err(404, "unknown sport call")
            }
        } catch (e: Exception) {
            AgentLog.add("sport: $method $path ${e.javaClass.simpleName}: ${e.message}")
            err(500, e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * The session [id] that [who] has now goes to [to] ([Who.GUEST] = to nobody). The lines keep the id they were
     * written with, so the move is written against that one, whoever has the session now.
     */
    fun move(who: String, id: Long, to: String): Boolean {
        if (log.state(who).sessions.none { it.id == id }) return false
        val wrote = log.wroteBy(who, id) ?: return false
        log.add { SportRec.Move(it, System.currentTimeMillis(), wrote, id, to) }
        publish()
        return true
    }

    private fun overview(): Json.Obj {
        val now = System.currentTimeMillis()
        val w = SportActivity.showing
        return Json.obj(
            "camera" to hasCamera(),
            "gear" to gear().let { Json.obj("hand" to it.hand, "vest" to it.vest, "bar" to it.bar, "band" to it.band, "adjust" to it.adjust) },
            "people" to gear().let { g -> people().map { personJson(it, now, g) } },
            "wall" to Json.obj("open" to open, "who" to w.first, "screen" to w.second),
            "accents" to (0..5).map { "#%06X".format(Locale.US, Design.accent(it) and 0xFFFFFF) },
        )
    }

    private fun personJson(w: Who, now: Long, gear: Gear): Json.Obj {
        val s = state(w)
        val plan = if (w.trains) Programme.plan(s, now, gear) else null
        return Json.obj(
            "id" to w.id, "name" to w.name, "accent" to w.accent, "kind" to if (w is Who.Adult) "adult" else "child",
            "height" to w.heightCm(now)?.toInt(),
            "today" to plan?.let { Json.obj("mode" to it.mode.id, "why" to it.why.name.lowercase(), "minutes" to it.minutes, "away_days" to it.awayDays) },
            "jump_cm" to s.bestJumpMm.takeIf { it > 0 }?.let { it / 10.0 },
            "exercises" to if (!w.trains) null else Group.entries.filter { it != Group.JUMP && gear.ladder(it).isNotEmpty() }.map { g ->
                val lv = Programme.level(s, g, gear)
                Json.obj("group" to g.name.lowercase(), "id" to lv.ex.id, "kg" to lv.text(), "best" to s.best(lv),
                    "expected" to s.expected(lv, false)?.let { (r, sd) -> Programme.range(r, sd).let { listOf(it.first, it.last) } },
                    "in_2_weeks" to s.outlook(lv, 2f, now)?.let { listOf(it.first, it.last) })
            },
            "sessions" to s.sessions.filter { it.sets.isNotEmpty() || it.jumpsMm.isNotEmpty() }.takeLast(SESSIONS).asReversed().map { x ->
                Json.obj("id" to x.id, "mode" to x.mode.id, "minutes" to (x.activeMs / 60_000).toInt(), "effort" to x.effort.takeIf { it > 0 },
                    "jump_cm" to x.jumpsMm.maxOrNull()?.let { it / 10.0 },
                    "sets" to x.sets.groupBy { it.level }.map { (lv: Level, l) -> Json.obj("id" to lv.ex.id, "kg" to lv.text(), "reps" to l.filter { it.side == 0 }.map { it.reps }) })
            },
        )
    }

    fun publish() {
        try { Events.publish("sport", Json.write(Json.obj("screen" to SportActivity.showing.second))) } catch (_: Exception) {}
    }

    private companion object {
        const val SESSIONS = 20
        /** A height this far from the known one is somebody else's, or a crouch. */
        const val HEIGHT_OFF_CM = 7
    }
}
