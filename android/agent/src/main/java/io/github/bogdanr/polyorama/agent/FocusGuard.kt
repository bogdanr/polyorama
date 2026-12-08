package io.github.bogdanr.polyorama.agent

/**
 * Nothing moves the lens unless someone asks (plan focus-v2 FX7; owner 2026-12-08: "P3 got out of focus again on
 * its own without being touched ... This should never happen").
 *
 * What moved it: the HY450's own autofocus (`com.hysd.vafocus`). With `persist.sys.vafocus` / `persist.sys.upvafocus`
 * on, `PhoneWindowManager` starts it at boot, every time system_server restarts (p3 died of `bad_alloc` at
 * 22:33 on 2026-12-07 and the service refocused it badly a second later) and on every shake the tilt sensor
 * reports (`SWAY`). With both off it does nothing. So at every start they are put off, and checked again
 * every minute (the vendor menu can turn them back on); Polyorama's own Auto focus replaces it.
 *
 * Then the motor's count is watched every [PERIOD_MS]: a change that Polyorama did not make (no write of
 * ours in the last [OWN_MS], no auto focus running) is logged and kept for `GET /api/focus/auto` (`moved`):
 * the remote's focus keys, or something we do not know of yet.
 *
 * Every move is also added up into [fromGood]: the steps since the last good auto focus, kept across restarts
 * (a reboot resets the count, not the lens). Auto focus starts the way back ([FocusRun]) instead of searching
 * the wrong way first. Steps lost at an end of travel make it approximate: it gives the way, not the place.
 */
object FocusGuard {
    private const val PERIOD_MS = 3_000L
    private const val OWN_MS = 4_000L
    private const val PROPS_EVERY = 20 // checks (one minute)
    private val PROPS = listOf("persist.sys.vafocus", "persist.sys.upvafocus")

    private val moves = ArrayDeque<Json.Obj>()
    @Volatile private var started = false
    private const val FILE = "focus_from_good.txt"
    private var dir: java.io.File? = null

    /** Steps (by the count) since the last good auto focus; null = none yet. */
    @Volatile var fromGood: Int? = null; private set

    /** [fromGood] with the moves since the last check (one may have just been made). */
    fun fromGoodNow(): Int? = synchronized(this) { val g = fromGood ?: return null; val b = base ?: return g; val c = FocusMotor.count() ?: return g; g + (c - b) }
    @Volatile private var base: Int? = null

    /** After a good auto focus: here is sharp. */
    fun markGood() { synchronized(this) { fromGood = 0; base = FocusMotor.count() }; save() }

    private fun save() = runCatching { dir?.let { java.io.File(it, FILE).writeText((fromGood?.toString() ?: "") + "\n") } }

    /** The last moves nobody asked Polyorama for, newest last. */
    fun moved(): List<Json.Obj> = synchronized(moves) { moves.toList() }

    /** The vendor's autofocus off; null = it was off, else what was switched off. */
    fun vendorOff(): String? {
        if (!Sys.H726) return null
        val on = PROPS.filter { Sys.getprop(it) == "1" }
        if (on.isEmpty()) return null
        val failed = on.filterNot { Sys.setprop(it, "0") || (Sys.exec(Sys.SU, "-c", "setprop $it 0").ok && Sys.getprop(it) == "0") }
        return on.joinToString(", ") + if (failed.isEmpty()) " off" else " (still on: ${failed.joinToString(", ")})"
    }

    fun start(ctx: android.content.Context) {
        if (!FocusMotor.present || started) return
        started = true
        dir = ctx.filesDir
        fromGood = runCatching { java.io.File(ctx.filesDir, FILE).readText().trim().toIntOrNull() }.getOrNull()
        Thread({
            vendorOff()?.let { AgentLog.add("focus: the projector's own autofocus was on ($it): it moves the lens after a restart or a shake") }
            var n = 0
            while (true) {
                Thread.sleep(PERIOD_MS)
                try {
                    if (++n % PROPS_EVERY == 0) vendorOff()?.let { AgentLog.add("focus: the projector's own autofocus was turned on again ($it)") }
                    val c: Int; val b: Int?
                    synchronized(this) { c = FocusMotor.count() ?: continue; b = base; base = c; if (b != null && c != b) fromGood = fromGood?.plus(c - b) }
                    if (b != null && c != b) save()
                    val ours = io.github.bogdanr.polyorama.agent.camkey.FocusRun.running ||
                        android.os.SystemClock.elapsedRealtime() - FocusMotor.lastWriteMs < OWN_MS
                    if (!ours && b != null && c != b) {
                        val vendor = PROPS.map { Sys.getprop(it) }.joinToString("/")
                        AgentLog.add("focus: the lens moved ${c - b} steps without Polyorama (count $b -> $c; remote focus keys or the projector's own software; vendor autofocus $vendor)")
                        synchronized(moves) {
                            moves.addLast(Json.obj("at" to System.currentTimeMillis(), "from" to b, "to" to c))
                            while (moves.size > 10) moves.removeFirst()
                        }
                    }
                } catch (e: Exception) { CrashLog.caught("focus guard", e) }
            }
        }, "focus-guard").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }
}
