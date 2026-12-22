package io.github.bogdanr.polyorama.core.cluster

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Random

/** Key space of the cluster document ([ConfigDoc]). */
object Keys {
    /** `set.<setting key>`: value of a [SettingScope.CLUSTER]/[SettingScope.INHERIT] setting. */
    const val SET = "set."
    /** `member.<unit id>`: a member of the cluster ([Member.encode]); tombstone = removed. */
    const val MEMBER = "member."
    /** The preset book ([io.github.bogdanr.polyorama.core.actions.Presets.encode]). */
    const val PRESETS = "presets"
    /** `<salt>:<hash>` of the cluster PIN; absent or deleted = no PIN. */
    const val PIN = "auth.pin"
    /** `auth.token.<id>` = `<created ms>:<sha256>:<name>` (Credentials). */
    const val TOKEN = "auth.token."
    /** Bumped when the PIN changes: web sessions of an older epoch stop working on every node. */
    const val EPOCH = "auth.epoch"
    /** First install time (ms) of the founding unit: the oldest cluster wins a legacy merge ([Claim]). */
    const val FOUNDED = "meta.founded"
    /** Wall-clock ms of the last projector added: a home accepts new ones without a code for a while. */
    const val OPENED = "meta.opened"
    /**
     * Prefix of one room's geometry: `room.<room id>` ([io.github.bogdanr.polyorama.core.room.Room.encode],
     * home + rooms v3). A home has 1..N rooms, each with its own layout and numbering.
     */
    const val ROOM = "room."
    /** `plan.<room id>`: the room's 3D plan ([io.github.bogdanr.polyorama.core.room.RoomPlan], one-app plan P2). */
    const val PLAN = "plan."
    /** Ordered room ids of the home, comma-separated (home + rooms v3). */
    const val ROOMS = "rooms"
    /** The pre-v3 single room, migrated to `room.main` on the first start after the upgrade. */
    const val LEGACY_ROOM = "room"
    /** The room a unit belongs to until someone assigns another one. */
    const val DEFAULT_ROOM = "main"
    /** `pose.<unit id>`: what that unit's tilt sensor says (written by that unit; absent = unknown/off). */
    const val POSE = "pose."
    /** Room setup open somewhere: `room.setup.<room id>` = `<until show ms> <unit id being moved | ->`; every wall shows its tag. */
    const val ROOM_SETUP = "room.setup."
    /** `keystone.<unit id>`: digest of that unit's OEM keystone corners (a fine-tuning made on another one is stale). */
    const val ROOM_KEYSTONE = "keystone."
    /** `kinect.<unit id>` / `kinect.room`: Kinect placement ([io.github.bogdanr.polyorama.core.kinect.KinectSpot]). */
    const val KINECT = "kinect."
    /** `mood.<id>`: an installed mood pack, `<sha> <source unit>` ([io.github.bogdanr.polyorama.core.mood.MoodSync]). */
    const val MOOD = "mood."
    /** `art.<id>`: an art collection of the cluster, `<sha> <source unit> <slot>` ([io.github.bogdanr.polyorama.core.gallery.ArtShelf]). */
    const val ART = "art."
    /** `sound.<room id>`: the room's speakers ([io.github.bogdanr.polyorama.core.audio.SoundSetup], room sound plan). */
    const val SOUND = "sound."
    /** `bt.use.<BT address>`: which projector uses a room Bluetooth device ([io.github.bogdanr.polyorama.core.bluetooth.BtUse]). */
    const val BT_USE = "bt.use."

    /** `app.<package>`: install this app on every wall of these rooms (`*` or room ids, [io.github.bogdanr.polyorama.core.apps.AppSync]). */
    const val APP = "app."

    /** `video.<file>`: what the editor did to a clip, for every projector ([io.github.bogdanr.polyorama.core.video.ClipEdit]). */
    const val VIDEO = "video."

    /**
     * Ferestre / Windows (plan camera-windows v1): `windows.src.<id>` a camera the walls can show
     * ([io.github.bogdanr.polyorama.core.windows.Source]), `windows.at.<unit id>` or `windows.at.<room>.<surface>` the windows of that wall at Home.
     */
    const val WINDOWS = "windows."
    const val WINDOWS_SOURCE = "windows.src."
    const val WINDOWS_AT = "windows.at."
    /** `windows.place.<id>`: a place for the whole room ([io.github.bogdanr.polyorama.core.windows.WindowPlace]). */
    const val WINDOWS_PLACE = "windows.place."
    /** The place someone chose, and when ([io.github.bogdanr.polyorama.core.windows.WindowPlaces.Choice]). */
    const val WINDOWS_NOW = "windows.now"
    /** `windows.roles.<room id>`: which projector shows each surface of a place ([io.github.bogdanr.polyorama.core.windows.PlaceRoles]). */
    const val WINDOWS_ROLES = "windows.roles."

