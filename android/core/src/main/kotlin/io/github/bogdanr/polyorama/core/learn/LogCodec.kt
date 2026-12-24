package io.github.bogdanr.polyorama.core.learn

/**
 * The answer log (plan §6): one append-only file per writer (unit + install epoch) and month, the
 * source of truth every summary is rebuilt from ([Replay]). One record per line, tab-separated: a type
 * letter, the writer's sequence number, wall-clock ms, the child, then:
 *
 * - `A … skill item given ok rtMs deadlineMs attempt input`: an answer ([Answer]);
 * - `S … source`: a session started (`wall`, `web`; Tastez: `typing-wall`, `typing-web`);
 * - `E … activeMs rounds`: a session ended;
 * - `R … skill points steps done`: a round ended (done = 0: left before its end);
 * - `P … cm`: a confirmed height;
 * - `U … kind value`: a quiet UX signal (plan §1.5: `first_move` ms, `fix`, `switch`, `abandon`);
 * - `T … game text targetMs chars slips ms points units keys ghost`: a Tastez run ([Typed], plan typing-v1).
 *   keys = `<hex code point>:<hits>:<misses>:<ms>:<timed>` joined by `,`; ghost = base-36 ms steps joined by `.`.
 *
 * Unknown types and broken lines decode to null and are skipped, so an older wall reads a newer log.
 * Fields never hold tabs or line breaks ([clean]).
 */
sealed class Rec {
    abstract val seq: Long
    abstract val tMs: Long
    abstract val child: String

    data class Ans(override val seq: Long, val a: Answer) : Rec() {
        override val tMs get() = a.tMs
        override val child get() = a.child
    }

    data class Start(override val seq: Long, override val tMs: Long, override val child: String, val source: String) : Rec() {
        /** A Tastez session: its minutes are not the lessons' ([Progress.Day.lessonMs]). */
        val typing get() = source.startsWith("$TYPING-")

        companion object {
            /** Tastez's sessions start with it, and its rounds have it as their skill. */
            const val TYPING = "typing"
        }
    }

    data class End(override val seq: Long, override val tMs: Long, override val child: String, val activeMs: Long, val rounds: Int) : Rec()

    data class RoundEnd(
        override val seq: Long, override val tMs: Long, override val child: String,
        val skill: String, val points: Int, val steps: Int, val done: Boolean,
    ) : Rec()

    data class Height(override val seq: Long, override val tMs: Long, override val child: String, val cm: Int) : Rec()

    data class Signal(override val seq: Long, override val tMs: Long, override val child: String, val kind: String, val value: Long) : Rec()

    /** A Tastez run (plan typing-v1). */
    data class Typed(override val seq: Long, val t: io.github.bogdanr.polyorama.core.learn.typing.Typed) : Rec() {
        override val tMs get() = t.tMs
        override val child get() = t.child
    }
}

object LogCodec {
    fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun encode(r: Rec): String {
        val head = listOf(r.seq.toString(), r.tMs.toString(), clean(r.child))
        val (type, rest) = when (r) {
            is Rec.Ans -> "A" to with(r.a) {
                listOf(clean(skill), clean(item), clean(given), if (ok) "1" else "0", "$rtMs", "$deadlineMs", "${attempt.code}", "${input.code}")
            }
            is Rec.Start -> "S" to listOf(clean(r.source))
            is Rec.End -> "E" to listOf("${r.activeMs}", "${r.rounds}")
            is Rec.RoundEnd -> "R" to listOf(clean(r.skill), "${r.points}", "${r.steps}", if (r.done) "1" else "0")
            is Rec.Height -> "P" to listOf("${r.cm}")
            is Rec.Signal -> "U" to listOf(clean(r.kind), "${r.value}")
            is Rec.Typed -> "T" to with(r.t) {
                listOf(game.id, clean(text), "$targetMs", "$chars", "$slips", "$ms", "$points", "$units",
                    keys.entries.sortedBy { it.key }.joinToString(",") { (c, s) -> "${c.code.toString(16)}:${s.hits}:${s.misses}:${s.ms}:${s.timed}" },
                    ghostCode(ghost))
            }
        }
        return (listOf(type) + head + rest).joinToString("\t")
    }

