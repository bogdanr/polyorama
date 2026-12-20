package io.github.bogdanr.polyorama.core.tutorial

/**
 * The tutorials' state machine (SMC-PAD plan PD8), one per wall: the offer, the lesson running, its step, the lines
 * after it (done, put away), the tips, and what has been learnt (kept in `files/tutorial.json` through [toJson]/[load]).
 *
 * - **Offered once, never forced:** the first time someone reaches a place ([arrive]) with an input the place has a
 *   lesson for, one line offers it for [OFFER_MS] ([accept] starts it, anything else lets it go).
 * - **Learn by doing:** a step finishes when its [Matcher]s see what it asks for ([event]); never on "OK, next". After
 *   [TRY_MS] with nothing done the line becomes the shorter "Try: …"; after [DEMO_MS] the wall shows it once itself
 *   ([takeDemo]) and hands back, the timers starting again.
 * - **Words follow the input in use:** an event from another input the lesson knows switches its words (and steps).
 * - **Skip and resume:** [skip] puts the lesson away where it was; [start] picks it up there (a finished one replays).
 * - **A lesson stays in its place:** reaching another place with lessons of its own (VMS-1 while the menu's lesson
 *   runs) sets the lesson aside ([setAside]), silently, and coming back resumes it ([resume]); the pad and the keys
 *   belong to that place, and a lesson's words and demos must not point at another one (owner 2026-12-04: the menu's
 *   lesson went on inside VMS-1, "hit the glowing pad to move to the next card", and its demo hit a drum every 22 s).
 * - **A demo acts once a step:** after that the wall only shows where (the ring); it never keeps playing for someone.
 * - **Tips:** while no lesson runs, the [Coach]'s line for the place, at most once per tip every 10 minutes.
 * - [enabled] false (the `tips` setting off, or Exhibit): no offers and no tips; a lesson asked for still runs.
 *
 * Not thread-safe: the wall calls it under one lock. Times are the caller's ms clock (wall-clock, so tips keep their
 * pace across restarts).
 */
class TutorialState(val lessons: List<Lesson> = Lessons.ALL, val coach: Coach = Coach()) {
    enum class Kind { OFFER, STEP, DONE, SKIPPED, TIP }

    /**
     * What the wall shows now: [text] a string key; for a step its place ([step] of [steps], from 0), whether the line
     * is the "Try:" one ([trying]) or the wall is showing it ([demo]), where it points ([anchor]), when the step before
     * was done ([passedAt], for a tick) and a skip being held ([hold] 0..1). [since] = when this line began (fades).
     */
    data class View(
        val kind: Kind, val lesson: String, val text: String, val input: Input,
        val step: Int = 0, val steps: Int = 0, val anchor: Anchor? = null,
        val trying: Boolean = false, val demo: Boolean = false, val hold: Double = 0.0,
        val since: Long = 0, val passedAt: Long = Long.MIN_VALUE / 2,
    ) {
        fun toJson(): Map<String, Any?> = linkedMapOf(
            "kind" to kind.name.lowercase(), "lesson" to lesson, "text" to text, "input" to input.id, "step" to step, "steps" to steps,
            "anchor" to anchor?.let { "${it.kind}:${it.id}" }, "trying" to trying, "demo" to demo, "hold" to hold,
        )
    }

    // ---- what has been learnt (kept) ----
    val done = LinkedHashSet<String>()
    /** Where a lesson put away stands: its step's index in [Lesson.steps]. */
    val at = HashMap<String, Int>()
    /** "<lesson>|<input>": offered already. */
    val offered = HashSet<String>()
    var enabled = true

    // ---- now ----
    var lesson: Lesson? = null
        private set
    var input = Input.REMOTE
        private set
    private var caps: Set<String> = emptySet()
    private var index = 0
    private var stepAt = 0L
    private val counts = HashMap<Int, Int>()
    private var demoDue = true
    private var demoActed = false
    /** A lesson set aside by another place ([setAside]), and its input: [resume] picks it up. */
    private var aside: Lesson? = null
    private var asideInput = Input.REMOTE
    private var passedAt = Long.MIN_VALUE / 2

