package io.github.bogdanr.polyorama.core.learn


/**
 * A child's lesson answers sent to the makers, so wrong or unclear questions can be found: only for a child whose parent
 * turned it on, under a random code. What goes: the grade, the programme, the app's version, and each answer. Never: the
 * name, a height, the projector, or anything from Tastez.
 *
 * Every projector holds the whole house's answers but sends only its own ([LearnLog]'s writer), so each goes once. The
 * code is also the key to delete them: only the home knows it.
 */
object Share {
    const val PAGE = 200
    private val CODE = Regex("[0-9a-f]{32}")
    fun isCode(s: String) = CODE.matches(s)

    /** Which projector sent a line, without telling which projector it is: the same word for the same code and [writer]. */
    fun source(code: String, writer: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest("$code/$writer".toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    /** This projector's answers by [child] with a sequence above [after], at most [PAGE]; [upTo] = how far they reach. */
    class Batch(val answers: List<Rec.Ans>, val upTo: Long)

    fun batch(child: String, after: Long, records: Sequence<Rec>): Batch {
        val out = ArrayList<Rec.Ans>()
        for (r in records) if (r is Rec.Ans && r.child == child && r.seq > after) { out += r; if (out.size == PAGE) break }
        return Batch(out, out.lastOrNull()?.seq ?: after)
    }

    fun body(c: Child, writer: String, version: String, b: Batch): String = buildString {
        append("{\"v\":1,\"code\":\"").append(c.share).append("\",\"source\":\"").append(source(c.share, writer))
        append("\",\"grade\":").append(c.grade).append(",\"program\":\"").append(c.program.id).append("\",\"version\":\"").append(text(version)).append("\",\"answers\":[")
        b.answers.forEachIndexed { i, r ->
            if (i > 0) append(',')
            val a = r.a
            append("[${r.seq},${a.tMs / 1000},\"${text(a.skill)}\",\"${text(a.item)}\",\"${text(a.given)}\",${if (a.ok) 1 else 0},${a.rtMs},\"${a.attempt.code}${a.input.code}\"]")
        }
        append("]}")
    }

    private fun text(s: String): String = buildString {
        for (c in s.take(80)) when { c == '"' || c == '\\' -> append('\\').append(c); c < ' ' -> append(' '); else -> append(c) }
    }
}
