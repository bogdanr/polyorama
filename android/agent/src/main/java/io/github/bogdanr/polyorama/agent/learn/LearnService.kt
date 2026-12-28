package io.github.bogdanr.polyorama.agent.learn

import io.github.bogdanr.polyorama.agent.launcher.LauncherPrefs
import io.github.bogdanr.polyorama.agent.launcher.Lang
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.photos.ImmichService.Out
import io.github.bogdanr.polyorama.core.learn.Answer
import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.exam.Bilingual
import io.github.bogdanr.polyorama.core.learn.exam.ExamComposer
import io.github.bogdanr.polyorama.core.learn.exam.ExamReport
import io.github.bogdanr.polyorama.core.learn.exam.ExamSkill
import io.github.bogdanr.polyorama.core.learn.exam.Program
import io.github.bogdanr.polyorama.core.learn.Composer
import io.github.bogdanr.polyorama.core.learn.Guest
import io.github.bogdanr.polyorama.core.learn.Pack
import io.github.bogdanr.polyorama.core.learn.Progress
import io.github.bogdanr.polyorama.core.learn.Rec
import io.github.bogdanr.polyorama.core.learn.Recogniser
import io.github.bogdanr.polyorama.core.learn.Release
import io.github.bogdanr.polyorama.core.learn.Releases
import io.github.bogdanr.polyorama.core.learn.Skills
import java.time.LocalDate
import java.util.Locale
import kotlin.random.Random

/**
 * Învățăm (plan learn-v1, learn-v2) on this unit: the children's profiles (cluster doc, every wall knows
 * them), what is released to them ([Releases], cluster doc), this unit's answer log ([LearnLog]), the
 * wall's voice ([LearnVoice]), the wall's sessions, and the parent pages' HTTP API.
 *
 * HTTP ([handle], routed from the ApiServer):
 *
 *   GET  /api/learn                    children (profile, today, skills, the next rounds, 14 days), packs, voice, the wall
 *   POST /api/learn/child?[id=]&name=&grade=&accent=[&daily=&cap=&preview=0|1]   add (no id) or change a child;
 *                                      preview=1: the adult test profile, which sees what is not released yet
 *   POST /api/learn/forget?id=         drop a child's profile (their answers stay in the log)
 *   POST /api/learn/open[?child=][&skill=][&lang=en|ro]   open Învățăm on this wall, for that child if given; skill= (a test
 *                                      profile only): straight into a round of that skill, to try something new
 *   POST /api/learn/release?pack=voice|read|problems|typing&state=released|preview   release a pack to the children, or take it back
 *   POST /api/learn/say?text=          the wall's voice reads a line (an adult checking fono from here)
 *   POST /api/learn/typing/open[?who=][&game=]   Tastez on this wall (plan typing-v1), for that child or guest if given;
 *                                      game= (a test profile only): straight into that game
 *   POST /api/learn/guest/forget?id=   drop a Tastez guest (their runs stay in the log)
 *   POST /api/learn/hack/wall?do=open|name|pulse|shell|freed|end|hold&from=<unit>[&accent=&ms=&text=&name=]   Agentul T:
 *                                      the mission's wall drives this one (signed members only)
 *   GET  /api/learn/hack/ping          answers at once (Agentul T times a real ping with it)
 *   POST /api/learn/dev/keys?text=[&gap_ms=]   dev build, test profile on Tastez: types text ('\n' Enter) in the app
 *   GET  /api/learn/hack/preview?state=umbra|name|pulse|shell|freed[&accent=]   another wall's screen as a PNG (off screen)
 *   GET  /api/learn/log[?writer=&after=]   members only ([LearnSync]): the writers held here and their highest
 *                                      sequence, or a writer's lines after a sequence
 */