    fun set(key: String) = SET + key
    fun windowsSource(id: String) = WINDOWS_SOURCE + id
    fun windowsAt(unitId: String) = WINDOWS_AT + unitId
    /** The windows of a room's wall (`front`, ...), whichever projector shows it. */
    fun windowsAt(room: String, surface: String) = "$WINDOWS_AT$room.$surface"
    fun windowsPlace(id: String) = WINDOWS_PLACE + id
    fun windowsRoles(room: String) = WINDOWS_ROLES + room
    fun video(file: String) = VIDEO + file
    fun app(pkg: String) = APP + pkg
    fun mood(id: String) = MOOD + id
    fun art(id: String) = ART + id
    fun member(unitId: String) = MEMBER + unitId
    fun pose(unitId: String) = POSE + unitId
    fun room(id: String) = ROOM + id
    fun plan(id: String) = PLAN + id
    fun sound(id: String) = SOUND + id
    fun btUse(addr: String) = BT_USE + addr
    fun roomSetup(id: String) = ROOM_SETUP + id
}

/** One wall of the cluster, as it describes itself (each unit writes its own entry). */
data class Member(
    val unitId: String,
    val name: String,
    val wall: Int,
    val addr: String,
    val joinedMs: Long,
    val version: String = "",
    /** The room this projector belongs to (home + rooms v3); `wall` is its number within that room. */
    val room: String = Keys.DEFAULT_ROOM,
    /** The cameras it has ([Cams]): written by the unit itself; empty = none (or a build from before CH1). */
    val cams: Set<String> = emptySet(),
) {
    fun encode(): String = (listOf("name" to name, "wall" to wall.toString(), "addr" to addr,
        "joined" to joinedMs.toString(), "version" to version, "room" to room)
        + (if (cams.isEmpty()) emptyList() else listOf("cams" to Cams.encode(cams))))
        .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    companion object {
        fun decode(unitId: String, text: String): Member? = try {
            val m = text.split('&').filter { it.contains('=') }
                .associate { io.github.bogdanr.polyorama.core.text.FastText.urlDecode(it.substringBefore('=')) to io.github.bogdanr.polyorama.core.text.FastText.urlDecode(it.substringAfter('=')) }
            Member(unitId, m["name"].orEmpty(), m["wall"]?.toIntOrNull() ?: 0, m["addr"].orEmpty(),
                m["joined"]?.toLongOrNull() ?: 0L, m["version"].orEmpty(),
                m["room"]?.takeIf { Rooms.valid(it) } ?: Keys.DEFAULT_ROOM, Cams.decode(m["cams"]))
        } catch (e: IllegalArgumentException) {
            null
        }

        fun all(doc: ConfigDoc): List<Member> = doc.live(Keys.MEMBER)
            .mapNotNull { e -> decode(e.key.removePrefix(Keys.MEMBER), e.value!!) }
            .sortedWith(compareBy({ it.wall }, { it.joinedMs }, { it.unitId }))

        /** The members of one room, in projector-number order (home + rooms v3). */
        fun inRoom(doc: ConfigDoc, room: String): List<Member> = all(doc).filter { it.room == room }
    }
}

/**
 * The home's rooms (home + rooms v3): an ordered list of ids in the document, one geometry per id
 * under `room.<id>`. A room is a label plus its own layout and numbering; joining the home is the
 * trust decision, assigning a room is not.
 */
object Rooms {
    private val ID = Regex("[a-z0-9][a-z0-9-]{0,23}")

    fun valid(id: String?): Boolean = id != null && ID.matches(id)

    /** Room ids in display order; empty when nobody has made one yet. */
    fun ids(doc: ConfigDoc): List<String> = doc.get(Keys.ROOMS)
        ?.split(',')?.map { it.trim() }?.filter(::valid)?.distinct().orEmpty()

    fun encode(ids: List<String>): String = ids.filter(::valid).distinct().joinToString(",")

