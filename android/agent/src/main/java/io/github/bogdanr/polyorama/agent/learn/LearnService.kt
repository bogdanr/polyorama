package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.photos.ImmichService.Out
import io.github.bogdanr.polyorama.core.learn.Answer
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.Composer
import io.github.bogdanr.polyorama.core.learn.MathSkill
import io.github.bogdanr.polyorama.core.learn.Progress
import io.github.bogdanr.polyorama.core.learn.Rec
import java.time.LocalDate
import java.util.Locale
import kotlin.random.Random

/**
 * Învățăm (plan learn-v1) on this unit: the children's profiles (cluster doc, every wall knows them),
 * this unit's answer log ([LearnLog]), the wall's sessions, and the parent pages' HTTP API.
 *
 * Until the adult acceptance (plan §1.5) there is no menu card: the wall opens from the parent page.
 *
 * HTTP ([handle], routed from the ApiServer):
 *
 *   GET  /api/learn                    children (profile, today, skills, the next rounds, 14 days) and the wall
 *   POST /api/learn/child?[id=]&name=&grade=&accent=[&daily=&cap=]   add (no id) or change a child
 *   POST /api/learn/forget?id=         drop a child's profile (their answers stay in the log)
 *   POST /api/learn/open[?child=]      open Învățăm on this wall, for that child if given
 */
class LearnService(private val svc: AgentService) {
    val log: LearnLog by lazy { LearnLog(svc.filesDir, svc.store.unitId) }

    /** What the wall shows now, for the parent page. */
    class Wall(val open: Boolean = false, val child: String? = null, val screen: String = "")

    @Volatile var wall = Wall()
        private set