class LearnService(private val svc: AgentService) {
    /** The table's speeds follow each child's age (grade): [io.github.bogdanr.polyorama.core.learn.TablePace]. */
    val log: LearnLog by lazy { LearnLog(svc.filesDir, svc.store.unitId) { id -> child(id)?.grade ?: 3 } }
    val voice: LearnVoice by lazy { LearnVoice(svc) }
    private val lessonRo by lazy { LearnVoice(svc, LESSONS, own = false) { "ro" } }
    private val lessonEn by lazy { LearnVoice(svc, LESSONS, own = false) { "en" } }
    /** The lessons' voice, in the lesson's language (Tastez keeps [voice]): the lines heard most are in the bucket, the rest are fono's. */
    fun lessonVoice(english: Boolean): LearnVoice = if (english) lessonEn else lessonRo
    /** Sport's own trainer, in the language of [trainersLang]. */
    val trainer: LearnVoice by lazy { LearnVoice(svc, "sport1") { trainersLang(svc).tag ?: "en" } }
    private val sync = LearnSync(svc, "learn", "/api/learn/log", { log }, ::changed)

    /** What is released to the children (plan v1 §1.5): the cluster key, every wall alike. */
    fun releases(): Releases = Releases.decode(svc.store.doc.get(Releases.KEY))

    /** What [c] sees: released packs, or everything for the adult preview profile. */
    fun sees(c: Child?): (Pack) -> Boolean { val r = releases(); return { p -> r.sees(c, p) } }

    /** What the wall shows now, for the parent page. */
    class Wall(val open: Boolean = false, val child: String? = null, val screen: String = "")

    @Volatile var wall = Wall()
        private set

