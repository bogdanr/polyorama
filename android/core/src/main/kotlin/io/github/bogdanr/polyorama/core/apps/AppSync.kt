package io.github.bogdanr.polyorama.core.apps

/**
 * The same apps on every wall (app sync plan v1, AS1/AS2/AS4). Pure logic, tested on the host;
 * the agent asks the peers, downloads and installs.
 *
 * Document: `app.<package>` = `*` (every room) or a comma-separated list of room ids. A tombstone
 * means nobody wants it synced any more; nothing is ever uninstalled because of it.
 */
object AppSync {
    const val ALL = "*"

    /** Wanted in [room]? */
    fun wantedIn(value: String?, room: String): Boolean {
        val v = value?.trim() ?: return false
        if (v.isEmpty()) return false
        if (v == ALL) return true
        return v.split(',').any { it.trim() == room }
    }

    fun encodeRooms(rooms: Collection<String>): String =
        rooms.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted().joinToString(",").ifEmpty { ALL }

    private val PKG = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")
    fun packageOk(p: String) = p.length <= 200 && PKG.matches(p)

    /** A split file name we serve: `base` or the split's name (`config.armeabi_v7a`). */
    private val PART = Regex("""[A-Za-z0-9_.]{1,100}""")
    fun partOk(n: String) = PART.matches(n) && !n.contains("..")

    /** What this unit has of a package. */
    data class Local(val versionCode: Long, val cert: String)

    /** What a peer offers: its copy and where it can run. */
    data class Offer(
        val unit: String,
        val versionCode: Long,
        val versionName: String,
        val cert: String,
        /** The peer's primary ABI (`Build.SUPPORTED_ABIS[0]`): native splits are per ABI. */
        val abi: String,
        val minSdk: Int,
        val parts: List<String>,
    )

    /**
     * The peer to copy from, or null: the newest copy that is newer than ours, runs here (same
     * primary ABI, our SDK is high enough) and is signed like ours (an update must be). Ties go to
     * the smallest unit id, so every wall picks the same source.
     */
    fun pick(local: Local?, offers: List<Offer>, myAbi: String, mySdk: Int): Offer? =
        offers.filter { o ->
            o.abi == myAbi && o.minSdk <= mySdk && o.parts.isNotEmpty() && "base" in o.parts &&
                (local == null || (o.cert == local.cert && o.versionCode > local.versionCode))
        }.sortedWith(compareByDescending<Offer> { it.versionCode }.thenBy { it.unit }).firstOrNull()

    /** Installs wait for a wall nobody uses: lamp off, or nothing playing and no activity for [IDLE_MS]. */
    const val IDLE_MS = 30 * 60_000L

    fun mayInstall(lampOff: Boolean, playing: Boolean, idleMs: Long, foreground: String?, pkg: String): Boolean {
        if (playing) return false // never while something plays, lamp or not (owner 2026-11-27)
        if (foreground == pkg) return false
        return lampOff || idleMs >= IDLE_MS
    }

    /** One app of a projector's Apps row; [shared]: it is there because every projector has it. */
    data class Slot(val pkg: String, val label: String, val shared: Boolean)

    /**
     * A projector's apps (owner 2026-12-03: one place says which apps are on every projector and
     * which on this one): the [shared] ones by name, then its [own] in the order they were added.
     * [label] gives an installed app's name and null for one that is not there: such an app is
     * left out. An app is listed once.
     */
    fun row(shared: Collection<String>, own: List<String>, label: (String) -> String?): List<Slot> {
        val first = shared.distinct().mapNotNull { p -> label(p)?.let { Slot(p, it, true) } }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.pkg }))
        val rest = own.distinct().filter { it !in shared }.mapNotNull { p -> label(p)?.let { Slot(p, it, false) } }
        return first + rest
    }

    /** The apps the "Add app" list offers before any projector has them: package to name. */
    val SUGGESTED = listOf("com.plexapp.android" to "Plex", "com.google.android.youtube.tv" to "YouTube")

    /** After a failed install, wait this long before trying the same version again. */
    const val RETRY_MS = 6 * 3600_000L
}
