package io.github.bogdanr.polyorama.core.sport

import io.github.bogdanr.polyorama.core.learn.Child
import io.github.bogdanr.polyorama.core.learn.Recogniser
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * An adult who trains (plan sport-v1; owner 2026-12-22: "diferite profiluri care să nu amestece exercițiile mele cu cele
 * ale copiilor"): the value of the cluster key `sport.adult.<id>`, so every wall knows them. A first name, a colour and
 * confirmed heights; no weight, no age. The children keep their Învățăm profile ([Child]) and never appear here.
 */
data class SportAdult(val id: String, val name: String, val accent: Int, val stature: List<Child.Sample> = emptyList()) {
    fun encode(): String = listOf(
        "name" to name, "accent" to "$accent",
        "h" to stature.takeLast(Child.MAX_STATURE).joinToString(",") { "${it.tMs / 1000}:${it.cm}" },
    ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    fun withStature(tMs: Long, cm: Int): SportAdult {
        val kept = stature.filter { it.tMs / DAY_MS != tMs / DAY_MS }
        return copy(stature = (kept + Child.Sample(tMs, cm)).sortedBy { it.tMs }.takeLast(Child.MAX_STATURE))
    }

    companion object {
        const val KEY = "sport.adult."
        private const val DAY_MS = 86_400_000L
        fun key(id: String) = KEY + id

        fun decode(id: String, text: String?): SportAdult? = try {
            val m = text.orEmpty().split('&').filter { it.contains('=') }
                .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val name = Child.cleanName(m["name"])
            if (!Child.validId(id) || name == null) null
            else SportAdult(id, name, (m["accent"]?.toIntOrNull() ?: 0).coerceIn(0, 5), m["h"].orEmpty().split(',').mapNotNull { s ->
                val t = s.substringBefore(':').toLongOrNull()
                val cm = s.substringAfter(':', "").toIntOrNull()
                if (t == null || cm == null || cm !in 60..230) null else Child.Sample(t * 1000, cm)
            }.sortedBy { it.tMs }.takeLast(Child.MAX_STATURE))
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/** Someone who can train: what each kind does and what is kept of it. */
sealed class Who {
    abstract val id: String
    abstract val name: String
    abstract val accent: Int
    /** Their height now, cm; null = not known yet. */
    abstract fun heightCm(nowMs: Long): Double?
    /** The muscle programme, sets to the max and the effort questions: adults only. */
    open val trains: Boolean get() = false
    /** Anything is written about them. */
    open val kept: Boolean get() = true

    data class Adult(val a: SportAdult) : Who() {
        override val id get() = a.id
        override val name get() = a.name
        override val accent get() = a.accent
        override val trains get() = true
        /** Grown up: the median of what was confirmed. */
        override fun heightCm(nowMs: Long) = a.stature.map { it.cm }.sorted().let { if (it.isEmpty()) null else it[it.size / 2].toDouble() }
    }

    data class Kid(val c: Child) : Who() {
        override val id get() = c.id
        override val name get() = c.name
        override val accent get() = c.accent
        override fun heightCm(nowMs: Long) = Recogniser.predict(c, nowMs)
    }

    /** Someone passing by: counted, never kept. */
    data class Guest(override val name: String, override val accent: Int = 5) : Who() {
        override val id get() = GUEST
        override val kept get() = false
        override fun heightCm(nowMs: Long): Double? = null
    }

    /** The wall's proposal: [best] (null = nobody fits) and whether it is sure enough to go on by itself. */
    class Guess(val best: Who?, val sure: Boolean)

    companion object {
        const val GUEST = "-"
        /** The reading's and the confirmed height's spread together, and how much nearer than anyone else, cm. */
        private val SIGMA = sqrt(Recogniser.SIGMA_CM * Recogniser.SIGMA_CM + Recogniser.SAMPLE_CM * Recogniser.SAMPLE_CM)

        /**
         * Who stands there by their height [cm]: sure only when it fits one person, is clearly nearer to them than to
         * anyone else, and everybody's height is known. It only ever proposes: the name and colour are shown and can
         * be changed.
         */
        fun guess(cm: Double, people: List<Who>, nowMs: Long): Guess {
            val h = people.mapNotNull { w -> w.heightCm(nowMs)?.let { w to abs(it - cm) } }.sortedBy { it.second }
            if (cm.isNaN() || h.isEmpty()) return Guess(null, false)
            val (best, d) = h[0]
            if (d > 3 * SIGMA) return Guess(null, false)
            val next = h.getOrNull(1)?.second ?: Double.POSITIVE_INFINITY
            return Guess(best, d <= 2 * SIGMA && next - d >= Recogniser.MARGIN_CM && h.size == people.count { it.kept })
        }

        /** Is a person of [cm] still the one who was chosen (someone lost and found again)? */
        fun same(cm: Double, chosenCm: Double) = abs(cm - chosenCm) <= Recogniser.MARGIN_CM
    }
}
