package io.github.bogdanr.polyorama.core.room

/** A room-wide layout can be activated only when every current projector is accepted. */
object LayoutReadiness {
    fun detailed(room: Room, units: List<String>, poses: Map<String, Pose> = emptyMap(), keystone: (String) -> String? = { null }): Boolean {
        if (units.isEmpty() || room.spots.map { it.unitId }.toSet() != units.toSet()) return false
        val geometry = Geometry(Arrange.resolve(room, units, poses))
        return units.all { room.mapping.alignment(geometry, it, keystone(it)) == Alignment.FINE_TUNED }
    }
}
