package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.actions.ClusterId
import io.github.bogdanr.polyorama.core.actions.Presets
import io.github.bogdanr.polyorama.core.api.Credentials
import io.github.bogdanr.polyorama.core.cluster.Adopt
import io.github.bogdanr.polyorama.core.cluster.Bundle
import io.github.bogdanr.polyorama.core.cluster.Claim
import io.github.bogdanr.polyorama.core.cluster.ConfigDoc
import io.github.bogdanr.polyorama.core.cluster.Entry
import io.github.bogdanr.polyorama.core.cluster.Hlc
import io.github.bogdanr.polyorama.core.cluster.Identity
import io.github.bogdanr.polyorama.core.cluster.Keys
import io.github.bogdanr.polyorama.core.cluster.Member
import io.github.bogdanr.polyorama.core.cluster.Walls
import io.github.bogdanr.polyorama.core.cluster.NonceCache
import io.github.bogdanr.polyorama.core.cluster.PeerAuth
import io.github.bogdanr.polyorama.core.cluster.Rooms
import io.github.bogdanr.polyorama.core.cluster.SettingScope
import io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
import io.github.bogdanr.polyorama.core.cluster.seedVersion
import io.github.bogdanr.polyorama.core.room.Room
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The cluster on this unit (cluster plan v1, C2/C3): who we are part of and the shared settings.
 *
 *  - [identity]: cluster id + secret (`files/cluster_identity.txt`). The secret signs every peer
 *    call ([Peers.signer], checked by [verify]); the receiver knows the sending unit from it.
 *  - [doc]: the replicated document (`files/cluster_doc.txt`): cluster settings (`set.*`), the
 *    preset book, the PIN hash and API tokens, and one `member.<unit>` entry per wall, written by
 *    that wall (name, wall index, address, version). Per-key last-writer-wins ([ConfigDoc]).
 *  - Changes are pushed to every member at once; every [SYNC_S] each unit compares digests with
 *    every member and swaps documents with those that differ (anti-entropy, heals partitions).
 *  - Addresses follow DHCP: each unit updates its own member entry when its IPv4 changes, and the
 *    address of every verified peer call (and NSD) is remembered in [seen].
 *  - Migration from the pre-cluster versions (C2.5, C3.5): the first start seeds the document from
 *    this unit's old local settings ([seedVersion]: any real edit is newer). Units that listed each
 *    other in the old `peers` setting trust each other by IP until they share one identity: each
 *    asks the others for their [Claim] and adopts the smallest (the oldest install wins), then the
 *    old list is emptied and IP trust ends.
 */
class ClusterStore(private val svc: AgentService, val unitId: String) {
    companion object {
        private const val IDENT_FILE = "cluster_identity.txt"
        private const val DOC_FILE = "cluster_doc.txt"
        const val SYNC_S = 60L
        /** A member is shown offline after this long without any sign of life. */
        const val OFFLINE_MS = 60_000L
        const val JOIN_TOKEN_NAME = "cluster-join"
    }

    private val rnd = SecureRandom()
    val hlc = Hlc { svc.showMs() }
    private val nonces = NonceCache()
    private val identFile = File(svc.filesDir, IDENT_FILE)
    private val docFile = File(svc.filesDir, DOC_FILE)
    val doc = ConfigDoc()

    @Volatile var identity: Identity
        private set

    /** True when this start created the cluster files (first start of a cluster-aware version). */
    val fresh: Boolean

    /** Unit id -> address seen on a verified call or announced over NSD (newer than the document). */
    private val seen = ConcurrentHashMap<String, String>()
    /** Unit id -> show ms of the last verified call or sync from it. */
    val lastSeen = ConcurrentHashMap<String, Long>()
    private val listeners = CopyOnWriteArrayList<(List<Entry>) -> Unit>()
    private val pushPool = Executors.newFixedThreadPool(2) { r -> Thread(r, "cluster-push").apply { isDaemon = true } }
    private val wake = LinkedBlockingQueue<Unit>()
    @Volatile private var running = true