    private fun ok(o: Any?) = Out(200, Json.write(o) + "\n")
    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))

    fun start() {
        svc.store.onChange { es ->
            if (es.any { it.key.startsWith(Child.KEY) || it.key.startsWith(Guest.KEY) || it.key == Releases.KEY }) publish()
            // Tastez's menu card shows once its pack is released (plan typing-v1), Learn's with the first child.
            if (es.any { it.key == Releases.KEY || it.key.startsWith(Child.KEY) || it.key.startsWith(Guest.KEY) || it.key.endsWith("lang") }) runCatching { svc.cluster.relayout() }
        }
        // Replay the log now, off the main thread, so the wall never waits for it.
        Thread({ try { log } catch (e: Exception) { AgentLog.add("learn: log not read (${e.message})") } }, "learn-log").start()
        sync.start()
        share.start()
    }

    /** What the parents agreed to send ([LearnShare]). */
    private val share = LearnShare(svc, { log }, ::children)

    private fun romanian() = trainersLang(svc) == Lang.RO

    /** Another wall's answers arrived ([LearnSync]): the parent page reads again. */
    fun changed() = publish()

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
        if (!Recogniser.fits(c, cm, now)) { AgentLog.add("learn: height $cm cm is not ${c.id}'s, left out"); return }
        save(c.withStature(now, cm), "learn height")
        log.add { Rec.Height(it, now, id, cm) }
    }

    // ---- Tastez's guests (plan typing-v1) -----------------------------------------------------------

    /** The guests the wall remembers, the most recent first (one not seen for a year is forgotten). */
    fun guests(): List<Guest> {
        val now = System.currentTimeMillis()
        return svc.store.doc.live(Guest.KEY).mapNotNull { Guest.decode(it.key.removePrefix(Guest.KEY), it.value) }
            .filter { !Guest.stale(it, now) }.sortedByDescending { it.lastMs }
    }

    fun guest(id: String?): Guest? = id?.let { Guest.decode(it, svc.store.doc.get(Guest.key(it))) }

    /** A guest who typed their name on the wall. */
    fun newGuest(name: String): Guest? {
        val n = Child.cleanName(name) ?: return null
        val now = System.currentTimeMillis()
        val used = guests().take(Guest.SHOWN).map { it.accent }.toSet()
        val g = Guest(newId(), n, (0..5).firstOrNull { it !in used } ?: guests().size % 6, now)
        svc.store.put(Guest.key(g.id), g.encode(), "learn new guest")
        AgentLog.add("learn: a new Tastez guest")
        return g
    }

    /** A guest came back: their visit is remembered (once a day at most: the doc is replicated). */
    fun guestSeen(id: String) {
        val g = guest(id) ?: return
        val now = System.currentTimeMillis()
        if (now - g.lastMs > 12 * 3_600_000L) svc.store.put(Guest.key(id), g.copy(lastMs = now).encode(), "learn guest back")
    }

    /** A Tastez run done (never free writing: that is not logged). */
    fun typed(t: io.github.bogdanr.polyorama.core.learn.typing.Typed) {
        log.add { Rec.Typed(it, t) }
        publish()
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
        share.poke()
    }

    fun signal(child: String, kind: String, value: Long) { log.add { Rec.Signal(it, System.currentTimeMillis(), child, kind, value) } }

    /** Minutes today, lessons and Tastez, before the current session (finished sessions only). */
    fun minutesToday(child: String): Int = minutes(child) { it.activeMs }

    /** The same, lessons alone: Tastez takes nothing from the lessons' time. */
    fun lessonMinutesToday(child: String): Int = minutes(child) { it.lessonMs }

    private fun minutes(child: String, ms: (Progress.Day) -> Long): Int = log.read { p ->
        ((p.kids[child]?.days?.get(p.dayOf(System.currentTimeMillis()))?.let(ms) ?: 0L) / 60_000).toInt()
    }

    // ---- HTTP ---------------------------------------------------------------------------------------

    /** Null if [path] is not ours. POSTs arrive with a caller (the ApiServer refuses them otherwise). */
    fun handle(method: String, path: String, q: Map<String, String>, caller: String?): Out? {
        if (path != "/api/learn" && !path.startsWith("/api/learn/")) return null
        return try {
            when {
                method == "GET" && path == "/api/learn" -> ok(overview())
                method == "GET" && path == "/api/learn/log" -> {
                    if (caller?.startsWith("peer") != true) return err(403, "cluster members only")
                    val w = q["writer"]
                    if (w == null) ok(Json.obj("writer" to log.writer, "writers" to log.writers()))
                    else ok(Json.obj("lines" to log.lines(w, q["after"]?.toLongOrNull() ?: 0L, LearnSync.PAGE)))
                }
                method == "POST" && path == "/api/learn/child" -> putChild(q, caller ?: "?")
                method == "POST" && path == "/api/learn/forget" -> {
                    val c = child(q["id"]) ?: return err(404, "no such child")
                    svc.store.put(Child.key(c.id), null, "learn forget by $caller")
                    if (c.share.isNotEmpty()) share.forget(c.share)
                    ok(overview())
                }
                method == "POST" && path == "/api/learn/open" -> {
                    val id = q["child"]?.takeIf { it.isNotEmpty() }
                    val c = id?.let { child(it) ?: return err(404, "no such child") }
                    if (children().isEmpty()) return err(409, "add a child first")
                    // A round of one skill straight away: only for the adult test profile (the children follow the sky).
                    val skill = q["skill"]?.takeIf { it.isNotEmpty() }
                    if (skill != null && (c?.preview != true || Skills.of(skill) == null)) return err(400, "skill= is for a test profile and a known skill")
                    // The lesson in one language, whatever the home's: a test profile too.
                    testLang = if (c?.preview == true) Lang.entries.firstOrNull { it.tag != null && it.tag == q["lang"] } else null
                    svc.catalog.openLearn(id, skill)
                    AgentLog.add("learn: open by $caller")
                    ok(Json.obj("ok" to true))
                }
                method == "POST" && path == "/api/learn/typing/open" -> {
                    val who = q["who"]?.takeIf { it.isNotEmpty() }
                    val c = who?.let { child(it) }
                    if (who != null && c == null && guest(who) == null) return err(404, "no such child or guest")
                    // The children are learners, never testers (plan v1 §1.5): Tastez only once released to them.
                    if (c != null && !releases().sees(c, Pack.TYPING)) return err(409, "Tastez is still in test: release it first, or use a test profile")
                    val game = q["game"]?.takeIf { it.isNotEmpty() }
                    if (game != null && (c?.preview != true || io.github.bogdanr.polyorama.core.learn.typing.Game.of(game) == null))
                        return err(400, "game= is for a test profile and a known game")
                    svc.catalog.openTyping(who, game)
                    AgentLog.add("learn: typing open by $caller")
                    ok(Json.obj("ok" to true))
                }
                // Agentul T (plan hacker v1): the mission's wall drives this one; a ping is timed for real.
                method == "POST" && path == "/api/learn/hack/wall" -> HackWallActivity.handle(svc, io.github.bogdanr.polyorama.core.learn.hack.HackWire.of(q["do"]), q["from"], q)
                method == "GET" && path == "/api/learn/hack/ping" -> ok(Json.obj("ok" to true))
                method == "POST" && path == "/api/learn/dev/keys" -> {
                    if (!io.github.bogdanr.polyorama.agent.Sys.devBuild(svc)) return err(403, "dev builds only")
                    val a = TypingActivity.current ?: return err(409, "Tastez is not open")
                    val text = q["text"] ?: return err(400, "text=")
                    val gap = q["gap_ms"]?.toLongOrNull()?.coerceIn(20, 2000) ?: 150L
                    val done = java.util.concurrent.CountDownLatch(1); var okd = false
                    a.runOnUiThread { okd = a.devType(text, gap); done.countDown() }
                    done.await(2, java.util.concurrent.TimeUnit.SECONDS)
                    if (!okd) return err(409, "only a test profile on Tastez")
                    ok(Json.obj("ok" to true, "keys" to text.length))
                }
                method == "GET" && path == "/api/learn/hack/preview" ->
                    Out(200, HackWallView.preview(io.github.bogdanr.polyorama.agent.launcher.L10n.wrap(svc, io.github.bogdanr.polyorama.agent.launcher.Lang.RO), q["state"] ?: "umbra", q["accent"]?.toIntOrNull()?.coerceIn(0, 5) ?: 0), "image/png")
                method == "POST" && path == "/api/learn/guest/forget" -> {
                    val g = guest(q["id"]) ?: return err(404, "no such guest")
                    svc.store.put(Guest.key(g.id), null, "learn forget guest by $caller")
                    ok(overview())
                }
                method == "POST" && path == "/api/learn/release" -> {
                    val p = Pack.of(q["pack"])?.takeIf { it.changeable } ?: return err(400, "pack=voice|read|problems|typing")
                    val r = Release.of(q["state"]) ?: return err(400, "state=released|preview")
                    svc.store.put(Releases.KEY, releases().with(p, r).encode(), "learn ${p.id} ${r.id} by $caller")
                    AgentLog.add("learn: ${p.id} -> ${r.id} by $caller")
                    ok(overview())
                }
                method == "POST" && path == "/api/learn/say" -> {
                    val text = q["text"]?.trim()?.take(400)?.takeIf { it.isNotEmpty() } ?: return err(400, "text=")
                    voice.say(text, LearnVoice.LONG_WAIT_MS)
                    AgentLog.add("learn: voice check by $caller")
                    ok(Json.obj("ok" to true, "voice" to voice.status()))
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
        val preview = q["preview"]?.let { it == "1" || it == "true" } ?: old?.preview ?: false
        // Said by a parent: it stands for everything the camera read before.
        val height = q["height"]?.takeIf { it.isNotEmpty() }?.let { h -> h.toIntOrNull()?.takeIf { it in 80..200 } ?: return err(400, "height=80..200") }
        // A child in the 8th grade starts with it (owner 2026-12-28); the parent may choose the general lessons.
        val was = old?.program ?: Program.GENERAL
        val offer = if (grade == ExamSkill.GRADES.last && old?.grade != grade) Program.RO_EN8_2027 else was
        val program = (q["program"]?.let { Program.of(it) } ?: offer).takeIf { grade in ExamSkill.GRADES } ?: Program.GENERAL
        val agreed = q["share"]?.let { it == "1" || it == "true" } ?: old?.share?.isNotEmpty() ?: false
        val code = if (!agreed || preview) "" else old?.share?.ifEmpty { null } ?: LearnShare.newCode()
        val c = (old ?: Child(newId(), name, grade, accent))
            .copy(name = name, grade = grade, accent = accent, dailyMin = daily, capMin = cap, preview = preview, program = program, share = code)
            .let { if (height == null) it else it.copy(stature = listOf(Child.Sample(System.currentTimeMillis(), height))) }
        old?.share?.takeIf { it.isNotEmpty() && it != code }?.let(share::forget)
        save(c, if (old == null) "learn add child by $caller" else "learn change child by $caller")
        if (code.isNotEmpty()) share.poke()
        return ok(overview())
    }

    private fun newId(): String {
        val abc = "abcdefghijkmnpqrstuvwxyz23456789"
        while (true) {
            val id = String(CharArray(8) { abc[Random.nextInt(abc.length)] })
            if (svc.store.doc.get(Child.key(id)) == null && svc.store.doc.get(Guest.key(id)) == null) return id
        }
    }

    /** The first accent no child has yet. */
    private fun nextAccent(): Int = (0..5).firstOrNull { a -> children().none { it.accent == a } } ?: 0

    fun overview(): Json.Obj {
        val now = System.currentTimeMillis()
        val kids = children()
        val rel = releases()
        val gs = guests()
        val (list, guestList) = log.read { p ->
            kids.map { childJson(it, p, now, rel) } to gs.map { g ->
                Json.obj("id" to g.id, "name" to g.name, "accent" to g.accent, "since" to g.createdMs, "last" to g.lastMs,
                    "typing" to typingJson(p, g.id, null, guest = true, now))
            }
        }
        val w = wall
        return Json.obj(
            "children" to list,
            "guests" to guestList,
            "packs" to Pack.entries.filter { it.changeable }.map { Json.obj("id" to it.id, "state" to rel.state(it).id) },
            "programs" to Program.entries.filter { it != Program.GENERAL }.map { it.id },
            // The general lessons are in Romanian whatever the language here: the page says so before a child is added.
            "romanian" to romanian(),
            "voice" to voice.status(),
            "wall" to Json.obj("open" to w.open, "child" to w.child, "screen" to w.screen),
            "accents" to (0..5).map { "#%06X".format(Locale.US, Design.accent(it) and 0xFFFFFF) },
        )
    }

    private fun childJson(c: Child, p: Progress, now: Long, rel: Releases): Json.Obj {
        val kid = p.kids[c.id]
        val today = p.dayOf(now)
        val sees: (Pack) -> Boolean = { rel.sees(c, it) }
        val skills = Skills.stars(c.grade, sees).map { s ->
            val st = kid?.skill(s.id)
            val state = when {
                st == null || st.firstTotal == 0 -> "new"
                s is ExamSkill -> if (!st.mastered) "learning" else if (kid.exam[s]?.dueOn(today) == true) "due" else "mastered"
                st.mastered && now - st.lastMs > DUE_MS -> "due"
                st.mastered -> "mastered"
                else -> "learning"
            }
            Json.obj(
                "id" to s.id, "title" to Bilingual.title(s, !romanian()), "format" to s.format.id, "track" to s.track.id, "pack" to s.pack.id, "state" to state,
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
            "height" to Recogniser.predict(c, now)?.toInt(),
            "today" to Json.obj("minutes" to ((t?.activeMs ?: 0L) / 60_000), "lesson_minutes" to ((t?.lessonMs ?: 0L) / 60_000), "rounds" to (t?.rounds ?: 0), "points" to (t?.points ?: 0)),
            "next" to Composer.suggest(kid, c.grade, today, sees).map { it.id },
            "skills" to skills,
            "program" to c.program.id, "shares" to c.share.isNotEmpty(),
            "exam" to if (c.program != Program.GENERAL && sees(Pack.EXAM)) examJson(kid, today) else null,
            "days" to days,
            "typing" to if (sees(Pack.TYPING)) typingJson(p, c.id, c.grade, guest = false, now) else null,
        )
    }

    /** Where a child stands with the exam: the starting test, the points on what can be checked, the weeks, the slips that repeat. */
    private fun examJson(kid: Progress.Kid?, today: Long): Json.Obj {
        val topics = kid?.exam.orEmpty()
        val (at, of) = ExamComposer.step(kid)
        val pts = ExamReport.points(topics)
        return Json.obj(
            "test" to if (ExamComposer.probing(kid)) Json.obj("round" to at, "of" to of) else null,
            "points" to pts?.let { Json.obj("value" to it.value, "lo" to it.lo, "hi" to it.hi, "of" to 2 * ExamReport.PART_POINTS, "numbers" to it.numbers, "geometry" to it.geometry) },
            "known" to topics.values.count { it.known }, "topics" to ExamSkill.entries.size,
            "weeks" to ExamReport.weeks(topics.values, today).map { (d, right, all) -> Json.obj("week" to LocalDate.ofEpochDay(d).toString(), "right" to right, "answers" to all) },
            "mistakes" to ExamReport.mistakes(topics).map { Json.obj("name" to it.kind.name(!romanian()), "topic" to Bilingual.title(it.topic, !romanian()), "missed" to it.missed, "of" to it.of) },
        )
    }

    /** Tastez for one person (plan typing-v1): the keys open and their state, the last 14 days, the race bests. */
    private fun typingJson(p: Progress, id: String, grade: Int?, guest: Boolean, now: Long): Json.Obj {
        val st = p.kids[id]?.typing ?: io.github.bogdanr.polyorama.core.learn.typing.TypingState()
        val target = io.github.bogdanr.polyorama.core.learn.typing.Ladder.targetMs(grade)
        val order = io.github.bogdanr.polyorama.core.learn.typing.Ladder.ORDER
        val today = p.dayOf(now)
        return Json.obj(
            "known" to st.known, "of" to order.length, "placed" to st.placed, "runs" to st.runs,
            "target_cpm" to 60_000 / target,
            "next" to io.github.bogdanr.polyorama.core.learn.typing.TypingCoach.suggest(st, guest).firstOrNull()?.id,
            "keys" to order.map { k ->
                val s = st.keys[k]
                Json.obj("key" to k.toString(), "state" to st.state(k), "presses" to (s?.hits ?: 0),
                    "accuracy" to s?.acc?.takeIf { !it.isNaN() }, "ms" to s?.ms?.takeIf { !it.isNaN() }?.toLong())
            },
            "days" to (13 downTo 0).map { back ->
                val d = st.days[today - back]
                Json.obj("day" to LocalDate.ofEpochDay(today - back).toString(), "runs" to (d?.runs ?: 0), "chars" to (d?.chars ?: 0),
                    "best_cpm" to (d?.bestCpm ?: 0.0).toLong(),
                    "accuracy" to d?.takeIf { it.chars > 0 }?.let { it.chars.toDouble() / (it.chars + it.slips) })
            },
            "best_cpm" to st.days.values.maxOfOrNull { it.bestCpm }?.toLong(),
            "races" to st.best.map { (k, b) -> Json.obj("id" to k, "cpm" to b.cpm.toLong(), "accuracy" to b.accuracy) },
        )
    }

    private fun publish() {
        try { Events.publish("learn", Json.write(Json.obj("wall" to wall.screen, "child" to wall.child))) } catch (_: Exception) {}
    }

    /** The language a test profile's lesson was opened in; null = the home's. */
    @Volatile var testLang: Lang? = null
        private set

    companion object {
        private const val LESSONS = "learn1"

        /** The language Sport and the coach speak and write: the home's (setting `lang`). */
        fun trainersLang(ctx: android.content.Context): Lang = LauncherPrefs(ctx).lang.resolved()

        /** A mastered skill not practised for this long dims in the sky: its review is due. */
        const val DUE_MS = 10 * 86_400_000L
    }
}