    private var offer: Lesson? = null
    private var offerInput = Input.REMOTE
    private var offerAt = 0L

    private var line: Kind? = null
    private var lineText = ""
    private var lineLesson = ""
    private var lineAt = 0L

    private var tip: Tip? = null
    private var tipAt = 0L

    private var place = ""
    private var placeInput = Input.REMOTE
    private var placeSince = 0L

    /** A skip held, 0..1 (the wall measures the hold). */
    var hold = 0.0

    val offering: Lesson? get() = offer
    val running: Boolean get() = lesson != null

    fun byId(id: String?) = lessons.firstOrNull { it.id == id }

    /** The place's lesson, if any. */
    fun lessonFor(place: String) = lessons.firstOrNull { it.place == place }

    /**
     * Someone is in [place] with [input] (called on each change, and as often as wanted). The first time for a lesson
     * there and that input, it is offered; [caps] = what the place has (`walls`, `fav`, `vms.playing`, [PadWatch.CAP_SECOND]).
     */
    fun arrive(place: String, input: Input, caps: Set<String>, now: Long) {
        if (place != this.place || input != placeInput) { this.place = place; placeInput = input; placeSince = now }
        this.caps = caps
        if (!enabled || lesson != null || offer != null || place.isEmpty()) return
        val l = lessons.firstOrNull { it.place == place && !it.byTip && input in it.inputs && it.id !in done } ?: return
        val key = "${l.id}|${input.id}"
        if (key in offered) return
        offered += key
        offer(l, input, now)
    }

    /** Nobody is in a place with lessons now (tips stop counting). */
    fun away() { place = "" }

    private fun offer(l: Lesson, i: Input, now: Long) {
        offer = l; offerInput = i; offerAt = now; tip = null
    }

    /** The offer is taken (by [by], when it says who): its lesson starts, in the words of whoever took it. */
    fun accept(now: Long, by: Input? = null): Boolean {
        val l = offer ?: return false
        offer = null
        return start(l.id, by?.takeIf { it in l.inputs } ?: offerInput, caps, now)
    }

    /** Where a place's lessons belong: the menu and the pad as a remote are one, VMS-1 and its jamming are one. */
    fun family(place: String): String = when (place) {
        Lessons.MENU_PLACE, Lessons.PAD_PLACE -> Lessons.MENU_PLACE
        Lessons.VMS_PLACE, Lessons.VMS_JAM_PLACE -> Lessons.VMS_PLACE
        else -> place
    }

    /** The running lesson belongs to [place] (or no lesson runs). */
    fun belongs(place: String): Boolean = lesson?.let { family(it.place) == family(place) } ?: true

    /**
     * The wall is now in [place], a place with lessons of its own: a lesson of another place is set aside where it is
     * (no line: the place's own offer may come), and one set aside for this place picks up. True when something changed.
     */
    fun moved(place: String, now: Long): Boolean {
        if (place.isEmpty()) return false
        val l = lesson
        if (l != null && family(l.place) != family(place)) {
            at[l.id] = index; aside = l; asideInput = input
            lesson = null; hold = 0.0
            return true
        }
        val a = aside
        if (l == null && a != null && family(a.place) == family(place)) { aside = null; return start(a.id, asideInput, caps, now) }
        return false
    }

    /** A lesson set aside (see [moved]), or null. */
    val setAside: Lesson? get() = aside

    fun dismiss() { offer = null }

    /** What the place has now (a step that asks for something it lacks is left out when it comes up). */
    fun caps(c: Set<String>) { caps = c }