    init {
        val id = try { identFile.takeIf { it.exists() }?.readText()?.let(Identity::decode) } catch (e: Exception) { null }
        val text = try { docFile.takeIf { it.exists() }?.readText() } catch (e: Exception) { null }
        if (text != null) doc.mergeAll(ConfigDoc.decodeEntries(text))
        for (e in doc.entries()) hlc.observe(e.ver)
        fresh = id == null
        identity = id ?: Identity.create(rnd, oldClusterId())
        if (fresh) saveIdentity()
        Peers.signer = { m, t, b -> PeerAuth.header(identity.secret, unitId, m, t, b, svc.showMs(), rnd) }
        io.github.bogdanr.polyorama.agent.video.VideoRemote.addrOf = { addrOf(it) }
        io.github.bogdanr.polyorama.agent.video.VideoRemote.members = { others().map { it.unitId } }
    }

    /** Shared show time: signatures, sessions and versions compare across walls with it. */
    fun now() = svc.showMs()

    private fun oldClusterId(): String? =
        File(svc.filesDir, "cluster_id.txt").takeIf { it.exists() }?.readText()?.trim()?.takeIf(ClusterId::valid)

    // ---- Persistence ----------------------------------------------------------------------------

    private fun atomic(f: File, text: String) {
        try {
            val tmp = File(f.path + ".tmp")
            FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            if (!tmp.renameTo(f)) AgentLog.add("cluster: rename ${f.name} failed")
        } catch (e: Exception) {
            AgentLog.add("cluster: cannot write ${f.name}: ${e.message}")
        }
    }

    @Synchronized private fun saveDoc() = atomic(docFile, doc.encode())
    @Synchronized private fun saveIdentity() = atomic(identFile, identity.encode())

    // ---- Migration (C2.5, C3.5) -----------------------------------------------------------------

    /**
     * First start: the old local settings become this unit's document (seed versions), so the
     * founder's values win the legacy merge and nothing is lost on a single unit.
     */
    fun seed() {
        if (!fresh || doc.size() > 0) return
        val v = seedVersion(unitId)
        val out = mutableListOf<Entry>()
        fun put(k: String, value: String?) { if (value != null) out += Entry(k, value, v) }
        val prefs = svc.cluster.prefs
        for ((k, value) in prefs.sharedValues()) SettingsRegistry.byKey(k)?.normalize(value)?.let { put(Keys.set(k), it) }
        val agent = svc.getSharedPreferences("agent", android.content.Context.MODE_PRIVATE)
        agent.getString("ntp_host", null)?.let { put(Keys.set("ntp_host"), it) }
        if (agent.contains("alarm_warn_c")) put(Keys.set("alarm_warn_c"), agent.getInt("alarm_warn_c", 80).toString())
        if (agent.contains("alarm_crit_c")) put(Keys.set("alarm_crit_c"), agent.getInt("alarm_crit_c", 85).toString())
        File(svc.filesDir, "presets.txt").takeIf { it.exists() }?.readText()?.let { t -> Presets.decode(t)?.let { put(Keys.PRESETS, Presets.encode(it)) } }
        File(svc.filesDir, "auth.txt").takeIf { it.exists() }?.readText()?.let { t ->
            val c = Credentials().also { it.load(t) }
            for ((k, value) in c.toEntries()) put(k, value)
        }
        val installed = runCatching { svc.packageManager.getPackageInfo(svc.packageName, 0).firstInstallTime }.getOrDefault(System.currentTimeMillis())
        put(Keys.FOUNDED, installed.toString())
        put(Keys.OPENED, System.currentTimeMillis().toString())
        put(Keys.member(unitId), selfMember(installed).encode())
        doc.mergeAll(out)
        saveDoc()
        AgentLog.add("cluster: migrated, id ${identity.clusterId}, ${out.size} entries seeded, legacy peers ${svc.cluster.prefs.peers.ifEmpty { listOf("none") }.joinToString(",")}")
    }