    fun decode(line: String): Rec? {
        if (line.isEmpty() || line[0] == '#') return null
        val f = line.split('\t')
        if (f.size < 4) return null
        val seq = f[1].toLongOrNull() ?: return null
        val t = f[2].toLongOrNull() ?: return null
        val child = f[3]
        if (child.isEmpty()) return null
        return when (f[0]) {
            "A" -> {
                if (f.size < 12) return null
                Rec.Ans(seq, Answer(
                    tMs = t, child = child, skill = f[4], item = f[5], given = f[6], ok = f[7] == "1",
                    rtMs = f[8].toLongOrNull() ?: return null, deadlineMs = f[9].toLongOrNull() ?: return null,
                    attempt = f[10].singleOrNull()?.let(Attempt::of) ?: return null,
                    input = f[11].singleOrNull()?.let(Input::of) ?: return null,
                ))
            }
            "S" -> if (f.size < 5) null else Rec.Start(seq, t, child, f[4])
            "E" -> if (f.size < 6) null else Rec.End(seq, t, child, f[4].toLongOrNull() ?: return null, f[5].toIntOrNull() ?: return null)
            "R" -> if (f.size < 8) null else Rec.RoundEnd(
                seq, t, child, f[4], f[5].toIntOrNull() ?: return null, f[6].toIntOrNull() ?: return null, f[7] == "1",
            )
            "P" -> if (f.size < 5) null else Rec.Height(seq, t, child, f[4].toIntOrNull() ?: return null)
            "U" -> if (f.size < 6) null else Rec.Signal(seq, t, child, f[4], f[5].toLongOrNull() ?: return null)
            "T" -> typed(seq, t, child, f)
            else -> null
        }
    }

    private fun typed(seq: Long, t: Long, child: String, f: List<String>): Rec? {
        if (f.size < 14) return null
        val game = io.github.bogdanr.polyorama.core.learn.typing.Game.of(f[4]) ?: return null
        val keys = HashMap<Char, io.github.bogdanr.polyorama.core.learn.typing.KeySum>()
        if (f[12].isNotEmpty()) for (k in f[12].split(',')) {
            val p = k.split(':')
            if (p.size != 5) return null
            val c = p[0].toIntOrNull(16)?.takeIf { it in 1..0xFFFF }?.toChar() ?: return null
            keys[c] = io.github.bogdanr.polyorama.core.learn.typing.KeySum(
                p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null,
                p[3].toLongOrNull() ?: return null, p[4].toIntOrNull() ?: return null)
        }
        val ghost = ghostDecode(f[13]) ?: return null
        return Rec.Typed(seq, io.github.bogdanr.polyorama.core.learn.typing.Typed(
            t, child, game, f[5],
            targetMs = f[6].toLongOrNull() ?: return null, chars = f[7].toIntOrNull() ?: return null,
            slips = f[8].toIntOrNull() ?: return null, ms = f[9].toLongOrNull() ?: return null,
            points = f[10].toIntOrNull() ?: return null, units = f[11].toIntOrNull() ?: return null,
            keys = keys, ghost = ghost,
        ))
    }

    /** A race's character times as base-36 steps from one to the next ("" = none). */
    fun ghostCode(g: LongArray): String {
        if (g.isEmpty()) return ""
        val sb = StringBuilder()
        var prev = 0L
        for ((i, v) in g.withIndex()) {
            if (i > 0) sb.append('.')
            sb.append((v - prev).coerceAtLeast(0).toString(36))
            prev = v
        }
        return sb.toString()
    }

    fun ghostDecode(s: String): LongArray? {
        if (s.isEmpty()) return LongArray(0)
        val parts = s.split('.')
        val out = LongArray(parts.size)
        var acc = 0L
        for ((i, p) in parts.withIndex()) { acc += p.toLongOrNull(36) ?: return null; out[i] = acc }
        return out
    }
}
