package io.github.bogdanr.polyorama.core.learn

import kotlin.math.max
import kotlin.math.min

/**
 * The figure of a word problem (learn-v2 LW), as marks in design px on the 1280×720 wall: the bar model
 * of metoda figurativă (Ng & Lee 2009: "the model method"), or the chain of mersul invers. It grows with
 * the steps the child has solved ([of]'s `done`), so each answer shows on the drawing:
 *
 * - sum and difference: the two bars (the larger one's extra part apart), the sum's brace, the
 *   difference's brace; step 1 takes the extra part out (faint) and lights the two equal parts, step 2
 *   writes a part in each, step 3 gives the larger its number;
 * - sum and ratio / difference and ratio: one part for the smaller, `ratio` parts for the larger, the
 *   sum's brace (or the difference's under the extra parts); step 1 counts the parts, step 2 writes one
 *   in each, step 3 the larger's number;
 * - mersul invers: start → op → … → result in boxes; each step undoes the last operation (an arrow
 *   back, its inverse under it) and fills a box.
 *
 * Pure geometry, tested on the host ([FigureTest]-style checks in LearnTest): inside [LEFT]..[RIGHT] ×
 * [TOP]..[BOTTOM], text never under [SMALL] (Design.BODY is 28), lines drawn by the wall at Design.STROKE.
 * Mirrors Design values (core can't see Design): [TEXT] = Design.LABEL.
 */
object Figure {
    const val LEFT = 140f
    const val RIGHT = 1140f
    const val TOP = 262f
    const val BOTTOM = 494f
    const val TEXT = 36f
    const val SMALL = 30f

    enum class Ink { TEXT, DIM, FAINT, ACCENT }
    enum class Align { LEFT, CENTER }

    sealed class Mark {
        /** A part of a bar, or a box: an outlined rounded rectangle. */
        data class Bar(val l: Float, val t: Float, val r: Float, val b: Float, val ink: Ink) : Mark()
        /** A straight line: a brace's side, an arrow's shaft or head. */
        data class Rule(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val ink: Ink) : Mark()
        /** A solid's hidden edge. */
        data class Dash(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val ink: Ink) : Mark()
        /** Part of a circle, degrees clockwise from the right (360 = whole). */
        data class Arc(val cx: Float, val cy: Float, val r: Float, val from: Float, val sweep: Float, val ink: Ink) : Mark()
        /** Text with its baseline at [y]. */
        data class Label(val x: Float, val y: Float, val text: String, val size: Float, val ink: Ink, val align: Align = Align.CENTER) : Mark()
    }

    private const val NAME_X = LEFT
    private const val X0 = 300f
    /** The longest bar. */
    private const val L = 540f
    private const val ROW_H = 52f
    private val ROW_Y = floatArrayOf(312f, 404f)
    /** The sum's brace, right of the bars and their numbers. */
    private const val BRACE_X = 990f
    private const val TICK = 14f

    fun of(p: Problem, done: Int): List<Mark> = when (p.kind) {
        ProblemSkill.SUM_DIFF -> sumDiff(p, done)
        ProblemSkill.SUM_RATIO, ProblemSkill.DIFF_RATIO -> ratio(p, done)
        ProblemSkill.BACKWARDS -> chain(p, done)
    }

    private fun top(row: Int) = ROW_Y[row] - ROW_H / 2
    private fun bottom(row: Int) = ROW_Y[row] + ROW_H / 2
    private fun base(row: Int) = ROW_Y[row] + TEXT / 3

    private fun names(p: Problem, out: MutableList<Mark>) {
        for (row in 0..1) out += Mark.Label(NAME_X, base(row), p.names[row], TEXT, Ink.TEXT, Align.LEFT)
    }

    /** A row's number right of its bar: "?" until known, then "= 18" in the child's colour. */
    private fun rowEnd(out: MutableList<Mark>, row: Int, end: Float, value: Int, known: Boolean) {
        out += Mark.Label(end + 18f, base(row), if (known) "= $value" else "?", TEXT, if (known) Ink.ACCENT else Ink.DIM, Align.LEFT)
    }

    /** The sum's brace across both rows, the sum beside it, and [under] a line below (step 1's count). */
    private fun sumBrace(out: MutableList<Mark>, sum: Int, under: String?) {
        val t = top(0); val b = bottom(1); val mid = (t + b) / 2
        out += Mark.Rule(BRACE_X, t, BRACE_X, b, Ink.DIM)
        out += Mark.Rule(BRACE_X - TICK, t, BRACE_X, t, Ink.DIM)
        out += Mark.Rule(BRACE_X - TICK, b, BRACE_X, b, Ink.DIM)
        out += Mark.Rule(BRACE_X, mid, BRACE_X + TICK, mid, Ink.DIM)
        out += Mark.Label(BRACE_X + TICK + 12f, mid + TEXT / 3, "$sum", TEXT, Ink.TEXT, Align.LEFT)
        if (under != null) out += Mark.Label(BRACE_X + TICK + 12f, mid + TEXT / 3 + 44f, under, SMALL, Ink.ACCENT, Align.LEFT)
    }

    /** A brace under row 1 from [l] to [r] with [text] under it (the difference). */
    private fun diffBrace(out: MutableList<Mark>, l: Float, r: Float, text: String, ink: Ink) {
        val y = bottom(1) + 14f
        out += Mark.Rule(l + 4f, y, r - 4f, y, Ink.DIM)
        out += Mark.Rule(l + 4f, y - 10f, l + 4f, y, Ink.DIM)
        out += Mark.Rule(r - 4f, y - 10f, r - 4f, y, Ink.DIM)
        out += Mark.Label((l + r) / 2, y + SMALL + 6f, text, SMALL, ink)
    }

