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
    /** Where every projector points ([io.github.bogdanr.polyorama.core.room.Room.encode], room plan v7). */
    const val ROOM = "room"
    /** `pose.<unit id>`: what that unit's tilt sensor says (written by that unit; absent = unknown/off). */
    const val POSE = "pose."
    /** Room setup open somewhere: `<until show ms> <unit id being moved | ->`; every wall shows its tag. */
    const val ROOM_SETUP = "room.setup"
    /** `keystone.<unit id>`: digest of that unit's OEM keystone corners (a fine-tuning made on another one is stale). */
    const val ROOM_KEYSTONE = "keystone."
    /** `kinect.<unit id>` / `kinect.room`: Kinect placement ([io.github.bogdanr.polyorama.core.kinect.KinectSpot]). */
    const val KINECT = "kinect."

    fun set(key: String) = SET + key
    fun member(unitId: String) = MEMBER + unitId
    fun pose(unitId: String) = POSE + unitId
}

/** One wall of the cluster, as it describes itself (each unit writes its own entry). */
data class Member(
    val unitId: String,
    val name: String,
    val wall: Int,
    val addr: String,
    val joinedMs: Long,
    val version: String = "",
) {
    fun encode(): String = listOf("name" to name, "wall" to wall.toString(), "addr" to addr,
        "joined" to joinedMs.toString(), "version" to version)
        .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    companion object {
        fun decode(unitId: String, text: String): Member? = try {
            val m = text.split('&').filter { it.contains('=') }
                .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            Member(unitId, m["name"].orEmpty(), m["wall"]?.toIntOrNull() ?: 0, m["addr"].orEmpty(),
                m["joined"]?.toLongOrNull() ?: 0L, m["version"].orEmpty())
        } catch (e: IllegalArgumentException) {
            null
        }

        fun all(doc: ConfigDoc): List<Member> = doc.live(Keys.MEMBER)
            .mapNotNull { e -> decode(e.key.removePrefix(Keys.MEMBER), e.value!!) }
            .sortedWith(compareBy({ it.wall }, { it.joinedMs }, { it.unitId }))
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
