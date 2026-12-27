package io.github.bogdanr.polyorama.remote

import android.content.Context

/**
 * What the phone remembers between launches (plan S3.3): the wall it is paired with and its
 * `remote` token. The token is a secret, so it lives in the app's private prefs (not world
 * readable) and is dropped by "Forget room".
 */
class Store(ctx: Context) {
    private val p = ctx.getSharedPreferences("polyorama", Context.MODE_PRIVATE)

    var base: String
        get() = p.getString("base", "") ?: ""
        set(v) = p.edit().putString("base", v).apply()

    var token: String
        get() = p.getString("token", "") ?: ""
        set(v) = p.edit().putString("token", v).apply()

    /** The other walls of the room, the home and the room itself: a cold start goes on where the phone was. */
    private var others: List<String>
        get() = (p.getString("walls", "") ?: "").split(' ').filter { it.isNotEmpty() }
        set(v) = p.edit().putString("walls", v.joinToString(" ")).apply()
    private var cluster: String
        get() = p.getString("cluster", "") ?: ""
        set(v) = p.edit().putString("cluster", v).apply()
    private var roomId: String
        get() = p.getString("room_id", "") ?: ""
        set(v) = p.edit().putString("room_id", v).apply()

    /** Keeps where [Net] stands now. */
    fun saveScope() { base = Net.base; others = Net.alts; cluster = Net.cluster; roomId = Net.room }

    /** The wall's own name, for the header ("proiector1"). */
    var roomName: String
        get() = p.getString("room", "") ?: ""
        set(v) = p.edit().putString("room", v).apply()

    /** The last accent (the remote's wall), so a cold start opens in that colour, not cyan. */
    var accent: Int
        get() = p.getInt("accent", 0)
        set(v) = p.edit().putInt("accent", v).apply()

    val paired get() = base.isNotEmpty()

    fun forget() = p.edit().remove("base").remove("token").remove("room")
        .remove("walls").remove("cluster").remove("room_id").apply()

    fun load() {
        Net.restore(base, others, cluster, roomId)
        Net.token = token
    }
}
