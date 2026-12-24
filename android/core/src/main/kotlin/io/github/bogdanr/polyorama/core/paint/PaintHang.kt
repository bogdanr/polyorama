package io.github.bogdanr.polyorama.core.paint

import io.github.bogdanr.polyorama.core.mood.MiniJson

/**
 * What hangs in the home's one collection of light paintings (PG3): each wall that paints puts its
 * own works in and leaves those of the other walls as they are.
 */
object PaintHang {
    const val HOST = "polyorama.paint"

    fun url(unit: String, name: String) = "http://$HOST/$unit/$name"

    /** The unit and file of a work's address, or null for any other address. */
    fun parts(url: String): Pair<String, String>? {
        val rest = url.removePrefix("http://$HOST/")
        if (rest == url || '/' !in rest) return null
        return rest.substringBefore('/') to rest.substringAfter('/')
    }

    /**
     * [mine] (the works of [unit], as they are now) with the works of the other walls in
     * [collection] (the collection's file as it hangs, or null), newest first, at most [max].
     * A wall that is no longer in the home ([member] false) takes its works with it.
     */
    fun works(collection: String?, unit: String, mine: List<Map<*, *>>, max: Int, member: (String) -> Boolean): List<Map<*, *>> {
        val hung = try { collection?.let { MiniJson.obj(it)["items"] as? List<*> } } catch (e: MiniJson.Error) { null }
        val others = hung.orEmpty().filterIsInstance<Map<*, *>>().filter { w ->
            val by = (w["url"] as? String)?.let(::parts)?.first
            by != null && by != unit && member(by)
        }
        return (mine + others).sortedByDescending { parts(it["url"] as String)!!.second }.take(max)
    }
}
