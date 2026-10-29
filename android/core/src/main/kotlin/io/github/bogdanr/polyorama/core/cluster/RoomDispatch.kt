package io.github.bogdanr.polyorama.core.cluster

/** Shared playback executes once per selected room, while physical actions still fan out. */
object RoomDispatch {
    fun leads(members: List<Member>, self: String, only: Set<String>? = null, online: (String) -> Boolean = { true }): List<Member> =
        members.filter { only == null || it.unitId in only }.groupBy { it.room }.values.map { group ->
            group.minWithOrNull(compareBy<Member>({ if (it.unitId == self) 0 else if (online(it.unitId)) 1 else 2 }, { it.wall }, { it.unitId }))!!
        }
}