    /**
     * Home + rooms v3: the pre-v3 single `room` becomes the default room (`room.main`) and the
     * home gets a room list. Runs once; a fresh install makes its first room when someone names
     * one (until then every unit is in the default room).
     */
    @Synchronized
    fun migrateRooms() {
        if (doc.get(Keys.ROOMS) != null) return
        val legacy = doc.get(Keys.LEGACY_ROOM) ?: return
        val room = Room.decode(legacy).copy(id = Keys.DEFAULT_ROOM, name = "Room")
        put(mapOf(
            Keys.room(Keys.DEFAULT_ROOM) to room.encode(),
            Keys.ROOMS to Keys.DEFAULT_ROOM,
            Keys.LEGACY_ROOM to null,
        ), "rooms migration")
        AgentLog.add("cluster: rooms migrated (1 room, legacy geometry kept)")
    }

    // ---- Document -------------------------------------------------------------------------------

    fun onChange(l: (List<Entry>) -> Unit) { listeners += l }

    private fun fire(changed: List<Entry>) {
        if (changed.isEmpty()) return
        for (l in listeners) try { l(changed) } catch (e: Throwable) { AgentLog.add("cluster apply: ${e.javaClass.simpleName}: ${e.message}") }
    }

    /** Local edit: new versions for the keys whose value changes (null = delete), pushed at once. */
    fun put(changes: Map<String, String?>, why: String): List<Entry> {
        val out = synchronized(this) {
            val list = changes.filter { (k, v) ->
                val cur = doc.entry(k)
                if (v == null) cur != null && !cur.deleted else cur?.value != v
            }.map { (k, v) -> Entry(k, v, hlc.next(unitId)) }
            if (list.isNotEmpty()) { doc.mergeAll(list); saveDoc() }
            list
        }
        if (out.isNotEmpty()) {
            AgentLog.add("cluster: $why: ${out.joinToString(",") { it.key }}")
            fire(out)
            push(out)
        }
        return out
    }

    fun put(key: String, value: String?, why: String) = put(mapOf(key to value), why)

    /**
     * Entries from a peer. A removed member can't put itself back (its own write over our
     * tombstone is ignored); a member re-added by someone else comes back with that writer.
     */
    fun merge(entries: List<Entry>, from: String): List<Entry> {
        val changed = synchronized(this) {
            for (e in entries) hlc.observe(e.ver)
            val ok = entries.filter { e ->
                !(e.key.startsWith(Keys.MEMBER) && e.ver.writer == e.key.removePrefix(Keys.MEMBER) &&
                    doc.entry(e.key)?.deleted == true)
            }
            doc.mergeAll(ok).also { if (it.isNotEmpty()) saveDoc() }
        }
        if (changed.isNotEmpty()) {
            AgentLog.add("cluster: ${changed.size} change(s) from $from: ${changed.take(6).joinToString(",") { it.key }}${if (changed.size > 6) ",…" else ""}")
            fire(changed)
        }
        return changed
    }

    private fun push(entries: List<Entry>) {
        val body = ConfigDoc.encode(entries).toByteArray()
        for (addr in peerAddrs()) pushPool.execute {
            Peers.request(addr, "POST", "/api/cluster/sync", 4000, body, "text/plain")
        }
    }

    // ---- Members --------------------------------------------------------------------------------

    /**
     * Decoded once per document change (fast start): the room, the launcher and the web UI ask for
     * the members many times per render, and decoding them each time stalled the main thread.
     */
    fun members(): List<Member> {
        val r = doc.rev
        membersCache?.let { (k, v) -> if (k == r) return v }
        return Member.all(doc).also { membersCache = r to it }
    }
    @Volatile private var membersCache: Pair<Long, List<Member>>? = null
    fun member(unit: String): Member? = members().firstOrNull { it.unitId == unit }
    fun isMember(unit: String) = doc.get(Keys.member(unit)) != null
    fun others(): List<Member> = members().filter { it.unitId != unitId }

    fun addrOf(unit: String): String? = seen[unit] ?: member(unit)?.addr?.takeIf { it.isNotEmpty() }

    /** Where to reach the other walls: members first, then old peer IPs not yet matched to one. */
    fun peerAddrs(): List<String> {
        val m = others().mapNotNull { addrOf(it.unitId) }
        val legacy = svc.cluster.prefs.peers.filter { it !in m && it != svc.ipv4() }
        return (m + legacy).distinct()
    }

    /** Unit id of the member reachable at [addr], if any. */
    fun unitAt(addr: String): String? = others().firstOrNull { addrOf(it.unitId) == addr }?.unitId