    /** A stable id from a display name: lower case, dashes, at most 24 chars. */
    fun slug(name: String): String {
        val s = name.lowercase().map { if (it.isLetterOrDigit()) it else '-' }.joinToString("")
            .trim('-').replace(Regex("-+"), "-").take(24).trim('-')
        return s.ifEmpty { "room" }
    }
}

/**
 * Projector-number ("wall") assignment within a room (wall-swap plan). Numbers are per room; giving a
 * unit a number another wall in the same room already holds swaps the two, so one rename is all it
 * takes when projectors are physically moved. A newcomer gets the lowest free number. The result is
 * written to the shared document, so an offline wall adopts its new number when it next syncs.
 */
object Walls {
    /**
     * Highest projector number (0-based): a room holds at most twelve. Was 5 (six walls) until a
     * home of seven had two number 1s with no free number to move to. Colours repeat after six
     * (`Design.accent` wraps); nothing encodes the number in fewer bits.
     */
    const val MAX = 11

    /** Lowest 0..[MAX] not used in [room], ignoring [except] (e.g. the unit being (re)assigned). */
    fun nextFree(members: List<Member>, room: String, except: String? = null): Int {
        val used = members.filter { it.room == room && it.unitId != except }.map { it.wall }.toSet()
        return (0..MAX).firstOrNull { it !in used } ?: MAX
    }

    /**
     * The member entries to write so [unit] takes number [wall] in its room. When another wall there
     * already holds [wall], it takes [unit]'s old number (a swap). Empty when nothing changes or
     * [unit] is unknown.
     */
    fun assign(members: List<Member>, unit: String, wall: Int): List<Member> {
        val w = wall.coerceIn(0, MAX)
        val me = members.firstOrNull { it.unitId == unit } ?: return emptyList()
        if (me.wall == w) return emptyList()
        val other = members.firstOrNull { it.room == me.room && it.unitId != unit && it.wall == w }
        return listOfNotNull(me.copy(wall = w), other?.copy(wall = me.wall))
    }

    /** Who was in the home first: earlier [Member.joinedMs], then the unit id (the same answer on every unit). */
    val SENIORITY: Comparator<Member> = compareBy({ it.joinedMs }, { it.unitId })

    /**
     * The number every member of [room] should hold (numbering clash plan). Two projectors with one
     * number (a unit set up alone while the home was off, two members adopting newcomers while
     * apart) resolve by themselves: the one that joined the home first keeps it, the others take
     * the lowest free number in order of seniority, so two movers never pick the same one. A full
     * room keeps the clash (nothing is free). Units of other rooms are not in the map.
     */
    fun resolved(members: List<Member>, room: String): Map<String, Int> {
        val ms = members.filter { it.room == room }.sortedWith(SENIORITY)
        val out = LinkedHashMap<String, Int>()
        val taken = HashSet<Int>()
        // The most senior holder of a number keeps it; everyone after it on that number moves.
        val movers = ms.filter { m -> if (taken.add(m.wall)) { out[m.unitId] = m.wall; false } else true }
        for (m in movers) {
            val free = (0..MAX).firstOrNull { it !in taken }
            if (free == null) { out[m.unitId] = m.wall; continue }
            taken += free
            out[m.unitId] = free
        }
        return out
    }

    /** The number [unit] should hold in its room ([resolved]); null when [unit] is not a member. */
    fun resolve(members: List<Member>, unit: String): Int? {
        val me = members.firstOrNull { it.unitId == unit } ?: return null
        return resolved(members, me.room)[unit] ?: me.wall
    }
}

/**
 * What makes a unit part of a cluster (C-D4): the cluster id (stable, chosen by the founder) and
 * the shared secret that signs every peer call. [prevSecret] stays valid until [prevUntilMs]
 * after a re-key, so calls in flight don't fail.
 */
data class Identity(val clusterId: String, val secret: String, val prevSecret: String = "", val prevUntilMs: Long = 0) {
    fun secrets(nowMs: Long): List<String> =
        if (prevSecret.isNotEmpty() && nowMs < prevUntilMs) listOf(secret, prevSecret) else listOf(secret)

    fun encode() = "cluster $clusterId\nsecret $secret\n" +
        (if (prevSecret.isNotEmpty()) "prev $prevSecret $prevUntilMs\n" else "")

    fun rekey(newSecret: String, nowMs: Long, graceMs: Long = 10 * 60_000L) =
        Identity(clusterId, newSecret, secret, nowMs + graceMs)

