package io.github.bogdanr.polyorama.core.mood

/**
 * What a projector does with a mood that does not fit its frame time (plan studio-inputs v1, P3,
 * P4; owner 2026-12-05: "minimum frame rates should be maybe 20 or 24 fps"). Pure rules, tested on
 * the host; the agent's `MoodLab` does the measuring.
 *
 * Before: at each background size it went down the frame rates (the mood's own, 20, 15, 10) and
 * only then to a smaller background, so a mood a little too heavy for 20 fps at half size played
 * at 15 fps (Northern lights on p4, 39 ms a frame), when a slightly softer background would have
 * kept it at 20.
 *
 * Now: the background gets smaller before the frame rate drops, and the frame rate is never
 * forced under [FLOOR_FPS] while a smaller background can still save it. A mood that asks for less
 * itself (a slow ambient one at 15, to stay cool) keeps what it asks. Rates are 60, 30 and 20, whole
 * numbers of the panel's 60 Hz refreshes: 24 would judder (`SceneView.fpsFor`).
 */
object MoodBench {
    /** Background sizes a mood may be given, best first (the share of the picture's width and height). */
    val SCALES = floatArrayOf(1f, 0.7f, 0.5f, 0.35f, 0.25f)

    /**
     * The size measured first. A mood that keeps its frame rate at it "fits"; one with time to
     * spare is then given a larger background, as large as still keeps that rate (owner
     * 2026-12-06: "The half resolution is not good enough ... at 1080p the pixels are visible up
     * close"). Half size was all a mood could have while the look's last pass took 15 ms of every
     * frame; it takes 6 now (look.glsl), and that time goes to the picture.
     */
    const val BASE_SCALE = 0.5f

    /** A larger size that reads over the budget by no more than this factor is measured a second time. */
    const val AGAIN = 1.3

    /** No mood is slowed under this by the projector while it can be helped. */
    const val FLOOR_FPS = 20

    /** A background this small or smaller looks soft: said with the result. */
    const val POOR_SCALE = 0.25f

    /**
     * The most pixels a mood is drawn with: 1280x720. A larger panel draws it at this size and the
     * panel's own scaler fills the wall (`SceneView.fitSurface`, as the heavy scenes do already).
     *
     * Measured on p1 (Mali-G31, a 1920x1080 panel, 2026-12-05) with the Firefly meadow example
     * playing on the wall: 47.1 ms of GPU work a frame at the panel's size, 12.6 frames a second
     * of the 20 it asks; 20.8 ms and a steady 20 at 1280x720. Every pass of a mood is paid for
     * each pixel (the look's last pass alone is about 15 ms at 720p), so at 1080p, 2.25 times the
     * pixels, no mood reached the floor, not even an empty one (55 ms).
     */
    const val SURFACE_PIXELS = 1280 * 720

    /** How much of a [w] x [h] panel's width and height a mood is drawn at: 1 up to [SURFACE_PIXELS]. */
    fun surfaceScale(w: Int, h: Int): Double =
        if (w <= 0 || h <= 0 || w.toLong() * h <= SURFACE_PIXELS) 1.0 else kotlin.math.sqrt(SURFACE_PIXELS.toDouble() / (w.toLong() * h))

    /** The size a mood is drawn at on a [w] x [h] panel: what the bench measures, because it is what plays. */
    fun surface(w: Int, h: Int): Pair<Int, Int> = surfaceScale(w, h).let { k ->
        if (k >= 1.0) w to h else Math.round(w * k).toInt() to Math.round(h * k).toInt()
    }

    /** One frame above this is a runaway shader: stop at once (it can reset a Mali GPU). */
    const val RUNAWAY_MS = 200.0

    /**
     * Frame time a mood may use at [fps]: 70 % of the slot (the wall also composes the frame and
     * runs the cluster). Advice for agents and the Studio's meter too.
     */
    fun budget(fps: Int) = 1000.0 / fps * 0.7

    enum class Verdict { OK, LOWER, REFUSE }

    /**
     * [slow]: it plays under the floor (nothing smaller was left to try): to be simplified.
     * [poor]: its background is drawn very small: it plays, and looks soft.
     * [tries]: every background size measured, with its mean frame time, largest first.
     */
    class Choice(
        val verdict: Verdict, val scale: Float, val fps: Int, val meanMs: Double,
        val slow: Boolean, val poor: Boolean, val why: String, val tries: List<Pair<Float, Double>>,
    )

    /** The frame rates a mood asking for [want] may be given without being slow, best first. */
    fun rates(want: Int): List<Int> = (listOf(want) + listOf(30, FLOOR_FPS).filter { it < want }).distinct()