    fun online(unit: String): Boolean =
        unit == unitId || (lastSeen[unit]?.let { svc.showMs() - it < OFFLINE_MS } ?: false) || svc.memberView.connected(unit)

    private fun selfMember(joined: Long? = null): Member {
        val prefs = svc.cluster.prefs
        val old = member(unitId)
        val version = runCatching { svc.packageManager.getPackageInfo(svc.packageName, 0).versionName }.getOrDefault("")
        // `room` and `wall` are assigned by the home (POST /api/rooms?op=assign|wall), not by this
        // unit's prefs: keep them, or the next touchSelf() would revert the room / projector number.
        return Member(unitId, prefs.name, old?.wall ?: prefs.wall, svc.ipv4() ?: old?.addr.orEmpty(),
            joined ?: old?.joinedMs ?: System.currentTimeMillis(), version,
            old?.room?.takeIf { Rooms.valid(it) } ?: Keys.DEFAULT_ROOM, myCams())
    }

    /**
     * The cameras this projector has (camera-aware plan CH1), for its member entry: a Kinect the bridge sees or
     * whose parts are on the USB (sysfs, cached), the built-in camera's device. The bridge rewrites the entry
     * when a Kinect comes or goes ([touchSelf]).
     */
    fun myCams(): Set<String> = buildSet {
        val k = runCatching { svc.kinect.plugged || svc.kinect.present }.getOrDefault(false)
        if (k || io.github.bogdanr.polyorama.agent.kinect.KinectParts.scan(10_000L).any) add(io.github.bogdanr.polyorama.core.cluster.Cams.KINECT)
        if (io.github.bogdanr.polyorama.agent.camkey.ProjectorCamera.present()) add(io.github.bogdanr.polyorama.core.cluster.Cams.PROJECTOR)
    }

    /** Every camera of the home: the members' entries, this projector's own as it is now. */
    fun homeCams(): Set<String> = members().filter { it.unitId != unitId }.flatMap { it.cams }.toSet() + myCams()

    /**
     * Name, wall, address or version changed: rewrite our member entry (only if it differs). Also
     * where a numbering clash heals (numbering clash plan): when a projector that joined the home
     * first holds our number, we take the lowest free one. Each unit only ever moves itself, so
     * two walls never race to renumber the same entry.
     */
    fun touchSelf() {
        if (doc.entry(Keys.member(unitId))?.deleted == true) return // removed: wait for leave()
        val cur = member(unitId)
        var me = selfMember()
        val fix = Walls.resolve(members(), unitId)
        if (cur != null && fix != null && fix != cur.wall) {
            AgentLog.add("cluster: number ${cur.wall + 1} is held by a projector that joined the home first; this one is now ${fix + 1}")
            me = me.copy(wall = fix)
        }
        if (cur != me) put(Keys.member(unitId), me.encode(), "member entry")
    }

    /**
     * This unit's own number follows its member entry, whoever wrote it (the member that adopted
     * us, a swap made on another wall, a clash fix): the prefs copy feeds the number and colour on
     * the wall, NSD and presets. [show]: the wall shows its new number for a few seconds.
     */
    fun followOwnNumber(show: Boolean) {
        val w = member(unitId)?.wall ?: return
        val prefs = svc.cluster.prefs
        if (prefs.wall == w) return
        val was = prefs.wall
        prefs.wall = w
        AgentLog.add("cluster: this projector is now number ${w + 1} (was ${was + 1})")
        svc.cluster.reconfigure()
        svc.publishLauncher()
        svc.readvertise()
        if (show) svc.identifyHere()
    }

    /** A unit announced itself over NSD: remember the address of a member (C2.3). */
    fun announced(unit: String, addr: String) {
        if (unit == unitId || !isMember(unit)) return
        if (seen.put(unit, addr) != addr) { AgentLog.add("cluster: $unit now at $addr (nsd)"); svc.cluster.reconfigure() }
    }

    // ---- Trust ----------------------------------------------------------------------------------