    /** Starts lesson [id] with [input]: where it was put away, else from the beginning. False: no such lesson. */
    fun start(id: String, input: Input, caps: Set<String>, now: Long): Boolean {
        val l = byId(id) ?: return false
        this.caps = caps
        lesson = l; this.input = if (input in l.inputs) input else l.inputs.first()
        offer = null; line = null; tip = null; hold = 0.0
        if (aside?.id == l.id) aside = null
        val from = if (l.id in done) 0 else at[l.id] ?: 0
        index = from - 1
        if (!next(now)) { lesson = null; return false }
        return true
    }

    /** Moves to the next step this input and place have; false = none left. */
    private fun next(now: Long): Boolean {
        val l = lesson ?: return false
        var i = index + 1
        while (i < l.steps.size && !l.steps[i].usable(input, caps)) i++
        if (i >= l.steps.size) return false
        index = i; stepAt = now; counts.clear(); demoDue = true; demoActed = false
        return true
    }

    /** Puts the lesson away where it is ([start] picks it up there). */
    fun skip(now: Long) {
        val l = lesson ?: run { offer = null; aside = null; return }
        at[l.id] = index
        lesson = null; hold = 0.0
        say(Kind.SKIPPED, "tut_skipped", l.id, now)
    }

    private fun say(k: Kind, text: String, lessonId: String, now: Long) { line = k; lineText = text; lineLesson = lessonId; lineAt = now }

    /** Something happened. True when it finished a step. */
    fun event(e: TutorialEvent, now: Long): Boolean {
        coach.event(e)
        val l = lesson ?: return false
        val who = e.input
        if (who != null && who != input && who in l.inputs) {
            input = who
            if (!l.steps[index].usable(input, caps)) { index--; if (!next(now)) return finish(l, now) }
        }
        val step = l.steps[index]
        var hit = false
        step.done.forEachIndexed { i, m ->
            if (m.matches(e)) {
                val n = (counts[i] ?: 0) + 1
                counts[i] = n
                if (n >= m.count) hit = true
            }
        }
        if (!hit) return false
        passedAt = now
        if (!next(now)) finish(l, now)
        return true
    }

    private fun finish(l: Lesson, now: Long): Boolean {
        done += l.id; at.remove(l.id); lesson = null; hold = 0.0
        say(Kind.DONE, l.doneText, l.id, now)
        return true
    }

    /** The step showing now, or null. */
    val step: Step? get() = lesson?.steps?.getOrNull(index)

    /**
     * The demo, once, when a step has waited [DEMO_MS]: what the wall does (null: nothing to do, the ring still pulses).
     * After [DEMO_SHOW_MS] the step hands back and its timers start again.
     */
    fun takeDemo(now: Long): Demo? {
        val s = step ?: return null
        if (!demoDue || now - stepAt < DEMO_MS) return null
        demoDue = false
        val d = s.demo(input) ?: return null
        if (!d.acts) return d
        if (demoActed) return d.copy(acts = false)
        demoActed = true
        return d
    }

    /** What the wall shows now, or null. */
    fun view(now: Long): View? {
        val l = lesson
        if (l != null) {
            var t = now - stepAt
            if (!demoDue && t >= DEMO_MS + DEMO_SHOW_MS) { stepAt = now; demoDue = true; t = 0 }
            val s = l.steps[index]
            val usable = l.steps(input, caps)
            val pos = usable.indexOf(s).coerceAtLeast(0)
            val demo = t >= DEMO_MS
            val trying = t >= TRY_MS && !demo
            return View(Kind.STEP, l.id, if (trying) s.tryText(input) else s.text(input), input, pos, usable.size, s.anchor(input),
                trying = trying, demo = demo, hold = hold, since = if (trying) stepAt + TRY_MS else stepAt, passedAt = passedAt)
        }
        offer?.let { o ->
            if (now - offerAt < OFFER_MS) return View(Kind.OFFER, o.id, o.offerText(offerInput), offerInput, since = offerAt,
                anchor = offerAnchor(o, offerInput), hold = hold)
            offer = null
        }
        line?.let { k ->
            if (now - lineAt < LINE_MS) return View(k, lineLesson, lineText, input, since = lineAt)
            line = null
        }
        tip?.let { tp ->
            if (now - tipAt < Coach.SHOW_MS) return View(Kind.TIP, "", tp.text, placeInput, since = tipAt)
            tip = null
        }
        if (enabled && place.isNotEmpty()) coach.due(place, placeInput, now - placeSince, now, done)?.let { tp ->
            coach.shown(tp, now)
            if (tp.lesson.isNotEmpty()) {
                val tl = byId(tp.lesson)
                if (tl != null && placeInput in tl.inputs) { offer(tl, placeInput, now); return view(now) }
            } else {
                tip = tp; tipAt = now
                return View(Kind.TIP, "", tp.text, placeInput, since = now)
            }
        }
        return null
    }