    /**
     * Chooses the background size and frame rate for a mood that asks for [want] frames a second.
     * [scales]: the sizes that may be tried, best first (one when the pack fixed its own, or has no background).
     * [measure]: the mean frame time at a size, or null for a runaway frame (nothing more is tried).
     * It is called once per size (twice for a larger size that reads a little over: [AGAIN]), and only as far as needed: [BASE_SCALE] first; when that
     * keeps the rate asked for, the larger sizes while they keep it too; when it does not, the smaller ones.
     */
    fun choose(want: Int, scales: List<Float>, hasBackground: Boolean = true, measure: (Float) -> Double?): Choice {
        require(scales.isNotEmpty())
        val all = scales
        // The size measured first, the larger ones (smallest first) and the ladder down from it.
        val base = all.firstOrNull { it <= BASE_SCALE + 1e-4f } ?: all.last()
        val larger = all.filter { it > base }.sorted()
        @Suppress("NAME_SHADOWING") val scales = all.filter { it <= base }
        val floor = minOf(want, FLOOR_FPS)
        val tries = ArrayList<Pair<Float, Double>>()
        val known = HashMap<Float, Double>()
        var runaway = false
        fun mean(s: Float): Double? {
            known[s]?.let { return it }
            if (runaway) return null
            val m = measure(s)
            if (m == null) { runaway = true; return null }
            known[s] = m; tries += s to m
            return m
        }
        fun pct(s: Float) = (s * 100).toInt()
        fun at(s: Float, fps: Int, m: Double): Choice {
            val first = s >= scales[0] && fps == want
            val poor = hasBackground && s <= POOR_SCALE && !first
            val slow = fps < floor
            val why = when {
                first -> "fits"
                slow -> "too slow for $floor fps here: it plays at $fps fps with the background at ${pct(s)} %. Simplify the shader"
                poor -> "runs here at $fps fps, but only with the background at ${pct(s)} %, which looks soft. Simplify the shader to keep it sharp"
                else -> "runs here with the background at ${pct(s)} % and $fps fps"
            }
            return Choice(if (first) Verdict.OK else Verdict.LOWER, s, fps, m, slow, poor, why, tries.sortedByDescending { it.first })
        }
        // Time to spare at the first size: a larger background while the rate asked for is kept. Two
        // sizes measured say what a larger one would cost (the part of a frame that grows with the
        // picture, and the part that does not), so one that cannot fit is not drawn at all.
        fun larger(m0: Double): Choice {
            var best = base to m0
            var before: Pair<Float, Double>? = null
            for (s in larger) {
                val b = before
                if (b != null) {
                    val perArea = maxOf(0.0, (best.second - b.second) / (best.first * best.first - b.first * b.first))
                    if (best.second + perArea * (s * s - best.first * best.first) > budget(want) * 1.08) break
                }
                // Not through mean(): a frame too long at a larger size only means "not larger".
                var m = measure(s) ?: break
                // A little over: looked at once more, and the lower reading counts. The wall's own work shares
                // the GPU, and now and then a reading is a quarter high (p1, 2026-12-06: the same mood at 70 %
                // read 30.8, 30.8 and 38.3 ms): without this a mood would be given a softer picture by chance.
                if (m > budget(want) && m <= budget(want) * AGAIN) m = minOf(m, measure(s) ?: m)
                tries += s to m
                if (m > budget(want)) break
                before = best; best = s to m
            }
            return at(best.first, want, best.second)
        }
        // 1. A background that is still sharp, at the best rate it reaches: a smaller one before a slower one.
        val sharp = scales.filter { !hasBackground || it > POOR_SCALE }
        val soft = scales - sharp.toSet()
        val wanted = rates(want)
        for (fps in wanted) for (s in sharp) {
            val m = mean(s) ?: return refuseRunaway(s, tries)
            if (m <= budget(fps)) return if (s == base && fps == want && larger.isNotEmpty()) larger(m) else at(s, fps, m)
        }
        // 2. A soft background rather than a slow picture.
        for (fps in wanted) for (s in soft) {
            val m = mean(s) ?: return refuseRunaway(s, tries)
            if (m <= budget(fps)) return at(s, fps, m)
        }
        // 3. Under the floor: it still plays, and is told to be simplified.
        val last = scales.last()
        val m = mean(last) ?: return refuseRunaway(last, tries)
        for (fps in listOf(15, 10).filter { it < floor }) if (m <= budget(fps)) return at(last, fps, m)
        return Choice(Verdict.REFUSE, last, 10, m, slow = true, poor = hasBackground && last <= POOR_SCALE,
            "too slow here: ${"%.0f".format(m)} ms a frame even at the lowest quality (10 fps needs under ${budget(10).toInt()} ms)", tries)
    }

    private fun refuseRunaway(s: Float, tries: List<Pair<Float, Double>>) = Choice(Verdict.REFUSE, s, 0, RUNAWAY_MS, slow = true, poor = false,
        "one frame took over ${RUNAWAY_MS.toInt()} ms on this GPU (stopped to protect it)", tries)