    /** Unit id of a correctly signed call, or null. Remembers the caller's address. */
    fun verify(r: Request): String? {
        val h = r.header(PeerAuth.HEADER) ?: return null
        val c = PeerAuth.verify(identity.secrets(svc.showMs()), h, r.method, r.target, r.body, svc.showMs(), nonces)
        if (c !is PeerAuth.Check.Ok) {
            if (c is PeerAuth.Check.Bad && c.why != "bad signature") AgentLog.add("cluster: refused call from ${r.remote}: ${c.why}")
            return null
        }
        if (c.unit == unitId) return null
        lastSeen[c.unit] = svc.showMs()
        if (isMember(c.unit) && seen.put(c.unit, r.remote) != r.remote) svc.cluster.reconfigure()
        return c.unit
    }

    /** Old IP trust, only while this unit still lists [ip] as an unreconciled legacy peer. */
    fun legacyTrusted(ip: String) = ip in svc.cluster.prefs.peers

    // ---- Join / leave (C2.4) -------------------------------------------------------------------

    fun bundle(): String = Bundle.encode(identity, doc)

    /** We receive a cluster (accept, or a legacy claim that beats ours). */
    @Synchronized
    fun adopt(id: Identity, theirs: ConfigDoc, why: String): Adopt.Result {
        val own = doc.copy()
        // Seniority is the time we entered *this* home, not our first boot alone (numbering clash
        // plan): a unit unpacked months ago must not outrank the home's number 1. A home that
        // already lists us (a re-join) keeps our date, number and room.
        val known = Member.all(theirs).firstOrNull { it.unitId == unitId }
        val self = selfMember().let { m ->
            if (known != null) m.copy(wall = known.wall, joinedMs = known.joinedMs, room = known.room)
            else {
                val fresh = m.copy(joinedMs = System.currentTimeMillis(), room = Keys.DEFAULT_ROOM)
                fresh.copy(wall = Walls.resolve(Member.all(theirs) + fresh, unitId) ?: fresh.wall)
            }
        }
        val res = Adopt.join(own, theirs, self, hlc)
        identity = id
        saveIdentity()
        doc.clear()
        doc.mergeAll(res.doc.entries())
        saveDoc()
        AgentLog.add("cluster: joined ${id.clusterId} ($why), ${members().size} member(s)")
        for (l in res.overwritten) AgentLog.add("cluster: replaced by the cluster's value: $l")
        // A join refreshes the open window: the next projector of the same install just works.
        put(Keys.OPENED, System.currentTimeMillis().toString(), "opened")
        thread(name = "cluster-adopt") { fire(doc.entries()); svc.cluster.reconfigure(); wake.offer(Unit) }
        return res
    }

    // ---- Automatic joining (home + rooms v3) -------------------------------------------------

    /** A home accepts new projectors without a code for this long after the last one was added. */
    private val openMs get() = 30 * 60_000L

    /** True while this home is open to new projectors (no PIN, recently set up or extended, joining by itself not turned off). */
    fun openForJoin(): Boolean {
        if (doc.get(Keys.PIN) != null || !autoJoinAllowed()) return false
        val opened = doc.get(Keys.OPENED)?.toLongOrNull() ?: return false
        return System.currentTimeMillis() - opened in 0..openMs
    }

    /**
     * A fresh unit that has never been given a room, has no PIN and no other members may join a
     * home by itself. Anything a person configured (a room, a PIN, a member) turns this off.
     */
    fun autoJoinWanted(): Boolean =
        autoJoinAllowed() && others().isEmpty() && doc.get(Keys.PIN) == null && doc.get(Keys.ROOMS) == null &&
            doc.get(Keys.LEGACY_ROOM) == null && !blocked(identity.clusterId)

    /**
     * The `cluster_auto_join` setting (home + rooms v3): a projector joins a home it finds without
     * a code. On by default — the owner asked for it; off makes the wall code the only way in.
     */
    fun autoJoinAllowed(): Boolean = svc.settings.effective("cluster_auto_join") != "false"

    /** True when this unit is a home of one: no other members, nothing configured, no PIN. */
    fun isSolo(): Boolean =
        others().isEmpty() && doc.get(Keys.PIN) == null && doc.get(Keys.ROOMS) == null &&
            doc.get(Keys.LEGACY_ROOM) == null

    private val blockFile get() = File(svc.filesDir, "blocked_clusters.txt")

