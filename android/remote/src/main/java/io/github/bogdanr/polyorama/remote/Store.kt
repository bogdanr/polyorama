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

    /** The wall's own name, for the header ("proiector1"). */
    var roomName: String
        get() = p.getString("room", "") ?: ""
        set(v) = p.edit().putString("room", v).apply()

    /** The last accent (the remote's wall), so a cold start opens in that colour, not cyan. */
    var accent: Int
        get() = p.getInt("accent", 0)
        set(v) = p.edit().putInt("accent", v).apply()

    val paired get() = base.isNotEmpty()

    fun forget() = p.edit().remove("base").remove("token").remove("room").apply()

    fun load() {
        Net.base = base
        Net.token = token
    }
}
