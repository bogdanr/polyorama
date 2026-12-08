package io.github.bogdanr.polyorama.core.room

/**
 * Which scenes have a picture for the ceiling and the floor (ceiling-floor plan v1, CF3). A
 * projector aimed at the ceiling or the floor shows a scene only where the scene has something
 * that belongs there: the Sun and the Moon in the sky overhead, the Jungle's canopy above and its
 * ground cover below, the time machine's tunnel all round and each age's sky and ground, Prism's
 * swarm flying all round the room, the Snow Globe's night sky with the snow coming down and the snow underfoot. Every other scene leaves that surface dark, and the lamp goes off (CF4):
 * frames hung on the floor or a wall view repeated overhead look wrong and break the room.
 *
 * Walls show every scene. A new scene that draws a ceiling or floor version is added here.
 */
object SurfaceScenes {
    private val CEILING = setOf("sun", "moon", "jungle", "timemachine", "snowglobe")
    private val FLOOR = setOf("jungle", "timemachine", "snowglobe")

    /**
     * True when scene [sceneId] with settings [params] has a picture for a projector aimed at
     * [kind]. The Jungle's Forest by day is a panorama of the horizon: nothing above or below.
     */
    fun shows(sceneId: String, kind: Kind, params: List<Int> = emptyList()): Boolean = when (kind) {
        Kind.WALL -> true
        Kind.CEILING -> (sceneId in CEILING && !forestDay(sceneId, params)) || swarm(sceneId, params)
        Kind.FLOOR -> (sceneId in FLOOR && !forestDay(sceneId, params)) || swarm(sceneId, params)
    }

    /** Prism with `shape` = swarm: one swarm round the whole room; its other shapes belong to a wall. */
    private fun swarm(sceneId: String, params: List<Int>): Boolean {
        if (sceneId != "prism") return false
        val def = io.github.bogdanr.polyorama.core.scene.Scenes.PRISM
        return def.option(def.normalize(params), "shape") == "swarm"
    }

    private fun forestDay(sceneId: String, params: List<Int>) =
        sceneId == "jungle" && io.github.bogdanr.polyorama.core.flora.FloraMix.stand(params.getOrElse(0) { 0 }).day
}
