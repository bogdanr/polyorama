package io.github.bogdanr.polyorama.core.midi

/**
 * What Pad Live shows (SMC-PAD plan PD1): every element of one device as it is now — a pad's velocity and when it was
 * hit, a knob's value, a button held — which ones were tried since the screen opened, the bank, and the last [LOG]
 * messages with the ones no element explains counted as unknown.
 *
 * [input] runs on the MIDI thread for every message of the device (it does not allocate, apart from a log entry);
 * the screen copies it out with [copyTo] once a frame, so it never draws while holding the lock. Times are ms on
 * the caller's clock. When the device's profile changes (a generic one grows with each new note), [rebind] keeps
 * what was seen, by element id.
 */
class LiveModel(profile: ControllerProfile) {
    /**
     * One logged message: [pos] is the element's place in the profile, -1 when none explains it; [unknown] when that
     * profile is a written one (a generic profile only draws keys and knobs, so its bends are not unknown).
     */
    class Entry(val seq: Long, val ms: Long, val status: Int, val d1: Int, val d2: Int, val pos: Int, val bank: Int, val unknown: Boolean)

    /** A copy for one frame; its arrays are reused while the profile keeps its size. */
    class Snap {
        var profile: ControllerProfile? = null
        var value = IntArray(0); var velocity = IntArray(0); var down = BooleanArray(0); var at = LongArray(0)
        var bankOf = IntArray(0); var touched = BooleanArray(0)
        var bank = 0; var unknown = 0; var count = 0L; var lastMs = 0L; var leaveSince = 0L
        var tested = 0; var testable = 0
        val log = arrayOfNulls<Entry>(LOG)
        var logN = 0
    }

    var profile: ControllerProfile = profile
        private set
    private var value = IntArray(profile.elements.size)
    private var velocity = IntArray(profile.elements.size)
    private var down = BooleanArray(profile.elements.size)
    private var at = LongArray(profile.elements.size)
    private var bankOf = IntArray(profile.elements.size)
    private var touched = BooleanArray(profile.elements.size)
    private var bank = 0
    private var unknown = 0
    private var count = 0L
    private var lastMs = 0L
    private var leaveSince = 0L
    private var seq = 0L
    /** Newest first. */
    private val log = arrayOfNulls<Entry>(LOG)
    private var logN = 0
    private var leavePos = leaveOf(profile)

    /** A message from the device; [hit] is what [ControllerProfile.find] said about it (null: unknown). */
    @Synchronized fun input(m: MidiMsg, hit: ControllerProfile.Hit?, now: Long) {
        count++; lastMs = now
        val pos = if (hit != null && hit.pos in value.indices && profile.elements[hit.pos] === hit.element) hit.pos
            else if (hit != null) profile.elements.indexOf(hit.element) else -1
        if (pos >= 0) {
            val e = profile.elements[pos]
            touched[pos] = true
            at[pos] = now
            when {
                m.isNote -> {
                    if (m.noteOn) {
                        down[pos] = true; velocity[pos] = m.d2; value[pos] = m.d2; bankOf[pos] = hit!!.bank
                        if (e.kind == ControllerProfile.Kind.PAD) bank = hit.bank
                    } else { down[pos] = false; value[pos] = 0 }
                }
                e.kind == ControllerProfile.Kind.BUTTON -> {
                    val on = m.value > 0
                    value[pos] = m.value
                    if (on && !down[pos] && pos == leavePos) leaveSince = now
                    if (!on && pos == leavePos) leaveSince = 0L
                    down[pos] = on
                }
                else -> value[pos] = m.value
            }
        } else if (profile.isAftertouch(m)) {
            // pressure on the pads held (one value for all of them): their fill follows it
            for (i in down.indices) if (down[i] && profile.elements[i].kind == ControllerProfile.Kind.PAD) { velocity[i] = m.d1; at[i] = now }
        } else if (!profile.generic) unknown++   // a generic profile draws only keys and knobs: a bend is not "unknown"
        // newest first: shift the rest down by one
        for (i in minOf(logN, LOG - 1) downTo 1) log[i] = log[i - 1]
        log[0] = Entry(++seq, now, m.status, m.d1, m.d2, pos, hit?.bank ?: 0, pos < 0 && !profile.generic && !profile.isAftertouch(m))
        if (logN < LOG) logN++
    }

