package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.exam.Program
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The release gate (plan learn-v1 §1.5; learn-v2): the children are learners, never testers. Every
 * content set ([Pack]) is in preview until the owner has tried it on the wall with the adult preview
 * profile ([Child.preview]) and released it from the parent page. Children see released packs only.
 */
enum class Release(val id: String) {
    PREVIEW("preview"), RELEASED("released");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** What can be released one by one. Maths (L0) passed its acceptance and was released first. The others were tried on
 * the owner's walls and are released too, so a new home has all its lessons (2026-12-24); a new pack starts in [Release.PREVIEW]. */
enum class Pack(val id: String, val default: Release, val changeable: Boolean = true) {
    MATH("math", Release.RELEASED, changeable = false),
    /** The wall speaks (fono): instructions, "Uite cum", the end of a round. */
    VOICE("voice", Release.RELEASED),
    /** Reading for the young reader: Citesc and Silabe magnet. */
    READ("read", Release.RELEASED),
    /** Word problems (Masa): metoda figurativă, mersul invers. */
    PROBLEMS("problems", Release.RELEASED),
    /** Tastez (plan typing-v1): touch typing on a keyboard; its menu card shows while released. */
    TYPING("typing", Release.RELEASED),
    /** Tabla înmulțirii ([TableSkill], 2026-12-12): its own line on the parent page; released as it came out. */
    TABLE("table", Release.RELEASED),
    /** The national exam's maths: only for a child given its programme. The owner tried it and opened it to all, 2026-12-28. */
    EXAM("exam", Release.RELEASED);

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** The states of the packs, as kept in the cluster key [KEY] (`voice=released&read=preview`). */
class Releases(private val states: Map<Pack, Release> = emptyMap()) {
    fun state(p: Pack): Release = if (p.changeable) states[p] ?: p.default else p.default

    /**
     * Does [child] see [p]? The adult preview profile sees everything; nobody (no child yet) sees only what is released.
     * A child who learns for an exam sees its lessons instead of the general ones (the voice and typing stay).
     */
    fun sees(child: Child?, p: Pack): Boolean {
        fun open(p: Pack) = state(p) == Release.RELEASED || child?.preview == true
        val exam = child != null && child.program != Program.GENERAL && open(Pack.EXAM)
        return open(p) && when (p) {
            Pack.EXAM -> exam
            Pack.VOICE, Pack.TYPING -> true
            else -> !exam
        }
    }

    fun with(p: Pack, r: Release): Releases = Releases(states + (p to r))

    fun encode(): String = Pack.entries.filter { it.changeable }
        .joinToString("&") { "${it.id}=${URLEncoder.encode(state(it).id, "UTF-8")}" }

    companion object {
        const val KEY = "learn.release"

        fun decode(s: String?): Releases = Releases(
            s.orEmpty().split('&').mapNotNull { kv ->
                val p = Pack.of(kv.substringBefore('=')) ?: return@mapNotNull null
                val r = Release.of(runCatching { URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8") }.getOrNull()) ?: return@mapNotNull null
                p to r
            }.toMap(),
        )
    }
}