    /** Where an offer points: the pad's OK pad (the remote) or its Stop button (an instrument). */
    private fun offerAnchor(l: Lesson, i: Input): Anchor? = if (i != Input.PAD) null
        else if (l.offerText(i) == "tut_offer_stop") Anchor.button("stop") else Anchor.pads(9)

    /** The lessons for `GET /api/tutorial` and System > Help > Lessons: id, place, done, where it was put away. */
    fun list(): List<Map<String, Any?>> = lessons.map { l ->
        // "Step 3 of 7" in the words of the lesson's first input (the list cannot know who will pick it up)
        val shown = l.steps.withIndex().filter { (_, s) -> s.usable(l.inputs.first(), setOf("walls", "fav")) }
        val left = at[l.id]
        linkedMapOf("id" to l.id, "title" to l.title, "about" to l.about, "place" to l.place, "inputs" to l.inputs.map { it.id },
            "steps" to shown.size, "done" to (l.id in done), "at" to left,
            "step" to left?.let { a -> shown.count { it.index < a } + 1 },
            // each input's lines, in order, with every step a room can have (the web's How to play pages)
            "lines" to l.inputs.associate { i -> i.id to l.steps(i, setOf("walls", "fav")).map { it.text(i) } })
    }

    // ---- kept ----

    fun toJson(): Map<String, Any?> = linkedMapOf(
        "format" to "polyorama.tutorial", "version" to 1,
        "done" to done.toList(), "at" to at.toSortedMap(), "offered" to offered.sorted(),
        "found" to coach.found.sorted(), "tips" to coach.shownAt.toSortedMap(),
    )

    @Suppress("UNCHECKED_CAST")
    fun load(m: Map<String, Any?>) {
        done.clear(); at.clear(); offered.clear(); coach.found.clear(); coach.shownAt.clear()
        (m["done"] as? List<Any?>)?.forEach { if (it is String) done += it }
        (m["at"] as? Map<String, Any?>)?.forEach { (k, v) -> (v as? Number)?.let { at[k] = it.toInt() } }
        (m["offered"] as? List<Any?>)?.forEach { if (it is String) offered += it }
        (m["found"] as? List<Any?>)?.forEach { if (it is String) coach.found += it }
        (m["tips"] as? Map<String, Any?>)?.forEach { (k, v) -> (v as? Number)?.let { coach.shownAt[k] = it.toLong() } }
    }

    companion object {
        /** The offer's line stays this long. */
        const val OFFER_MS = 6_000L
        /** Nothing done this long: the shorter "Try:" line. */
        const val TRY_MS = 8_000L
        /** Nothing done this long: the wall shows it once. */
        const val DEMO_MS = 20_000L
        /** The demo's own time before the step hands back. */
        const val DEMO_SHOW_MS = 2_500L
        /** A done / put-away line stays this long. */
        const val LINE_MS = 3_500L
        /** A skip held this long puts the lesson away (hold Back; the pad's Stop). */
        const val SKIP_MS = 2_000L
        /** An offer taken by holding (the pad's Stop on an instrument). */
        const val ACCEPT_MS = 600L
    }
}