    private fun sumDiff(p: Problem, done: Int): List<Mark> {
        val out = ArrayList<Mark>()
        names(p, out)
        // Proportional, but each part wide enough to read: the extra part at least 64 px, the base 110.
        var dPx = max(64f, L * p.diff / p.big)
        var aPx = L - dPx
        if (aPx < 110f) { aPx = 110f; dPx = L - aPx }
        val split = X0 + aPx
        val parts = if (done >= 1) Ink.ACCENT else Ink.TEXT
        out += Mark.Bar(X0, top(0), split, bottom(0), parts)
        out += Mark.Bar(X0, top(1), split, bottom(1), parts)
        out += Mark.Bar(split, top(1), X0 + L, bottom(1), if (done >= 1) Ink.FAINT else Ink.TEXT)
        diffBrace(out, split, X0 + L, "${p.diff}", Ink.DIM)
        if (done >= 2) for (row in 0..1) out += Mark.Label((X0 + split) / 2, base(row), "${p.small}", TEXT, Ink.TEXT)
        rowEnd(out, 0, split, p.small, done >= 2)
        rowEnd(out, 1, X0 + L, p.big, done >= 3)
        sumBrace(out, p.sum, if (done >= 1) "${p.sum - p.diff}" else null)
        return out
    }

    private fun ratio(p: Problem, done: Int): List<Mark> {
        val out = ArrayList<Mark>()
        names(p, out)
        val k = p.ratio
        val u = min(L / k, 150f)
        val diffOnly = p.kind == ProblemSkill.DIFF_RATIO
        // Step 1 lights what it counts: every part (sum), or the larger's extra parts (difference).
        out += Mark.Bar(X0, top(0), X0 + u, bottom(0), if (done >= 1 && !diffOnly) Ink.ACCENT else Ink.TEXT)
        for (i in 0 until k) {
            val lit = done >= 1 && (!diffOnly || i >= 1)
            out += Mark.Bar(X0 + i * u, top(1), X0 + (i + 1) * u, bottom(1), if (lit) Ink.ACCENT else Ink.TEXT)
        }
        if (done >= 2) {
            out += Mark.Label(X0 + u / 2, base(0), "${p.small}", if (u >= 84f) TEXT else SMALL, Ink.TEXT)
            for (i in 0 until k) out += Mark.Label(X0 + (i + 0.5f) * u, base(1), "${p.small}", if (u >= 84f) TEXT else SMALL, Ink.TEXT)
        }
        rowEnd(out, 0, X0 + u, p.small, done >= 2)
        rowEnd(out, 1, X0 + k * u, p.big, done >= 3)
        // "18 = 3 părți" (never "18: 3", which reads as a division at school).
        if (diffOnly) diffBrace(out, X0 + u, X0 + k * u, if (done >= 1) "${p.diff} = ${k - 1} ${if (k - 1 == 1) "parte" else "părți"}" else "${p.diff}", if (done >= 1) Ink.ACCENT else Ink.DIM)
        else sumBrace(out, p.sum, if (done >= 1) "${k + 1} părți" else null)
        return out
    }

    private const val BOX_W = 150f
    private const val BOX_H = 84f
    private val BOX_X = floatArrayOf(300f, 640f, 980f)
    private const val BOX_Y = 352f

    private fun chain(p: Problem, done: Int): List<Mark> {
        val out = ArrayList<Mark>()
        val n = p.chain.size
        // Boxes: the start ("?" until found), what came between, the result.
        for (i in 0 until n) {
            val known = i == n - 1 || i >= n - 1 - done
            val x = BOX_X[i]
            out += Mark.Bar(x - BOX_W / 2, BOX_Y - BOX_H / 2, x + BOX_W / 2, BOX_Y + BOX_H / 2, if (known && i < n - 1) Ink.ACCENT else Ink.TEXT)
            val text = when {
                i == n - 1 -> "${p.chain[i]}"
                known -> "${p.chain[i]}"
                i == 0 -> "?"
                else -> ""
            }
            if (text.isNotEmpty()) out += Mark.Label(x, BOX_Y + TEXT / 3, text, TEXT, if (i == n - 1) Ink.TEXT else if (known) Ink.ACCENT else Ink.DIM)
        }
        // Forward: an arrow with its operation above it.
        for (i in 0 until n - 1) {
            val x0 = BOX_X[i] + BOX_W / 2 + 12f
            val x1 = BOX_X[i + 1] - BOX_W / 2 - 12f
            val y = BOX_Y - 18f
            out += Mark.Rule(x0, y, x1, y, Ink.DIM)
            out += Mark.Rule(x1 - 12f, y - 9f, x1, y, Ink.DIM)
            out += Mark.Rule(x1 - 12f, y + 9f, x1, y, Ink.DIM)
            out += Mark.Label((x0 + x1) / 2, y - 18f, p.ops[i], TEXT, Ink.TEXT)
        }
        // Back: each solved step undoes the last operation still done, its inverse under the arrow.
        for (s in 0 until done.coerceAtMost(n - 1)) {
            val i = n - 2 - s
            val x0 = BOX_X[i + 1] - BOX_W / 2 - 12f
            val x1 = BOX_X[i] + BOX_W / 2 + 12f
            val y = BOX_Y + 22f
            out += Mark.Rule(x0, y, x1, y, Ink.ACCENT)
            out += Mark.Rule(x1 + 12f, y - 9f, x1, y, Ink.ACCENT)
            out += Mark.Rule(x1 + 12f, y + 9f, x1, y, Ink.ACCENT)
            out += Mark.Label((x0 + x1) / 2, y + 46f, p.undo[i], TEXT, Ink.ACCENT)
        }
        return out
    }
}
