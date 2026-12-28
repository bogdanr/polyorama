package io.github.bogdanr.polyorama.core.assistant

import java.security.MessageDigest

/**
 * The home's key on every projector, also one that was off when it was set (or that joined later). The home's document
 * holds only a mark of the key ([mark]), what was done with it, and which projector has which: a projector that has the
 * home's key sends it to one that lacks it. Nobody can ask for a key, and a key forgotten on purpose does not come back
 * from a projector that slept through it.
 */
object KeyShare {
    const val PREFIX = "aikey."
    const val NONE = "none"
    fun homeKey(provider: String) = "$PREFIX$provider"
    fun unitKey(provider: String, unitId: String) = "$PREFIX$provider.$unitId"

    /** Tells two keys apart and gives nothing of them away (a key has far more in it than can be tried). */
    fun mark(key: String?): String = if (key == null) NONE else
        MessageDigest.getInstance("SHA-256").digest("polyorama key|$key".toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    enum class How(val id: String) {
        /** Set by a person: it replaces what a projector has. */ SET("set"),
        /** Forgotten by a person. */ CLEAR("clear"),
        /** Found on a projector, from before there was a mark: only given to those without one. */ FOUND("found"),
    }

    data class Home(val how: How, val mark: String) {
        override fun toString() = "${how.id}|$mark"
    }

    fun home(v: String?): Home? {
        val p = v?.split('|')?.takeIf { it.size == 2 } ?: return null
        return Home(How.entries.firstOrNull { it.id == p[0] } ?: return null, p[1])
    }

    enum class Do { NOTHING, /** Write down the key found here as the home's. */ ADOPT, /** Forget it here too. */ FORGET }

    /** What a projector whose key is [mine] ([mark]) does for itself. */
    fun own(home: Home?, mine: String): Do = when {
        mine == NONE -> Do.NOTHING
        home == null -> Do.ADOPT
        home.how == How.CLEAR -> Do.FORGET
        else -> Do.NOTHING
    }

    /** Does a projector with [mine] send its key to one that says it has [theirs] (null: it does not say, an older build)? */
    fun send(home: Home?, mine: String, theirs: String?): Boolean =
        home != null && home.how != How.CLEAR && mine != NONE && mine == home.mark && theirs != null && theirs != mine && (theirs == NONE || home.how == How.SET)

    /** Is a key ([got]) sent by another projector the home's, as this one knows it? One that slept may hold an old one. */
    fun take(home: Home?, got: String): Boolean = home != null && home.how != How.CLEAR && home.mark == got
}
