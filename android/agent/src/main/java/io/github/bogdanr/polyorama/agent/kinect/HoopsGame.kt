package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.HoopsActivity
import io.github.bogdanr.polyorama.agent.learn.LearnVoice
import io.github.bogdanr.polyorama.core.game.hoops.HoopsBot
import io.github.bogdanr.polyorama.core.game.hoops.HoopsDiary
import io.github.bogdanr.polyorama.core.game.hoops.HoopsDiary.Stat
import io.github.bogdanr.polyorama.core.game.hoops.HoopsSense
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWords
import io.github.bogdanr.polyorama.core.game.hoops.HoopsWorld
import io.github.bogdanr.polyorama.core.kinect.BallTracker
import io.github.bogdanr.polyorama.core.kinect.BodyEvent
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.BodyTracker
import io.github.bogdanr.polyorama.core.kinect.Facing
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.RoomSurfaces
import io.github.bogdanr.polyorama.core.learn.Speech
import java.io.File
import java.time.LocalDate
import kotlin.concurrent.thread

/**
 * The basketball coach (plan 2026-12-24-polyorama-ball-games-v1). Runs on the wall with the Kinect while its screen
 * ([HoopsActivity]) is in front. The Kinect process finds what has a basketball's size (kball.c), [HoopsSense] says what the
 * ball and the player do, [HoopsWorld] is the training, [HoopsDiary] keeps what each player can do on this wall
 * (`files/hoops_diary.txt`, known by height, never by name). He speaks with a voice of his own ([LearnVoice]).
 *
 * What the Kinect saw in the last two trainings is kept too (`files/hoops_seen.txt`, numbers only), so that the reading can be
 * made better without asking children to stand still for a test.
 */
class HoopsGame(private val svc: AgentService) {
    private val lock = Any()
    private var world: HoopsWorld? = null
    private var sense: HoopsSense? = null
    private var bot: HoopsBot? = null
    private val sfx = HoopsSfx()
    /** The language of [lines], and so the coach's: "ro" or "en". */
    @Volatile private var lang = "ro"
    private val voice by lazy { LearnVoice(svc, "coach1") { lang } }
    /** The lines, in the wall's language, by [HoopsWorld.Line]: the screen brings them. */
    @Volatile private var lines: List<List<String>> = emptyList()
    private var drills: Array<String> = emptyArray()
    private val listener = BodyHub.Listener { f, e -> onFrame(f, e) }

    @Volatile var open = false; private set
    @Volatile private var preview = false
    @Volatile private var wall: RoomSurfaces.Fingerprint? = null
    /** Why the ball cannot be followed, or null: "floor" (the Kinect does not know its height yet). */
    @Volatile var trouble: String? = null; private set
    private var lastStep = 0L
    private var framesSeen = 0L; private var ballsSeen = 0L
    private var kept = 0
    private var seenLog: java.io.Writer? = null
    private var seenSize = 0L

    private val diaryFile by lazy { File(svc.filesDir, "hoops_diary.txt") }
    private val seenFile by lazy { File(svc.filesDir, "hoops_seen.txt") }
    private var diary: HoopsDiary? = null

    fun hasCamera() = svc.cluster.kinectSource()

    private fun day() = LocalDate.now().toEpochDay().toInt()

    private fun diary(): HoopsDiary = diary ?: (try { if (diaryFile.isFile) HoopsDiary.read(diaryFile.readText()) else HoopsDiary() }
        catch (e: Exception) { AgentLog.add("hoops: diary not read (${e.message})"); HoopsDiary() }).also { diary = it }