    /** Cluster ids this unit was removed from: it never joins them by itself again. */
    fun blocked(clusterId: String): Boolean = runCatching {
        blockFile.takeIf { it.exists() }?.readLines()?.any { it.trim() == clusterId } ?: false
    }.getOrDefault(false)

    fun block(clusterId: String) {
        if (!Identity.valid(clusterId) || blocked(clusterId)) return
        runCatching { blockFile.appendText(clusterId + "\n") }
        AgentLog.add("cluster: $clusterId blocked (removed from it)")
    }

    /** Newcomer side of a join: refuse if we already share a cluster with others. */
    fun accept(text: String, who: String): Pair<String?, Adopt.Result?> {
        val (id, theirs) = Bundle.decode(text) ?: return "bundle expected" to null
        if (id.clusterId == identity.clusterId && id.secret == identity.secret) return null to Adopt.Result(doc, emptyList())
        if (others().isNotEmpty()) return "already in cluster ${identity.clusterId} with ${others().size} other unit(s); remove it there first" to null
        // The one-time token the joining member used must not become a cluster-wide token.
        val c = svc.security.creds
        c.list().filter { it.name == JOIN_TOKEN_NAME }.forEach { c.revoke(it.id) }
        svc.security.save()
        return null to adopt(id, theirs, "accepted from $who")
    }

    /**
     * Member side of a join: pair with the newcomer at [addr] (code on its wall or its PIN),
     * hand it the bundle, then write its member entry ourselves (also re-adds a removed unit).
     */
    fun join(addr: String, code: String?, pin: String?, auto: Boolean = false): Json.Obj {
        val info = runCatching { JSONObject(Peers.call(addr, "GET", "/api/info", 3000)) }.getOrNull()
            ?: return Json.obj("ok" to false, "error" to "no Polyorama agent answers at $addr")
        val unit = info.optString("unit_id")
        if (unit == unitId || (isMember(unit) && online(unit))) return Json.obj("ok" to false, "error" to "$unit is already a member")
        if (info.optInt("api_version") < ApiServer.API_VERSION) return Json.obj("ok" to false, "error" to "the agent at $addr is too old (api ${info.optInt("api_version")}); update it first")
        val form = buildString {
            append("name=").append(JOIN_TOKEN_NAME)
            if (auto) append("&auto=1")
            else if (!code.isNullOrEmpty()) append("&code=").append(enc(code)) else if (!pin.isNullOrEmpty()) append("&pin=").append(enc(pin))
        }
        val pair = Peers.request(addr, "POST", "/api/pair/finish", 4000, form.toByteArray())
        val token = runCatching { JSONObject(pair.text).optString("token") }.getOrNull()
        if (!pair.ok || token.isNullOrEmpty()) {
            return Json.obj("ok" to false, "error" to (runCatching { JSONObject(pair.text).optString("error") }.getOrNull() ?: "pairing failed (${pair.code})"))
        }
        val r = Peers.request(addr, "POST", "/api/cluster/accept", 8000, bundle().toByteArray(), "text/plain",
            mapOf("Authorization" to "Bearer $token"))
        val o = runCatching { JSONObject(r.text) }.getOrNull()
        if (!r.ok || o == null || !o.optBoolean("ok")) return Json.obj("ok" to false, "error" to (o?.optString("error") ?: "accept failed (${r.code})"))
        val m = Member.decode(unit, o.optString("member")) ?: Member(unit, info.optString("name"), info.optInt("wall"), addr, System.currentTimeMillis())
        seen[unit] = addr
        // A newcomer lands in the room of the wall that approved it (home + rooms v3), taking the
        // lowest free projector number there (wall-swap plan); the phone or web can move it after.
        // Its seniority starts now (numbering clash plan); a member being re-added keeps its date.
        val room = svc.room.myRoom()
        val wall = Walls.nextFree(members(), room, except = unit)
        val joined = member(unit)?.joinedMs ?: System.currentTimeMillis()
        put(Keys.member(unit), m.copy(addr = addr, room = room, wall = wall, joinedMs = joined).encode(), "joined $unit")
        svc.cluster.reconfigure()
        wake.offer(Unit)
        val lost = o.optJSONArray("overwritten")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        return Json.obj("ok" to true, "unit_id" to unit, "name" to m.name, "overwritten" to lost)
    }

