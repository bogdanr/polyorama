package io.github.bogdanr.polyorama.agent.kinect

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.game.duck.DuckLevel
import io.github.bogdanr.polyorama.core.game.duck.DuckShape
import io.github.bogdanr.polyorama.core.game.duck.DuckWorld
import io.github.bogdanr.polyorama.core.kinect.BallTracker
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.kinect.KinectCam
import io.github.bogdanr.polyorama.core.kinect.RoomFrame
import io.github.bogdanr.polyorama.core.kinect.RoomSurfaces
import kotlin.concurrent.thread
import kotlin.math.tan

/**
 * The sly duck (plan 2026-12-24-polyorama-ball-games-v1): a real ball thrown at the wall. Runs on the wall with the Kinect
 * while its screen ([io.github.bogdanr.polyorama.agent.launcher.DuckActivity]) is in front. The Kinect process finds what is
 * ball-sized (kball.c), [BallTracker] says where and when it hits the wall, the calibration turns that into a place in the
 * picture, and [DuckWorld] is the game. The screen steps the world as it draws ([frame]).
 */
class DuckGame(private val svc: AgentService) {
    private val lock = Any()
    private var world: DuckWorld? = null
    private val tracker = BallTracker()
    private val sfx = DuckSfx()
    private val listener: (BodyFrame) -> Unit = { onFrame(it) }

    @Volatile var open = false; private set
    /** Why no throw can be seen, or null: "calibration" or "wall". */
    @Volatile var trouble: String? = null; private set
    @Volatile private var fallbackWall: RoomSurfaces.Fingerprint? = null
    @Volatile var people = 0; private set
    private var emptySince = 0L
    private var lastStep = 0L
    private var pxPerM = 0.0
    /** The last hits, newest last, for the state and the checks at the wall. */
    private val log = ArrayDeque<Map<String, Any?>>()
    /** The best run of each level in this home's room, one number a level. */
    private val recordFile by lazy { java.io.File(svc.filesDir, "duck_records.txt") }
    /** The outlines of the pictures, from the screen that loaded them. */
    @Volatile var shape: DuckShape? = null
        set(v) { field = v; synchronized(lock) { world?.shape = v } }
    /** The person nearest to the wall, m from it; null = nobody seen. */
    @Volatile private var nearest: Double? = null
    private var ballsSeen = 0L
    private var framesSeen = 0L

    fun hasCamera() = svc.cluster.kinectSource()

    @Synchronized
    fun start() {
        if (open) return
        synchronized(lock) { world = null; tracker.reset(); log.clear(); ballsSeen = 0; framesSeen = 0 }
        lastStep = 0L; emptySince = SystemClock.elapsedRealtime()
        open = true
        if (!preview) sfx.start() // a look at the pond is silent
        svc.kinect.link.wantBalls = 67 // a tennis ball
        svc.kinect.link.listen(listener)
        svc.kinect.touch()
        val cal = svc.kinectFx.cal
        trouble = if (cal == null) "calibration" else null
        if (cal != null && RoomSurfaces.Fingerprint.decode(cal.wall) == null) thread(name = "duck-wall", isDaemon = true) {
            // a calibration from before the wall was kept with it: ask the Kinect once
            val r = svc.kinect.link.call("GET", "/surfaces?frames=10", 15_000)
            val w = if (r.ok) runCatching { org.json.JSONObject(r.text).optString("wall") }.getOrNull() else null
            fallbackWall = RoomSurfaces.Fingerprint.decode(w)
            if (fallbackWall == null) trouble = "wall"
        }
        AgentLog.add("duck: open (${level().id})${trouble?.let { ", no $it" } ?: ""}")
    }

    @Synchronized
    fun stop() {
        if (!open) return
        open = false
        svc.kinect.link.wantBalls = 0
        svc.kinect.link.unlisten(listener)
        svc.kinect.touch()
        sfx.stop()
        synchronized(lock) { world?.let { saveRecords(it); AgentLog.add("duck: closed (${it.hits} of ${it.throws} hit, best ${it.bestStreak} in a row, ${it.level.id})") } }
    }

    private fun level() = DuckLevel.of(svc.settings.effective("duck_level"))

    /** The next / previous level (remote, web); kept for next time. */
    fun stepLevel(d: Int) {
        val all = DuckLevel.values()
        val n = synchronized(lock) { val w = world ?: return; all[Math.floorMod(w.level.ordinal + d, all.size)].also { w.level = it } }
        svc.store.put(Keys.set("duck_level"), n.id, "duck level (remote)")
    }

    /** From the start: no feathers, the level of the setting. */
    fun newGame() = synchronized(lock) { world = null }

    // ---- the throw --------------------------------------------------------------------------------------------------

    private val px = FloatArray(3)

