package io.github.bogdanr.polyorama.agent

/**
 * Minimal JSON writer shared by the API and the event stream: no dependency for small objects.
 * Doubles that are NaN/infinite become null (JSON has neither).
 */
object Json {
    class Obj(val pairs: List<Pair<String, Any?>>) {
        operator fun get(key: String): Any? = pairs.lastOrNull { it.first == key }?.second
        operator fun plus(o: Obj) = Obj(pairs + o.pairs)
    }

    /** Already-encoded JSON (a member's cached event), written as-is. */
    class Raw(val text: String)

    fun obj(vararg pairs: Pair<String, Any?>) = Obj(pairs.toList())
    fun obj(pairs: List<Pair<String, Any?>>) = Obj(pairs)

    /** One object, newline-terminated (an HTTP body). */
    fun of(vararg pairs: Pair<String, Any?>) = write(Obj(pairs.toList())) + "\n"

    fun write(v: Any?): String = when (v) {
        null -> "null"
        is Obj -> v.pairs.joinToString(",", "{", "}") { (k, x) -> "${quote(k)}:${write(x)}" }
        is Raw -> v.text
        is Double -> if (v.isNaN() || v.isInfinite()) "null" else v.toString()
        is Float -> write(v.toDouble())
        is Boolean, is Int, is Long -> v.toString()
        is List<*> -> v.joinToString(",", "[", "]") { write(it) }
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { (k, x) -> "${quote(k.toString())}:${write(x)}" }
        else -> quote(v.toString())
    }

    fun quote(s: String) = buildString {
        append('"')
        for (ch in s) when (ch) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (ch < ' ') append(String.format("\\u%04x", ch.code)) else append(ch)
        }
        append('"')
    }

    /** One decimal, NaN -> null. */
    fun round1(v: Double): Double? = if (v.isNaN()) null else Math.round(v * 10) / 10.0
}