    /** Remove [unit] from the cluster (tombstone), tell it to leave, then change the secret. */
    fun remove(unit: String): Json.Obj {
        if (unit == unitId) return leave("removed itself").let { Json.obj("ok" to true, "result" to "this unit left the cluster") }
        if (!isMember(unit)) return Json.obj("ok" to false, "error" to "no member $unit")
        val addr = addrOf(unit)
        put(Keys.member(unit), null, "removed $unit")
        val told = addr?.let { Peers.request(it, "POST", "/api/cluster/leave", 4000, ByteArray(0)).ok } ?: false
        seen.remove(unit)
        svc.cluster.reconfigure()
        val rekey = rekey()
        return Json.obj("ok" to true, "unit_id" to unit, "told" to told, "rekey" to rekey)
    }

    /**
     * New cluster secret for the remaining members, so a removed unit can't sign any more. Only
     * when every member answers: one that misses it would be cut off (it can re-join later).
     */
    fun rekey(): String {
        val targets = others().map { it.unitId to addrOf(it.unitId) }
        if (targets.any { it.second == null || !online(it.first) }) return "skipped: not every member is online (POST /api/cluster/rekey later)"
        val secret = Identity.newSecret(rnd)
        val body = "secret $secret".toByteArray()
        val failed = targets.filter { (_, a) -> !Peers.request(a!!, "POST", "/api/cluster/rekey/apply", 4000, body, "text/plain").ok }
        if (failed.isNotEmpty()) return "partial: ${failed.joinToString(",") { it.first }} did not take the new secret (they keep the old one for 10 min)"
        applyRekey(secret, "local")
        return "ok"
    }

    @Synchronized
    fun applyRekey(secret: String, from: String): Boolean {
        if (!Identity.validSecret(secret)) return false
        identity = identity.rekey(secret, svc.showMs())
        saveIdentity()
        AgentLog.add("cluster: new secret from $from")
        return true
    }

    /** This unit becomes a cluster of one: new id and secret, its settings kept. */
    @Synchronized
    fun leave(why: String, block: Boolean = false): Identity {
        val left = identity.clusterId
        val keep = doc.entries().filter { !it.deleted && !it.key.startsWith(Keys.MEMBER) && it.key != Keys.FOUNDED &&
            !it.key.startsWith(io.github.bogdanr.polyorama.core.catalog.HomeHas.PREFIX) &&
            !it.key.startsWith(io.github.bogdanr.polyorama.core.assistant.KeyShare.PREFIX) }
        identity = Identity.create(rnd)
        saveIdentity()
        doc.clear()
        val out = keep.map { Entry(it.key, it.value, hlc.next(unitId)) } +
            Entry(Keys.FOUNDED, System.currentTimeMillis().toString(), hlc.next(unitId)) +
            Entry(Keys.member(unitId), selfMember(System.currentTimeMillis()).encode(), hlc.next(unitId))
        doc.mergeAll(out)
        saveDoc()
        seen.clear()
        svc.cluster.prefs.peers = emptyList()
        AgentLog.add("cluster: left ($why), now alone in ${identity.clusterId}")
        if (block) block(left)
        thread(name = "cluster-leave") { fire(doc.entries()); svc.cluster.reconfigure() }
        return identity
    }

    // ---- Sync loop ------------------------------------------------------------------------------

    /** Last online state announced per member (see [watchOnline]). */
    private val announced = ConcurrentHashMap<String, Boolean>()

    /**
     * Announce every online/offline change as a cluster `member` event. A link that drops sends
     * one at once, but [online] also ages out with [lastSeen]; without this, a client that
     * (re)connected in between (HA after a failover) would never hear the member went away.
     */
    private fun watchOnline() {
        for (m in others()) {
            val now = online(m.unitId)
            if (announced.put(m.unitId, now) != now) {
                Events.publishCluster(m.unitId, "member", Json.write(Json.obj("unit_id" to m.unitId, "online" to now)))
            }
        }
        announced.keys.retainAll(others().map { it.unitId }.toSet())
    }