    @Synchronized
    fun start(preview: Boolean, lines: Array<String>, drills: Array<String>, lang: String) {
        if (open) return
        this.lang = if (lang == "ro") "ro" else "en"
        this.preview = preview; this.drills = drills; val said = lines.map { HoopsWords.ways(it) }; this.lines = said
        synchronized(lock) {
            // a look at the wall trains somebody made up: their numbers are nobody's
            val w = HoopsWorld(if (preview) HoopsDiary() else diary(), (SystemClock.elapsedRealtime() and 0xffff).toInt(), day())
            w.ways = { l -> said.getOrNull(l.ordinal)?.size ?: 1 }
            w.lasts = { l -> said.getOrNull(l.ordinal)?.let { Speech.estimateMs(it[w.way(l) % it.size]) / 1000f } ?: 3f }
            world = w; sense = HoopsSense(w); bot = if (preview) HoopsBot(w) else null
            framesSeen = 0; ballsSeen = 0; kept = 0
        }
        lastStep = 0L; trouble = null; open = true
        if (preview) { AgentLog.add("hoops: a look, nobody plays"); return }
        sfx.start()
        voice.prefetch(said.flatten().filter { '{' !in it })
        // the jumps: said right after the landing, so they are recorded ahead (once, then kept)
        said.getOrNull(HoopsWorld.Line.JUMPED.ordinal)?.first()?.let { l -> voice.prefetch((10..50).map { l.replace("{cm} cm", HoopsWords.centimetres(it, this.lang)) }) }
        svc.kinect.link.wantBalls = BALL_MM
        svc.kinect.body.listen(listener)
        svc.kinect.touch()
        startLog()
        wall = RoomSurfaces.Fingerprint.decode(svc.kinectFx.cal?.wall)
        if (wall == null) thread(name = "hoops-wall", isDaemon = true) {
            // without a calibration: ask the Kinect once where the wall is
            val r = svc.kinect.link.call("GET", "/surfaces?frames=10", 15_000)
            wall = RoomSurfaces.Fingerprint.decode(if (r.ok) runCatching { org.json.JSONObject(r.text).optString("wall") }.getOrNull() else null)
            if (wall == null) AgentLog.add("hoops: no wall seen, a touch of it will not count")
        }
        AgentLog.add("hoops: open")
    }

    @Synchronized
    fun stop() {
        if (!open) return
        open = false
        if (preview) return
        svc.kinect.link.wantBalls = 0
        svc.kinect.body.unlisten(listener)
        svc.kinect.touch()
        sfx.stop(); voice.stop()
        synchronized(lock) {
            world?.let { w -> keep(w, half = true); val s = sense
                AgentLog.add("hoops: closed (${w.trainings} trainings, ${s?.bounces} bounces, ${s?.lefts} with the left, ${s?.fromAbove} seen coming, ${s?.walls} on the wall, ${s?.jumps} jumps, player ${w.who} of ${w.stature} m, $framesSeen frames, $ballsSeen ball-sized)") }
            runCatching { seenLog?.close() }; seenLog = null
        }
    }

    /** The next drill ([d] = 1) or the one before. */
    fun skip(d: Int) = synchronized(lock) { world?.skip(d); Unit }
    fun newGame() = synchronized(lock) { world?.let { keep(it, half = true); it.start() }; Unit }

    // ---- what the Kinect saw ----------------------------------------------------------------------------------------

    private val cam = FloatArray(3)

    private fun onFrame(f: BodyFrame, events: List<BodyEvent>) {
        if (!open) return
        val room = svc.kinect.body.room
        val print = wall?.takeIf { room.facesWall }
        val plane = print?.let { BallTracker.Wall.of(it, f.pitchDeg) }
        // m in front of the wall; without a wall seen, about where one is
        fun off(x: Float, y: Float, z: Float) = plane?.off(x.toDouble(), y.toDouble(), z.toDouble())?.toFloat() ?: if (room.facesWall) FAR - z else z
        val people = ArrayList<HoopsSense.Body>()
        svc.kinect.body.read { tr: BodyTracker ->
            for (p in tr.people) {
                room.toCamera(p.x, 0.9f, p.z, cam)
                val h = p.points[BodyFrame.Staples.HEAD]
                val o = off(cam[0], cam[1], cam[2])
                val j = FloatArray(3 * JOINTS.size) { Float.NaN }
                for ((k, i) in JOINTS.withIndex()) {
                    val q = p.points[i]; if (!q.seen) continue
                    room.toCamera(q.smooth[0], q.smooth[1], q.smooth[2], cam)
                    j[3 * k] = q.smooth[0]; j[3 * k + 1] = q.smooth[1]; j[3 * k + 2] = off(cam[0], cam[1], cam[2])
                }
                people += HoopsSense.Body(p.id, p.x, o, p.stature, if (h.seen) h.smooth[1] + CROWN else 0f, if (p.facing == Facing.UNKNOWN) null else p.facingDeg, j)
            }
        }
        val balls = f.balls.map { b ->
            val m = KinectCam.metres(b.u, b.v, b.d, f.pitchDeg)
            HoopsSense.Ball(room.roomX(m[0]), room.roomY(m[1]), off(m[0], m[1], m[2]))
        }
        synchronized(lock) {
            val w = world ?: return
            val s = sense ?: return
            framesSeen++; ballsSeen += balls.size
            trouble = if (room.mountH < 0.5f) "floor" else null
            if (trouble == null) s.step(f.tMs, people, balls)
            log(f, people, balls, events)
        }
    }