    companion object {
        fun valid(id: String?) = id != null && id.matches(Regex("[0-9a-f]{16}"))
        fun validSecret(s: String?) = s != null && s.matches(Regex("[0-9a-f]{64}"))

        fun create(rnd: Random, id: String? = null) = Identity(id?.takeIf(::valid) ?: hex(rnd, 8), newSecret(rnd))

        fun newSecret(rnd: Random) = hex(rnd, 32)

        fun decode(text: String): Identity? {
            var id = ""; var secret = ""; var prev = ""; var until = 0L
            for (l in text.lines()) {
                val f = l.trim().split(' ')
                when (f[0]) {
                    "cluster" -> id = f.getOrElse(1) { "" }
                    "secret" -> secret = f.getOrElse(1) { "" }
                    "prev" -> { prev = f.getOrElse(1) { "" }; until = f.getOrNull(2)?.toLongOrNull() ?: 0 }
                }
            }
            return if (valid(id) && validSecret(secret)) Identity(id, secret, prev.takeIf(::validSecret) ?: "", until) else null
        }

        private fun hex(rnd: Random, n: Int) = ByteArray(n).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}

/**
 * What a pre-cluster unit offers when it meets an IP-trusted legacy peer (C2.5): both keep the
 * smaller claim, so the oldest install (the founder, [Keys.FOUNDED]) wins and every unit of an
 * existing peer group converges on one identity and the founder's shared values (C3.5).
 */
data class Claim(val foundedMs: Long, val clusterId: String, val secret: String) : Comparable<Claim> {
    override fun compareTo(other: Claim) =
        compareValuesBy(this, other, { it.foundedMs }, { it.clusterId }, { PeerAuth.sha256(it.secret.toByteArray()) })

    companion object {
        fun of(id: Identity, doc: ConfigDoc) = Claim(doc.get(Keys.FOUNDED)?.toLongOrNull() ?: Long.MAX_VALUE, id.clusterId, id.secret)
    }
}

/** Version of values seeded from a unit's old local settings: any real edit is newer. */
fun seedVersion(unitId: String) = Version(1, 0, unitId)

/** What a member hands a unit that joins: identity + the whole document. */
object Bundle {
    fun encode(id: Identity, doc: ConfigDoc): String = "bundle ${id.clusterId} ${id.secret}\n" + doc.encode()

    fun decode(text: String): Pair<Identity, ConfigDoc>? {
        val first = text.lineSequence().firstOrNull()?.trim()?.split(' ') ?: return null
        if (first.size != 3 || first[0] != "bundle") return null
        val id = Identity(first[1], first[2])
        if (!Identity.valid(id.clusterId) || !Identity.validSecret(id.secret)) return null
        return id to ConfigDoc.decode(text.substringAfter('\n', ""))
    }
}

/**
 * A unit joins a cluster (C2.4, C3.5): the cluster's document wins for every shared key; the
 * unit's own API tokens are added on top (Home Assistant keeps working with the token it already
 * has) and it writes its own member entry. [Result.overwritten] lists the shared values the unit
 * had that the cluster replaced, for the log.
 */
object Adopt {
    data class Result(val doc: ConfigDoc, val overwritten: List<String>)

    fun join(own: ConfigDoc, cluster: ConfigDoc, me: Member, hlc: Hlc): Result {
        val out = cluster.copy()
        for (e in cluster.entries()) hlc.observe(e.ver)
        val lost = mutableListOf<String>()
        for (e in own.live(Keys.SET)) {
            // A setting the cluster never had (an older founder, say) isn't a conflict: keep ours
            // instead of falling back to the default. A cluster tombstone (reset) still wins.
            if (cluster.entry(e.key) == null) { out.merge(Entry(e.key, e.value, hlc.next(me.unitId))); continue }
            val theirs = cluster.get(e.key)
            if (theirs != e.value) lost += "${e.key.removePrefix(Keys.SET)}: ${e.value} -> ${theirs ?: "(default)"}"
        }
        val ownPin = own.get(Keys.PIN)
        if (ownPin != null && cluster.get(Keys.PIN) != ownPin) lost += "pin: replaced by the cluster's (${if (cluster.get(Keys.PIN) == null) "none" else "set"})"
        for (e in own.live(Keys.TOKEN)) {
            // Unknown to the cluster (a revoked token keeps its tombstone there and stays revoked).
            if (out.entry(e.key) == null) out.merge(Entry(e.key, e.value, hlc.next(me.unitId)))
        }
        out.merge(Entry(Keys.member(me.unitId), me.encode(), hlc.next(me.unitId)))
        return Result(out, lost)
    }
}