    fun start() {
        thread(name = "cluster-online", isDaemon = true) {
            while (running) {
                try { watchOnline() } catch (e: Throwable) { AgentLog.add("cluster online: ${e.javaClass.simpleName}: ${e.message}") }
                Thread.sleep(5_000)
            }
        }
        thread(name = "cluster-sync", isDaemon = true) {
            Thread.sleep(3000)
            while (running) {
                try { round() } catch (e: Throwable) { AgentLog.add("cluster sync: ${e.javaClass.simpleName}: ${e.message}") }
                wake.poll(SYNC_S, TimeUnit.SECONDS)
                wake.clear()
            }
        }
    }

    fun stop() { running = false; wake.offer(Unit); pushPool.shutdownNow() }

    fun syncSoon() = wake.offer(Unit)

    private fun round() {
        touchSelf()
        legacy()
        val mine = doc.digest()
        for (m in others()) {
            val addr = addrOf(m.unitId) ?: continue
            val d = Peers.request(addr, "GET", "/api/cluster/digest", 3000)
            if (!d.ok) continue
            val o = runCatching { JSONObject(d.text) }.getOrNull() ?: continue
            if (o.optString("cluster_id") != identity.clusterId) continue
            lastSeen[m.unitId] = svc.showMs()
            if (o.optString("digest") == mine) continue
            exchange(addr, m.unitId)
        }
    }

    /** Full swap with one member: send ours, merge theirs (the reply). */
    private fun exchange(addr: String, unit: String) {
        val r = Peers.request(addr, "POST", "/api/cluster/sync?full=1", 8000, doc.encode().toByteArray(), "text/plain")
        if (r.ok) merge(ConfigDoc.decodeEntries(r.text), unit)
    }

    /** Pre-cluster peers: converge on the smallest claim, then end IP trust (C2.5). */
    private fun legacy() {
        val ips = svc.cluster.prefs.peers
        if (ips.isEmpty()) return
        var done = 0
        for (ip in ips) {
            val r = Peers.request(ip, "GET", "/api/cluster/claim", 3000)
            if (!r.ok) continue // offline, an old agent (404) or it doesn't list us (403)
            val (id, theirs) = Bundle.decode(r.text) ?: continue
            if (id.clusterId == identity.clusterId && id.secret == identity.secret) { done++; continue }
            if (Claim.of(id, theirs) < Claim.of(identity, doc)) { adopt(id, theirs, "legacy peer $ip"); done++ }
        }
        if (done == ips.size) {
            svc.cluster.prefs.peers = emptyList()
            AgentLog.add("cluster: legacy peers ${ips.joinToString(",")} share cluster ${identity.clusterId}; IP trust off")
            svc.cluster.reconfigure()
        }
    }

    // ---- Views ----------------------------------------------------------------------------------

    /** The document's value in canonical form (old members may still write a retired alias), else the default. */
    fun effectiveCluster(key: String): String? {
        val d = SettingsRegistry.byKey(key)
        val raw = doc.get(Keys.set(key))
        return (if (raw != null && d != null) d.normalize(raw) else raw) ?: d?.takeIf { it.scope != SettingScope.UNIT }?.default
    }

    fun membersJson(): List<Json.Obj> {
        val colors = members().map { it.room }.distinct().associateWith { r -> runCatching { svc.roomOrNull?.colors(r) }.getOrNull().orEmpty() }
        return members().map { m -> memberJson(m, colors[m.room]?.get(m.wall)) }
    }

    private fun memberJson(m: Member, color: Int?): Json.Obj =
        Json.obj("unit_id" to m.unitId, "name" to m.name, "wall" to m.wall, "room" to m.room, "addr" to (addrOf(m.unitId) ?: m.addr),
            "color" to io.github.bogdanr.polyorama.core.room.ProjectorColors.hex(color ?: io.github.bogdanr.polyorama.core.room.ProjectorColors.fallback(m.wall)),
            "self" to (m.unitId == unitId), "online" to online(m.unitId), "version" to m.version, "joined_ms" to m.joinedMs,
            "last_seen_ms" to (if (m.unitId == unitId) svc.showMs() else lastSeen[m.unitId] ?: svc.memberView.lastSeen(m.unitId)))

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