    private fun startLog() = synchronized(lock) {
        try { if (seenFile.isFile && seenFile.length() > 0) seenFile.renameTo(File(svc.filesDir, "hoops_seen_before.txt")); seenLog = seenFile.bufferedWriter(); seenSize = 0 }
        catch (e: Exception) { AgentLog.add("hoops: what is seen is not kept (${e.message})") }
    }

    /** `t|x,y,off ...|id,x,off,stature,head,yaw,(x,y,off of each of [JOINTS]) ...|event id value ...|bounces,hand,low,phase drill,want,score,turn` */
    private fun log(f: BodyFrame, people: List<HoopsSense.Body>, balls: List<HoopsSense.Ball>, events: List<BodyEvent>) {
        val o = seenLog ?: return
        if (seenSize > MAX_LOG || people.isEmpty() && balls.isEmpty()) return
        val l = buildString {
            append(f.tMs).append('|')
            balls.joinTo(this, " ") { "${c(it.x)},${c(it.y)},${c(it.off)}" }; append('|')
            people.joinTo(this, " ") { "${it.id},${c(it.x)},${c(it.off)},${c(it.stature)},${c(it.head)},${it.yaw?.toInt() ?: "-"},${it.joints!!.joinToString(",") { v -> if (v.isNaN()) "-" else "${c(v)}" }}" }; append('|')
            events.joinTo(this, " ") { "${it.kind.id} ${it.personId} ${c(it.value)}" }; append('|')
            // what the game made of it: the bounces so far, the hand, low, what was asked, the count
            world?.let { w -> append("${sense?.bounces},${w.hand},${if (w.lastLow) 1 else 0},${w.phase.ordinal}${w.drill.ordinal.toString(36)},${w.want?.ordinal ?: "-"},${w.score},${sense?.turn?.toInt()},${w.at}") }; append('\n')
        }
        try { o.write(l); seenSize += l.length } catch (e: Exception) { seenLog = null }
    }

    /** Centimetres. */
    private fun c(v: Float) = Math.round(v * 100)

    fun seen(): String = synchronized(lock) { runCatching { seenLog?.flush() }; if (seenFile.isFile) seenFile.readText() else "" }

    // ---- drawing ----------------------------------------------------------------------------------------------------

    /** Moves the training to now and hands it to [draw] under the lock. */
    fun frame(draw: (HoopsWorld) -> Unit): Boolean {
        val t = SystemClock.elapsedRealtimeNanos()
        val dt = if (lastStep == 0L) 0f else ((t - lastStep) / 1e9f).coerceAtMost(0.1f)
        lastStep = t
        synchronized(lock) {
            val w = world ?: return false
            bot?.step(dt) ?: w.step(dt)
            val said = w.sounds(); val spoken = w.spoken()
            if (!preview) {
                sfx.beat(w, w.line != null)
                for (s in said) sfx.play(s, w)
                spoken.lastOrNull()?.let { l -> lines.getOrNull(l.ordinal)?.let { it[w.way(l) % it.size] }?.let { voice.say(HoopsWords.text(it, w, drills, aloud = true, lang = lang), if (w.phase == HoopsWorld.Phase.SHOW || w.phase == HoopsWorld.Phase.CARD) 3000 else if ('{' in it) 1500 else 500) } }
                w.left()?.let { keep(w, it, half = true) }
                if (w.trainings != kept) { kept = w.trainings; keep(w, half = false) }
            }
            draw(w)
        }
        return true
    }

    // ---- progress ---------------------------------------------------------------------------------------------------

    private var saved: String? = null