    private fun ok(o: Any?) = Out(200, Json.write(o) + "\n")
    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))

    fun start() {
        svc.store.onChange { es -> if (es.any { it.key.startsWith(Child.KEY) }) publish() }
        // Replay the log now, off the main thread, so the wall never waits for it.
        Thread({ try { log } catch (e: Exception) { AgentLog.add("learn: log not read (${e.message})") } }, "learn-log").start()
    }

    // ---- Profiles ---------------------------------------------------------------------------------

    fun children(): List<Child> = svc.store.doc.live(Child.KEY)
        .mapNotNull { Child.decode(it.key.removePrefix(Child.KEY), it.value) }
        .sortedWith(compareBy({ it.grade }, { it.name }))

    fun child(id: String?): Child? = id?.let { Child.decode(it, svc.store.doc.get(Child.key(it))) }

    private fun save(c: Child, why: String) { svc.store.put(Child.key(c.id), c.encode(), why) }

    /** A confirmed height (the child picked their own name on the wall): one sample a day, logged too. */
    fun confirmHeight(id: String, cm: Int) {
        val c = child(id) ?: return
        if (cm !in 80..200) return
        val now = System.currentTimeMillis()
        save(c.withStature(now, cm), "learn height")
        log.add { Rec.Height(it, now, id, cm) }
    }

    // ---- Sessions (the wall) ------------------------------------------------------------------------

    fun showing(child: String?, screen: String) {
        wall = Wall(screen.isNotEmpty(), child, screen)
        publish()
    }

    fun sessionStart(child: String, source: String) { log.add { Rec.Start(it, System.currentTimeMillis(), child, source) } }

    fun sessionEnd(child: String, activeMs: Long, rounds: Int) {
        log.add { Rec.End(it, System.currentTimeMillis(), child, activeMs, rounds) }
        publish()
    }

    fun answer(a: Answer) { log.add { Rec.Ans(it, a) } }

    fun roundEnd(child: String, skill: String, points: Int, steps: Int, done: Boolean) {
        log.add { Rec.RoundEnd(it, System.currentTimeMillis(), child, skill, points, steps, done) }
        publish()
    }

    fun signal(child: String, kind: String, value: Long) { log.add { Rec.Signal(it, System.currentTimeMillis(), child, kind, value) } }

    /** Minutes learnt today before the current session (finished sessions only). */
    fun minutesToday(child: String): Int = log.read { p ->
        ((p.kids[child]?.days?.get(p.dayOf(System.currentTimeMillis()))?.activeMs ?: 0L) / 60_000).toInt()
    }

    // ---- HTTP ---------------------------------------------------------------------------------------

    /** Null if [path] is not ours. POSTs arrive with a caller (the ApiServer refuses them otherwise). */
    fun handle(method: String, path: String, q: Map<String, String>, caller: String?): Out? {
        if (path != "/api/learn" && !path.startsWith("/api/learn/")) return null
        return try {
            when {
                method == "GET" && path == "/api/learn" -> ok(overview())
                method == "POST" && path == "/api/learn/child" -> putChild(q, caller ?: "?")
                method == "POST" && path == "/api/learn/forget" -> {
                    val c = child(q["id"]) ?: return err(404, "no such child")
                    svc.store.put(Child.key(c.id), null, "learn forget by $caller")
                    ok(overview())
                }
                method == "POST" && path == "/api/learn/open" -> {
                    val id = q["child"]?.takeIf { it.isNotEmpty() }
                    if (id != null && child(id) == null) return err(404, "no such child")
                    if (children().isEmpty()) return err(409, "add a child first")
                    svc.catalog.openLearn(id)
                    AgentLog.add("learn: open by $caller")
                    ok(Json.obj("ok" to true))
                }
                else -> err(404, "unknown learn call")
            }
        } catch (e: Exception) {
            AgentLog.add("learn: $method $path ${e.javaClass.simpleName}: ${e.message}")
            err(500, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun putChild(q: Map<String, String>, caller: String): Out {
        val old = q["id"]?.takeIf { it.isNotEmpty() }?.let { child(it) ?: return err(404, "no such child") }
        val name = Child.cleanName(q["name"] ?: old?.name) ?: return err(400, "name=")
        val grade = (q["grade"] ?: old?.grade?.toString())?.toIntOrNull()?.takeIf { it in 0..8 } ?: return err(400, "grade=0..8")
        val accent = (q["accent"]?.toIntOrNull() ?: old?.accent ?: nextAccent()).coerceIn(0, 5)
        val daily = (q["daily"]?.toIntOrNull() ?: old?.dailyMin ?: Child.DAILY_MIN).coerceIn(5, 120)
        val cap = (q["cap"]?.toIntOrNull() ?: old?.capMin ?: Child.CAP_MIN).coerceIn(daily, 180)
        val c = (old ?: Child(newId(), name, grade, accent))
            .copy(name = name, grade = grade, accent = accent, dailyMin = daily, capMin = cap)
        save(c, if (old == null) "learn add child by $caller" else "learn change child by $caller")
        return ok(overview())
    }

    private fun newId(): String {
        val abc = "abcdefghijkmnpqrstuvwxyz23456789"
        while (true) {
            val id = String(CharArray(8) { abc[Random.nextInt(abc.length)] })
            if (svc.store.doc.get(Child.key(id)) == null) return id
        }
    }

    /** The first accent no child has yet. */
    private fun nextAccent(): Int = (0..5).firstOrNull { a -> children().none { it.accent == a } } ?: 0

    fun overview(): Json.Obj {
        val now = System.currentTimeMillis()
        val kids = children()
        val list = log.read { p -> kids.map { childJson(it, p, now) } }
        val w = wall
        return Json.obj(
            "children" to list,
            "wall" to Json.obj("open" to w.open, "child" to w.child, "screen" to w.screen),
            "accents" to (0..5).map { "#%06X".format(Locale.US, Design.accent(it) and 0xFFFFFF) },
        )
    }

    private fun childJson(c: Child, p: Progress, now: Long): Json.Obj {
        val kid = p.kids[c.id]
        val today = p.dayOf(now)
        val skills = MathSkill.path(c.grade).map { s ->
            val st = kid?.skill(s.id)
            val state = when {
                st == null || st.firstTotal == 0 -> "new"
                st.mastered && now - st.lastMs > DUE_MS -> "due"
                st.mastered -> "mastered"
                else -> "learning"
            }
            Json.obj(
                "id" to s.id, "title" to s.title, "format" to s.format.id, "state" to state,
                "answers" to (st?.firstTotal ?: 0), "right" to (st?.firstRight ?: 0),
                "recent" to st?.recentAccuracy()?.takeIf { !it.isNaN() },
                // Facts: fast yet? (null = no speed goal). Drumul: the typical miss, share of the line.
                "fluent" to st?.takeIf { it.fluentMs > 0 }?.fluent, "median_ms" to st?.medianMs(),
                "error" to st?.medianError(),
            )
        }
        val days = (13 downTo 0).map { back ->
            val d = today - back
            val dd = kid?.days?.get(d)
            Json.obj(
                "day" to LocalDate.ofEpochDay(d).toString(),
                "minutes" to ((dd?.activeMs ?: 0L) / 60_000), "rounds" to (dd?.rounds ?: 0),
                "answers" to (dd?.firstTotal ?: 0), "right" to (dd?.firstRight ?: 0),
            )
        }
        val t = kid?.days?.get(today)
        return Json.obj(
            "id" to c.id, "name" to c.name, "grade" to c.grade, "accent" to c.accent,
            "daily" to c.dailyMin, "cap" to c.capMin, "preview" to c.preview, "heights" to c.stature.size,
            "today" to Json.obj("minutes" to ((t?.activeMs ?: 0L) / 60_000), "rounds" to (t?.rounds ?: 0), "points" to (t?.points ?: 0)),
            "next" to Composer.suggest(kid, c.grade, today).map { it.id },
            "skills" to skills,
            "days" to days,
        )
    }

    private fun publish() {
        try { Events.publish("learn", Json.write(Json.obj("wall" to wall.screen, "child" to wall.child))) } catch (_: Exception) {}
    }

    companion object {
        /** A mastered skill not practised for this long dims in the sky: its review is due. */
        const val DUE_MS = 10 * 86_400_000L
    }
}