    /**
     * A small frame first (P4): the cost of a full frame guessed from one drawn at [share] of the
     * panel's area, so a runaway shader is caught by a frame that takes a fraction of a second
     * and not by one that stalls the GPU for many. True when the full frame would be a runaway:
     * the guess is far over [RUNAWAY_MS] ([margin] times: a small frame has fixed costs, sprites and
     * passes that do not shrink with it, so a guess a little over is not believed).
     */
    fun runawayGuess(smallMs: Double, share: Double, margin: Double = 2.5): Boolean = smallMs / share > RUNAWAY_MS * margin

    /**
     * A frame's cost in two parts, told apart by two small frames ([smallMs] at [smallShare] of
     * the panel's area, [midMs] at [midShare]): [pictureMs] grows with the picture (the work for
     * each pixel), [fixedMs] is there at any size (the work for each sprite, the passes).
     *
     * One small frame alone cannot tell them apart, and [runawayGuess] reads all of it as pixels:
     * a mood whose sprites cost 48 ms whatever the size was guessed at 3 s a frame and at 0.8 s,
     * and refused as a runaway without ever being measured, so nothing its author changed showed
     * (seen on p1, 2026-12-05: 48 ms at 1/64 and 50 ms at 1/16, five times; the full frame was
     * about 90 ms). The two together say which part is which.
     */
    class Parts(val fixedMs: Double, val pictureMs: Double) {
        /** The guess for a full frame. */
        val fullMs get() = fixedMs + pictureMs
    }

    fun parts(smallMs: Double, smallShare: Double, midMs: Double, midShare: Double): Parts {
        if (midShare <= smallShare) return Parts(0.0, midMs / midShare)
        val perPicture = maxOf(0.0, (midMs - smallMs) / (midShare - smallShare))
        return Parts(maxOf(0.0, minOf(smallMs, midMs) - perPicture * smallShare), perPicture)
    }

    fun fullGuess(smallMs: Double, smallShare: Double, midMs: Double, midShare: Double): Double = parts(smallMs, smallShare, midMs, midShare).fullMs

    /** True when two small frames say a full one would be a runaway ([fullGuess] far over [RUNAWAY_MS]). */
    fun runawayGuess(smallMs: Double, smallShare: Double, midMs: Double, midShare: Double, margin: Double = 2.5): Boolean =
        fullGuess(smallMs, smallShare, midMs, midShare) > RUNAWAY_MS * margin

    /** What a bench stopped by its small frames says: the numbers, so a change to the mood shows in the next one. */
    fun runawayWhy(smallMs: Double, midMs: Double, fullMs: Double): String =
        "stopped before a full frame to protect this GPU: ${"%.0f".format(smallMs)} ms for 1/64 of the picture and ${"%.0f".format(midMs)} ms for 1/16, " +
            "so a full one would take about ${"%.0f".format(fullMs)} ms (the limit is ${RUNAWAY_MS.toInt()}). The cost grows with the picture: " +
            "it is the background's work for each pixel (loops, noise, raymarching steps)"

    /**
     * Which part of a mood that does not fit is the heavy one, from what was measured: so its
     * author changes that part and not another (seen on p1, 2026-12-05: told only "refuse,
     * 74 ms", a model thinned the background's noise four times while the sprites were the cost).
     * [tries]: the mean frame time at each background size, largest first; [fixedMs]: the part of
     * a frame that was there at any size of picture ([parts]; 0 when not looked at). Null when
     * the numbers do not say.
     */
    fun where(tries: List<Pair<Float, Double>>, fixedMs: Double = 0.0): String? {
        val first = tries.firstOrNull() ?: return null
        val last = tries.last()
        fun pct(s: Float) = (s * 100).toInt()
        fun ms(v: Double) = "%.0f".format(v)
        return when {
            fixedMs >= 8.0 && fixedMs >= last.second * 0.4 ->
                "About ${ms(fixedMs)} ms of each frame is there at any size of picture: that is the work done for each sprite, not for each pixel. " +
                    "Fewer sprites, or less work where a sprite's place is computed (no loops or noise there)"
            tries.size >= 2 && last.second > first.second * 0.75 ->
                "The background's size hardly changes it (${ms(first.second)} ms with the background at ${pct(first.first)} %, ${ms(last.second)} ms at ${pct(last.first)} %), " +
                    "so the background is not the cost: it is what is drawn over it at full size, the sprites. Fewer of them, or smaller: " +
                    "each sprite costs its pixels, and large soft glows drawn over each other cost the most"
            tries.size >= 2 && last.second < first.second * 0.5 ->
                "Most of it is the background's work for each pixel (${ms(first.second)} ms with the background at ${pct(first.first)} %, ${ms(last.second)} ms at ${pct(last.first)} %): " +
                    "fewer loop steps and noise calls there"
            else -> null
        }
    }
}
