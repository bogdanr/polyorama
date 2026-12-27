package io.github.bogdanr.polyorama.remote

import org.json.JSONObject

/** One projector of the home; [base] is how the phone reaches it (`http://ip:port`), empty = no address known. */
data class HomeWall(val unit: String, val wall: Int, val room: String, val base: String, val online: Boolean)

data class HomeRoom(val id: String, val name: String, val walls: List<HomeWall>) {
    val online get() = walls.any { it.online }
    /** Where to ask for this room, the walls that are on first. */
    val bases get() = walls.sortedWith(compareBy({ !it.online }, { it.wall })).map { it.base }.filter { it.isNotEmpty() }
}

/**
 * The home as one wall tells it (`GET /api/info`): its rooms and who is in them. Any wall knows them all,
 * and a phone's token is good on every one, so changing the room only changes which walls are asked.
 */
data class Home(val cluster: String, val selfRoom: String, val rooms: List<HomeRoom>) {
    fun room(id: String) = rooms.firstOrNull { it.id == id }

    companion object {
        /** Null for a wall from before rooms. Rooms without projectors are left out: there is nothing to drive. */
        fun parse(info: JSONObject, at: (addr: String) -> String?): Home? {
            val cluster = info.str("cluster_id")
            val self = info.str("room")
            val rooms = info.optJSONArray("rooms") ?: return null
            val members = info.optJSONArray("members") ?: return null
            if (cluster.isEmpty() || self.isEmpty()) return null
            val walls = (0 until members.length()).mapNotNull { members.optJSONObject(it) }.map {
                HomeWall(it.str("unit_id"), it.num("wall"), it.str("room"), at(it.str("addr")).orEmpty(), it.optBoolean("online", true))
            }
            return Home(cluster, self, (0 until rooms.length()).mapNotNull { rooms.optJSONObject(it) }
                .map { r -> HomeRoom(r.str("id"), r.str("name", r.str("id")), walls.filter { it.room == r.str("id") }.sortedBy { it.wall }) }
                .filter { it.walls.isNotEmpty() })
        }
    }
}