    /** The training's numbers into the diary, once; [half] = it was left before its card. Caller holds [lock]. */
    private fun keep(w: HoopsWorld, half: Boolean) {
        if (preview || half && w.phase == HoopsWorld.Phase.CARD) return
        keep(w, w.entries(), half)
    }
    private fun keep(w: HoopsWorld, all: List<Pair<HoopsDiary.Entry, Float>>, half: Boolean) {
        if (all.isEmpty()) return
        val key = all.joinToString("|") { "${it.first.who} ${it.first.v.joinToString()}" }
        if (saved == key) return
        saved = key
        for ((e, h) in all) { diary().met(e.who, h); diary().add(e)
            AgentLog.add("hoops: ${if (half) "left early" else "a training"}${if (w.team) " of two" else ""}: player ${e.who}, ${e.bounces} bounces, ${Stat.entries.joinToString(" ") { "${it.id}=${e.v[it.ordinal]}" }}") }
        val s = diary().write()
        thread(name = "hoops-diary", isDaemon = true) {
            synchronized(diaryFile) { try { val t = File(svc.filesDir, "hoops_diary.tmp"); t.writeText(s); t.renameTo(diaryFile) } catch (e: Exception) { AgentLog.add("hoops: diary not kept (${e.message})") } }
        }
    }

    private fun r(v: Float) = Math.round(v * 100) / 100.0

    fun json(): Json.Obj = synchronized(lock) {
        val w = world.takeIf { open }; val s = sense.takeIf { open }; val d = diary(); val a = HoopsActivity.current
        Json.obj("open" to open, "here" to hasCamera(), "trouble" to trouble, "phase" to (w?.phase?.name?.lowercase() ?: "closed"),
            "drill" to w?.drill?.id, "want" to w?.want?.name?.lowercase(), "score" to w?.score, "goal" to w?.goal, "level" to w?.level, "record" to w?.takeIf { it.hasRecord }?.bestYet, "turned_deg" to s?.turn?.toInt(), "seconds_left" to w?.left?.toInt(), "place" to w?.place, "team" to w?.team, "passing" to w?.passing, "match" to w?.takeIf { it.drill == HoopsWorld.Drill.MATCH }?.match?.let { listOf(it.us, it.them) },
            "player" to w?.who?.takeIf { it >= 0 }, "height_m" to w?.stature?.takeIf { it > 0 }?.let { r(it) }, "hand" to w?.let { if (it.hand > 0) "right" else "left" }, "low" to w?.lastLow, "beat_s" to w?.let { r(it.beat) },
            "seen" to s?.let { Json.obj("frames" to framesSeen, "ball_sized" to ballsSeen, "bounces" to it.bounces, "lefts" to it.lefts, "from_above" to it.fromAbove, "walls" to it.walls, "jumps" to it.jumps, "swaps" to it.swaps, "travels" to it.travels, "pivots" to it.pivots,
                "ball" to it.ball?.let { b -> listOf(r(b.x), r(b.y), r(b.off)) }) },
            "voice" to if (open && !preview) voice.status()["last_error"] else null,
            "fps" to a?.let { Math.round(it.fps) }, "fps_low" to a?.let { Math.round(it.fpsLow) }, "frame_ms" to a?.let { r(it.drawMs) },
            "players" to (0 until HoopsDiary.PLAYERS).filter { k -> k <= HoopsDiary.GROWN || d.entries.any { it.who == k } }.map { k -> val mine = d.entries.filter { it.who == k }
                Json.obj("height_m" to d.height.getOrNull(k)?.takeIf { it > 0 }?.let { r(it) }, "games" to mine.size, "place" to d.place(k), "minutes" to mine.sumOf { it.seconds } / 60,
                    "stats" to Stat.entries.map { q -> Json.obj("id" to q.id, "first" to d.first(k, q), "now" to d.last(k, q), "best" to d.best(k, q), "rating" to d.last(k, q)?.let { q.rate(it) }, "level" to d.last(k, q)?.let { d.level(k, q) },
                        // the best of each day, oldest first
                        "days" to d.of(k, q).groupBy { it.day }.toSortedMap().entries.toList().takeLast(30).map { (day, l) -> listOf(day, l.map { it.v[q.ordinal] }.reduce { x, y -> if (q.better(y, x)) y else x }) }) }) })
    }

    private companion object {
        /** A size 5 ball is 0.22 m across, a size 6 0.23. */
        const val BALL_MM = 225
        const val FAR = 3.4f
        private val JOINTS = intArrayOf(BodyFrame.Staples.HEAD, BodyFrame.Staples.PELVIS, BodyFrame.Staples.FOOT0, BodyFrame.Staples.FOOT1, BodyFrame.Staples.HAND0, BodyFrame.Staples.HAND1, BodyFrame.Staples.SHOULDER0, BodyFrame.Staples.SHOULDER1)
        const val CROWN = io.github.bogdanr.polyorama.core.kinect.BodyPerson.CROWN_ABOVE_HEAD
        const val MAX_LOG = 12_000_000L
    }
}