    /** Camera metres -> metres in the picture ([DuckWorld]'s); null outside what the calibration maps. */
    private fun toPicture(room: RoomFrame, x: Float, y: Float, z: Float, pitch: Float): DoubleArray? {
        val r = room.toRoom(x, y, z)
        if (!room.toWallPx(r[0], r[1], r[2], pitch, PW, PH, px) || px[2] < 50f) return null
        return doubleArrayOf(px[0] / px[2].toDouble(), (PH - px[1]) / px[2].toDouble(), px[2].toDouble())
    }

    private fun onFrame(f: BodyFrame) {
        if (!open) return
        val room = svc.kinect.body.roomFor(f)
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            framesSeen++; ballsSeen += f.balls.size
            val n = f.people.size
            if (n > 0 && people == 0 && now - emptySince > 6000) world?.greet()
            if (n > 0) emptySince = now
            people = n
            val cal = room.cal ?: return
            val mine = room.copy()
            val fp = RoomSurfaces.Fingerprint.decode(cal.wall) ?: fallbackWall ?: return
            val wall = BallTracker.Wall.of(fp, f.pitchDeg)
            tracker.wall = wall
            tracker.floorY = if (f.mountH > 0.5f) -f.mountH.toDouble() else -99.0
            if (world == null) make(mine, wall, f)
            val w = world ?: return
            val near = f.people.mapNotNull { q ->
                val off = wall.off(q.x.toDouble(), -1.2, q.z.toDouble())
                // straight ahead of them on the wall, hip high
                val p = toPicture(mine, (q.x - wall.nx * off).toFloat(), -1.2f, (q.z - wall.nz * off).toFloat(), f.pitchDeg) ?: return@mapNotNull null
                if (off in 0.0..6.0) DuckWorld.Near(p[0], off) else null
            }
            nearest = near.minOfOrNull { it.off }
            w.near(near)
            for (h in tracker.step(f)) {
                val p = toPicture(mine, h.x, h.y, h.z, f.pitchDeg) ?: continue
                // over the edge of the picture: the ball went elsewhere, and that is no miss
                val inside = p[0] in -0.1..w.w + 0.1 && p[1] in -0.05..w.h + 0.1
                // the wall shows now what was drawn LEAD_MS ago, and the ball is there at h.tMs
                val ago = (now + LEAD_MS - h.tMs) / 1000.0
                val d = w.away(p[0], p[1], ago)
                // who threw it: the one nearest to its way, and nobody seen is nobody too near
                val from = near.filter { kotlin.math.abs(it.x - p[0]) < 1.5 }.minOfOrNull { it.off }
                val at = "duck ${r(w.x)}, ${r(w.y)} ${w.mode.name.lowercase()} ${if (w.right) "right" else "left"}"
                val what = if (!inside) "out" else w.ball(p[0], p[1], ago, from).name.lowercase()
                note(h, p, d, "$what ${w.level.id}", now, at)
                saveRecords(w)
            }
            tracker.coming(now)?.let { c ->
                val p = toPicture(mine, c.x, c.y, c.z, f.pitchDeg)
                if (p != null) w.coming(p[0], p[1], (c.tMs - now - LEAD_MS) / 1000.0)
            }
        }
        sounds()
    }

    private fun note(h: BallTracker.Hit, p: DoubleArray, d: Double, what: String, now: Long, at: String) {
        log.addLast(mapOf("what" to what, "x" to r(p[0]), "y" to r(p[1]), "off_m" to r(d), "speed" to r(h.speed.toDouble()), "ahead_ms" to h.tMs - now, "late" to h.late, "thrower_m" to nearest?.let { r(it) }))
        if (log.size > 40) log.removeFirst()
        AgentLog.add("duck: $what at ${r(p[0])}, ${r(p[1])} m (${r(d)} m off, ${r(h.speed.toDouble())} m/s, ${if (h.late) "seen coming back" else "${h.tMs - now} ms ahead"}, nearest person ${nearest?.let { r(it) } ?: "-"} m, $at)")
    }

    private fun r(v: Double) = Math.round(v * 100) / 100.0

    /** The pond in this wall's metres, and how high up it a ball is still seen. */
    private fun make(room: RoomFrame, wall: BallTracker.Wall, f: BodyFrame) {
        // the wall straight ahead of the Kinect, a little below it
        val y = -0.8; val z = (wall.dist + wall.ny * y) / -wall.nz
        val c = toPicture(room, 0f, y.toFloat(), z.toFloat(), f.pitchDeg) ?: return
        pxPerM = c[2]
        val w = PW / pxPerM; val h = PH / pxPerM
        val seen = tan(Math.toRadians(f.pitchDeg.toDouble() + HALF_VIEW)) * wall.dist
        val top = toPicture(room, 0f, seen.toFloat(), z.toFloat(), f.pitchDeg)?.get(1) ?: (h * 0.78)
        // how much wall the Kinect sees beyond each end of the picture, low down: the frog goes where there is more,
        // for a ball is said before it lands, so all its way there must be in view (p3: 0.2 m at the right, 1 m at the left)
        val ends = listOf(0.01f, 0.98f).mapNotNull { u ->
            val q = KinectCam.metres(u, 0.48f, 1f, f.pitchDeg); val k = -wall.dist / (wall.off(q[0].toDouble(), q[1].toDouble(), q[2].toDouble()) - wall.dist)
            toPicture(room, (q[0] * k).toFloat(), (q[1] * k).toFloat(), (q[2] * k).toFloat(), f.pitchDeg)?.get(0)
        }
        val left = if (ends.size < 2) 0.0 else -ends.min(); val right = if (ends.size < 2) 0.0 else ends.max() - w
        world = DuckWorld(w, h, top.coerceIn(h * 0.5, h * 0.95), (SystemClock.elapsedRealtime() and 0xffff).toInt(), frogLeft = right < left - 0.1).also { prepare(it) }
        AgentLog.add("duck: picture %.2f x %.2f m, balls seen up to %.2f m, past its ends %.2f m left, %.2f m right".format(w, h, top, left, right))
    }

    private fun prepare(w: DuckWorld) {
        w.level = level(); w.shape = shape
        try { recordFile.takeIf { it.isFile }?.readText()?.trim()?.split(' ')?.forEachIndexed { i, v -> if (i < w.records.size) w.records[i] = v.toInt() } }
        catch (e: Exception) { AgentLog.add("duck: records not read (${e.message})") }
        kept = w.records.toList()
    }

    private var kept = emptyList<Int>()

    /** A run ends a while after its last hit, so this is asked at each throw and when the game closes. */
    private fun saveRecords(w: DuckWorld) {
        val now = w.records.toList()
        if (preview || now == kept) return
        kept = now
        thread(name = "duck-records", isDaemon = true) { try { recordFile.writeText(now.joinToString(" ")) } catch (e: Exception) { AgentLog.add("duck: records not kept (${e.message})") } }
    }

    /** A throw without a ball (`POST /api/games/duck?action=throw&x=&y=`, metres; none = at the duck): for a look at the wall. */
    fun pretend(x: Double?, y: Double?): Boolean {
        val r = synchronized(lock) { val w = world ?: return false; w.ball(x ?: w.x, y ?: (w.y + 0.12)) == DuckWorld.Throw.HIT }
        sounds()
        return r
    }

    // ---- drawing ----------------------------------------------------------------------------------------------------

    /** Moves the world to now and hands it to [draw] under the lock. False = no pond yet (no Kinect frame, no calibration). */
    fun frame(draw: (DuckWorld) -> Unit): Boolean {
        val t = SystemClock.elapsedRealtimeNanos()
        val ok = synchronized(lock) {
            // without a Kinect feed (a look at the wall from the desk) the pond has the usual size
            val w = world ?: if (preview) DuckWorld(3.77, 2.12).also { prepare(it); world = it } else return@synchronized false
            w.step(if (lastStep == 0L) 0.0 else (t - lastStep) / 1e9)
            draw(w); true
        }
        lastStep = t
        sounds()
        return ok
    }

    @Volatile var preview = false

    private fun sounds() { for (e in synchronized(lock) { world?.take() ?: return }) sfx.play(e.sound, e.x, e.strength) }

    fun json(): Json.Obj = synchronized(lock) {
        val w = world
        Json.obj("open" to open, "here" to hasCamera(), "trouble" to trouble, "phase" to if (open) "play" else "closed",
            "people" to people, "level" to (w?.level ?: level()).id, "feathers" to w?.feathers, "throws" to w?.throws, "hits" to w?.hits,
            "streak" to w?.streak, "best_streak" to w?.bestStreak, "size" to w?.let { r(it.size) }, "score" to w?.score, "multiplier" to w?.mult,
            "records" to w?.let { Json.obj(*DuckLevel.values().map { l -> l.id to it.records[l.ordinal] }.toTypedArray()) }, "nearest_person_m" to nearest?.let { r(it) }, "hiding" to w?.hiding,
            "duck" to w?.let { Json.obj("mode" to it.mode.name.lowercase(), "mood" to it.mood.name.lowercase(), "x" to r(it.x), "y" to r(it.y), "watching" to it.watching) },
            "picture_m" to w?.let { listOf(r(it.w), r(it.h)) }, "seen_to_m" to w?.let { r(it.top) },
            "kinect_frames" to framesSeen, "ball_sized" to ballsSeen, "last" to log.map { Json.obj(*it.entries.map { e -> e.key to e.value }.toTypedArray()) })
    }

    companion object {
        /** The picture the numbers are in; the calibration works in shares of it. */
        const val PW = 1920
        const val PH = 1080
        /** The picture shows what was drawn this much later, ms (BodyHub's lead). */
        const val LEAD_MS = 110L
        /** Half of the Kinect's vertical view, deg (60 of 145 cells). */
        const val HALF_VIEW = 22.48
    }
}