    /** The device's profile changed (a generic one learnt a note): what was seen stays, by element id. */
    @Synchronized fun rebind(p: ControllerProfile) {
        if (p === profile) return
        val old = profile
        val n = p.elements.size
        val v = IntArray(n); val ve = IntArray(n); val d = BooleanArray(n); val a = LongArray(n); val b = IntArray(n); val t = BooleanArray(n)
        val was = HashMap<String, Int>().also { m -> old.elements.forEachIndexed { i, e -> m[e.id] = i } }
        p.elements.forEachIndexed { i, e ->
            val o = was[e.id] ?: return@forEachIndexed
            v[i] = value[o]; ve[i] = velocity[o]; d[i] = down[o]; a[i] = at[o]; b[i] = bankOf[o]; t[i] = touched[o]
        }
        // log entries point at the old places: move them too
        for (k in 0 until logN) {
            val e = log[k] ?: continue
            if (e.pos < 0) continue
            val id = old.elements.getOrNull(e.pos)?.id
            val np = if (id == null) -1 else p.elements.indexOfFirst { it.id == id }
            log[k] = Entry(e.seq, e.ms, e.status, e.d1, e.d2, np, e.bank, np < 0 && !p.generic)
        }
        profile = p; value = v; velocity = ve; down = d; at = a; bankOf = b; touched = t
        leavePos = leaveOf(p)
    }

    /** Starts the checklist again (the screen opened). */
    @Synchronized fun clear() {
        value.fill(0); velocity.fill(0); down.fill(false); at.fill(0); bankOf.fill(0); touched.fill(false)
        unknown = 0; count = 0; leaveSince = 0; logN = 0; log.fill(null)
    }

    @Synchronized fun copyTo(s: Snap) {
        val n = value.size
        if (s.value.size != n) {
            s.value = IntArray(n); s.velocity = IntArray(n); s.down = BooleanArray(n); s.at = LongArray(n)
            s.bankOf = IntArray(n); s.touched = BooleanArray(n)
        }
        s.profile = profile
        System.arraycopy(value, 0, s.value, 0, n); System.arraycopy(velocity, 0, s.velocity, 0, n)
        System.arraycopy(down, 0, s.down, 0, n); System.arraycopy(at, 0, s.at, 0, n)
        System.arraycopy(bankOf, 0, s.bankOf, 0, n); System.arraycopy(touched, 0, s.touched, 0, n)
        s.bank = bank; s.unknown = unknown; s.count = count; s.lastMs = lastMs; s.leaveSince = leaveSince
        var tested = 0; var testable = 0
        for (i in 0 until n) if (profile.elements[i].msg != ControllerProfile.Msg.NONE) { testable++; if (touched[i]) tested++ }
        s.tested = tested; s.testable = testable
        System.arraycopy(log, 0, s.log, 0, LOG); s.logN = logN
    }

    /** For the API (`GET /api/midi/state` `live`). */
    @Synchronized fun toJson(): Map<String, Any?> {
        val s = Snap().also { copyTo(it) }
        return linkedMapOf("tested" to s.tested, "testable" to s.testable, "bank" to s.bank, "unknown" to s.unknown, "count" to s.count,
            "touched" to profile.elements.filterIndexed { i, _ -> s.touched[i] }.map { it.id },
            "held" to profile.elements.filterIndexed { i, _ -> s.down[i] }.map { it.id })
    }

    companion object {
        /** Messages in the log strip. */
        const val LOG = 6
        /** The button held to leave Pad Live: `<` (owner 2026-12-04: the pad's Stop is printed as Pause; `<` makes more sense). */
        const val LEAVE_ROLE = "prev"
        private fun leaveOf(p: ControllerProfile) = p.elements.indexOfFirst { it.role == LEAVE_ROLE }
    }
}
