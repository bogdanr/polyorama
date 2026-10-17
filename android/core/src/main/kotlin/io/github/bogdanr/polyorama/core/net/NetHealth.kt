package io.github.bogdanr.polyorama.core.net

import io.github.bogdanr.polyorama.core.remote.HelloNet

/**
 * This unit's own link (Wi-Fi, IP, router) as the agent reads it. Unknown values are null.
 */
data class Link(
    val connected: Boolean,
    val hasIp: Boolean,
    val ssid: String? = null,
    val bssid: String? = null,
    val rssi: Int? = null,
    val freqMhz: Int? = null,
    val linkMbps: Int? = null,
    val ip: String? = null,
    val gateway: String? = null,
) {
    val band: String? get() = freqMhz?.let { if (it >= 5900) "6 GHz" else if (it >= 4900) "5 GHz" else "2.4 GHz" }
}

/** How this unit sees its own link, worst first after [OK]. [id] goes on the wire and the API. */
enum class SelfState(val id: String) {
    OK("ok"), NO_WIFI("no_wifi"), NO_IP("no_ip"), NO_ROUTER("no_router"), ISOLATED("isolated"), SLOW("slow");

    companion object {
        fun of(id: String?) = values().firstOrNull { it.id == id } ?: OK
    }
}

/** How this unit sees one other wall. */
enum class PeerState(val id: String) {
    UNKNOWN("unknown"), OK("ok"), ASLEEP("asleep"), SLOW("slow"), FROZEN("frozen"), SILENT("silent"), LOST("lost");

    /** Shown on the wall (after the hysteresis that leads here) and opens an incident. */
    val problem get() = this == SLOW || this == FROZEN || this == SILENT || this == LOST
}

/** Why a wall came back: it never went away (network), its agent restarted, or the unit rebooted. */
enum class Cause(val id: String) { NETWORK("network"), APP_RESTART("app_restart"), REBOOT("reboot"), UNKNOWN("unknown") }

/**
 * One problem from start to end (plan 1.7). Times are shared show ms, so the incidents of
 * several walls line up. [wall] is this unit's wall for its own link, else the peer's.
 */
data class Incident(
    val startMs: Long,
    val self: Boolean,
    val wall: Int,
    val name: String,
    var kind: String,
    var endMs: Long = 0,
    var cause: Cause? = null,
    val rssi: Int? = null,
    val freqMhz: Int? = null,
    val bssid: String? = null,
    val gwRttMs: Int? = null,
    val gwLossPct: Int? = null,
    val simulated: Boolean = false,
) {
    val open get() = endMs == 0L
    fun durationMs(nowShowMs: Long) = (if (open) nowShowMs else endMs) - startMs
}

/** Lifetime network counters (key=value text, unknown keys ignored: safe to extend). */
data class NetCounters(
    var sinceMs: Long = 0,
    /** This unit lost Wi-Fi / IP / router / every peer for longer than the show delay. */
    var linkDrops: Long = 0,
    /** Another wall went silent or lost (this unit's view). */
    var peerDrops: Long = 0,
    /** Gaps shorter than the show delay: counted, never drawn. */
    var blips: Long = 0,
    /** Time this unit's own link was down (ms). */
    var downMs: Long = 0,
    var gwProbes: Long = 0,
    var gwFail: Long = 0,
    var cmdFail: Long = 0,
) {
    fun toText() = "since_ms=$sinceMs\nlink_drops=$linkDrops\npeer_drops=$peerDrops\nblips=$blips\n" +
        "down_ms=$downMs\ngw_probes=$gwProbes\ngw_fail=$gwFail\ncmd_fail=$cmdFail\n"

    companion object {
        fun fromText(t: String): NetCounters {
            val m = t.lineSequence().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
            fun l(k: String) = m[k]?.toLongOrNull() ?: 0L
            return NetCounters(l("since_ms"), l("link_drops"), l("peer_drops"), l("blips"), l("down_ms"), l("gw_probes"), l("gw_fail"), l("cmd_fail"))
        }
    }
}

/**
 * Connection diagnostics without I/O (plan connection-diagnostics v1, phase 1). The agent feeds
 * it the Hellos it hears, its own link, router probes and peer command results, and calls [tick]
 * about once a second; it answers what is wrong, in priority order, with hysteresis:
 *
 *  - a wall is SILENT after [Config.showAfterMs] without a Hello and LOST after [Config.lostAfterMs];
 *    shorter gaps are only counted ([NetCounters.blips]);
 *  - SLOW = round trip or loss over the limits for [Config.slowForMs];
 *  - FROZEN = Hellos arrive but its HTTP API doesn't answer;
 *  - ASLEEP = its last Hello said standby: silence is expected then, never a problem;
 *  - when it comes back, its uptime and agent age tell a reboot, an app restart or a network gap.
 *
 * This unit's own view comes first (Wi-Fi lost, no IP, router not answering, every wall silent,
 * slow router): then the other walls' silence is this unit's problem, not theirs.
 *
 * Times: `nowMs` monotonic (gaps, rates), `showMs` shared show time (incident records).
 * Thread-safe: every public call is synchronized.
 */
class NetHealth(selfWall: Int, private val cfg: Config = Config(), startMs: Long = 0) {
    data class Config(
        val showAfterMs: Long = 5_000,
        val lostAfterMs: Long = 15_000,
        val blipMs: Long = 2_500,
        val slowRttMs: Int = 300,
        val slowLossPct: Int = 20,
        val slowForMs: Long = 10_000,
        val gwSlowMs: Int = 200,
        val gwDownFails: Int = 3,
        val frozenFails: Int = 2,
        val frozenWindowMs: Long = 30_000,
        val backHoldMs: Long = 30_000,
        val lossWindowMs: Long = 20_000,
        val startGraceMs: Long = 15_000,
        val maxIncidents: Int = 200,
    )

    data class Member(val wall: Int, val name: String, val unit: String = "")

    /** A wall that just came back: shown as "Wall 2 back · 1:12 · reboot" until [untilMs]. */
    data class Back(val cause: Cause, val downMs: Long, val untilMs: Long)

    data class PeerView(
        val wall: Int,
        val name: String,
        val unit: String,
        val state: PeerState,
        /** How long the current problem lasts (from the last Hello), 0 when fine. */
        val forMs: Long,
        val lastHelloAgoMs: Long?,
        val rttMs: Int?,
        val lossPct: Int?,
        val cmdFails: Int,
        val lastFail: String?,
        val awake: Boolean,
        /** The peer's own diagnosis, from its last Hello ("ok" for older builds). */
        val peerSelf: SelfState,
        val back: Back?,
        /** Its problem is past the hysteresis and recorded: shown on the wall. */
        val incident: Boolean = false,
    )

    enum class Kind(val id: String, val down: Boolean) {
        NO_WIFI("no_wifi", true), NO_IP("no_ip", true), NO_ROUTER("no_router", true), ISOLATED("isolated", true),
        PEER_LOST("peer_lost", true), PEER_SILENT("peer_silent", true), PEER_FROZEN("peer_frozen", true),
        PEER_SLOW("peer_slow", false), SLOW("slow", false), PEER_BACK("peer_back", false),
    }

    /** The headline: the worst thing now. [wall] = the wall it is about. */
    data class Problem(val kind: Kind, val wall: Int, val name: String, val forMs: Long, val cause: Cause? = null)

    data class Snapshot(
        val selfWall: Int,
        val self: SelfState,
        val selfForMs: Long,
        val link: Link?,
        val gwRttMs: Int?,
        val gwLossPct: Int?,
        val gwOk: Boolean?,
        val peers: List<PeerView>,
        val problem: Problem?,
        /** Every current problem, worst first ([problem] is the first). */
        val problems: List<Problem>,
        val counters: NetCounters,
        val open: List<Incident>,
        val simulating: Boolean,
    )

    sealed class Change {
        data class Opened(val incident: Incident) : Change()
        data class Closed(val incident: Incident) : Change()
    }

    private class Peer(val wall: Int, val addedAt: Long, val fake: Boolean = false) {
        var name = ""
        var unit = ""
        var lastHello = -1L
        var awake = true
        var windowStart = -1L
        val arrivals = ArrayDeque<Long>()
        var rtt = -1.0
        var theirT = -1L
        var theirAt = -1L
        var upS = -1L
        var ageS = -1L
        var self = SelfState.OK
        /** Uptime / age when the current problem began, to classify the comeback. */
        var upAtGap = -1L
        var ageAtGap = -1L
        var gapAt = -1L
        var cmdFails = 0
        var lastFailAt = -1L
        var lastFail: String? = null
        var lastOkAt = -1L
        var slowSince = -1L
        var state = PeerState.UNKNOWN
        var incident: Incident? = null
        var back: Back? = null
    }

    private class Sim(val kind: String, val wall: Int, val startMs: Long, val untilMs: Long)

    var selfWall = selfWall
        @Synchronized set

    private val t0 = startMs
    private val peers = LinkedHashMap<Int, Peer>()
    private var link: Link? = null
    private val gw = ArrayDeque<Int>() // rtt ms, -1 = no answer; last 20
    private var gwFailRun = 0
    private var selfRaw = SelfState.OK
    private var selfRawSince = startMs
    private var self = SelfState.OK
    private var selfSince = startMs
    private var selfIncident: Incident? = null
    private var lastTick = startMs
    private var sim: Sim? = null
    /** The simulation that ended in this tick: its comeback is classified like it said. */
    private var endedSim: Sim? = null
    /** When this unit's own link last came back (peers' silence before that was ours). */
    private var selfUpSince = startMs
    private val log = ArrayDeque<Incident>()
    private val changes = ArrayList<Change>()
    var counters = NetCounters()
        private set

    // ---- Inputs ---------------------------------------------------------------------------------

    @Synchronized
    fun setCounters(c: NetCounters) { counters = c.copy() }

    /** Incidents from a previous run, oldest first (only closed ones are kept). */
    @Synchronized
    fun restore(list: List<Incident>) {
        log.clear()
        list.filter { !it.open }.takeLast(cfg.maxIncidents).forEach { log.addLast(it) }
    }

    /** The cluster's members (this unit included or not: it is skipped). */
    @Synchronized
    fun setMembers(list: List<Member>, nowMs: Long) {
        val walls = list.filter { it.wall != selfWall }.associateBy { it.wall }
        // A stand-in wall for a simulation on a unit alone stays until its comeback has shown.
        peers.entries.removeIf { (w, p) -> w !in walls && !(p.fake && (sim?.wall == w || p.back != null)) }
        for ((w, m) in walls) {
            val p = peers.getOrPut(w) { Peer(w, nowMs) }
            p.name = m.name
            p.unit = m.unit
        }
    }

    /** A Hello from [wall], received at [nowMs]. */
    @Synchronized
    fun onHello(wall: Int, awake: Boolean, net: HelloNet?, nowMs: Long) {
        val p = peers[wall] ?: return
        if (p.lastHello >= 0) {
            val gap = nowMs - p.lastHello
            if (gap > cfg.blipMs && gap <= cfg.showAfterMs && p.incident == null && !simulated(wall, nowMs)) counters.blips++
            if (gap > cfg.showAfterMs) p.windowStart = nowMs // a fresh loss window after a gap
        }
        if (p.windowStart < 0) p.windowStart = nowMs
        p.lastHello = nowMs
        p.awake = awake
        p.arrivals.addLast(nowMs)
        while (p.arrivals.isNotEmpty() && nowMs - p.arrivals.first() > cfg.lossWindowMs) p.arrivals.removeFirst()
        if (net != null) {
            p.theirT = net.t
            p.theirAt = nowMs
            p.upS = net.upS
            p.ageS = net.ageS
            p.self = SelfState.of(net.self)
            net.echoes.firstOrNull { it.wall == selfWall }?.let { e ->
                val r = nowMs - e.t - e.heldMs
                if (r in 0..10_000) p.rtt = if (p.rtt < 0) r.toDouble() else p.rtt * 0.8 + r * 0.2
            }
        }
    }

    /** What to put on this unit's next Hello. */
    @Synchronized
    fun helloNet(nowMs: Long, upS: Long, ageS: Long): HelloNet = HelloNet(
        t = nowMs, upS = upS, ageS = ageS, self = self.id,
        echoes = peers.values.filter { it.theirAt >= 0 && nowMs - it.theirAt <= cfg.showAfterMs }
            .map { HelloNet.Echo(it.wall, it.theirT, nowMs - it.theirAt) },
    )

    /** An HTTP call to [wall]'s agent: answered (any status) or not ([what] = the call). */
    @Synchronized
    fun onCommand(wall: Int, answered: Boolean, what: String, nowMs: Long) {
        val p = peers[wall] ?: return
        if (answered) {
            p.cmdFails = 0
            p.lastOkAt = nowMs
        } else {
            p.cmdFails++
            p.lastFailAt = nowMs
            p.lastFail = what
            counters.cmdFail++
        }
    }

    @Synchronized
    fun setLink(l: Link) { link = l }

    /** One router probe: round trip in ms, or null = no answer. */
    @Synchronized
    fun onGateway(rttMs: Int?) {
        gw.addLast(rttMs ?: -1)
        while (gw.size > 20) gw.removeFirst()
        counters.gwProbes++
        if (rttMs == null) { counters.gwFail++; gwFailRun++ } else gwFailRun = 0
    }

    /**
     * Pretend [kind] for [seconds] (plan 3.6), to tune the look without breaking Wi-Fi. Peer kinds
     * (`silent`, `frozen`, `peer_slow`, `reboot`) apply to [wall] (default: the first other wall).
     * Simulated incidents are flagged, never counted. [kind] `off` ends a simulation.
     */
    @Synchronized
    fun simulate(kind: String, wall: Int?, seconds: Int, nowMs: Long): String? {
        if (kind == "off") { sim = null; return null }
        if (kind !in SIM_KINDS) return "kind=${SIM_KINDS.joinToString("|")}|off"
        val w = wall ?: peers.keys.firstOrNull() ?: (selfWall + 1)
        if (kind in PEER_SIMS && w == selfWall) return "wall $w is this unit"
        if (kind in PEER_SIMS && w !in peers) peers[w] = Peer(w, nowMs, fake = true).also { it.lastHello = nowMs }
        sim = Sim(kind, w, nowMs, nowMs + seconds.coerceIn(5, 600) * 1000L)
        return null
    }

    // ---- Evaluation -----------------------------------------------------------------------------

    /** Re-evaluate; returns incidents opened and closed since the last call. */
    @Synchronized
    fun tick(nowMs: Long, showMs: Long): List<Change> {
        val dt = (nowMs - lastTick).coerceIn(0, 10_000)
        lastTick = nowMs
        sim?.let { s -> if (nowMs >= s.untilMs) { sim = null; endedSim = s; endSim(s, nowMs) } }

        // Own link first.
        val raw = selfRawNow(nowMs)
        if (raw != selfRaw) { selfRaw = raw; selfRawSince = nowMs }
        val delay = if (raw == SelfState.SLOW) cfg.slowForMs else cfg.showAfterMs
        val shown = if (raw == SelfState.OK || nowMs - selfRawSince >= delay) raw else self
        if (shown != self) {
            if (self.down() && !shown.down()) selfUpSince = nowMs
            self = shown
            selfSince = if (shown == SelfState.OK) nowMs else selfRawSince
        }
        val simSelf = sim?.kind in SELF_SIMS
        if (self != SelfState.OK) {
            if (self.down() && !simSelf) counters.downMs += dt
            val inc = selfIncident
            if (inc == null) {
                val l = link
                val i = Incident(showMs - (nowMs - selfSince), true, selfWall, "", self.id,
                    rssi = l?.rssi, freqMhz = l?.freqMhz, bssid = l?.bssid, gwRttMs = gwRtt(), gwLossPct = gwLoss(),
                    simulated = simSelf)
                selfIncident = i
                if (!i.simulated && self.down()) counters.linkDrops++
                changes += Change.Opened(i.copy())
            } else if (severity(self) > severity(SelfState.of(inc.kind))) inc.kind = self.id
        } else selfIncident?.let { close(it, showMs, Cause.NETWORK); selfIncident = null }

        // Then every other wall.
        val selfDown = self.down()
        // Just back on the network: give the other walls a moment to be heard again.
        val settled = !selfDown && nowMs - selfUpSince >= cfg.showAfterMs
        for (p in peers.values) {
            val st = peerState(p, nowMs)
            val was = p.state
            if (st.problem && !was.problem) {
                // The problem began at the last Hello: remember who it was then.
                p.upAtGap = p.upS; p.ageAtGap = p.ageS; p.gapAt = nowMs
                p.back = null
            }
            p.state = st
            val inc = p.incident
            if (st.problem && !selfDown) {
                if (inc == null && settled) {
                    val sim = simulated(p.wall, nowMs)
                    val l = link
                    val i = Incident(showMs - problemFor(p, nowMs), false, p.wall, p.name, st.id,
                        rssi = l?.rssi, freqMhz = l?.freqMhz, bssid = l?.bssid, gwRttMs = gwRtt(), gwLossPct = gwLoss(), simulated = sim)
                    p.incident = i
                    if (!sim && (st == PeerState.SILENT || st == PeerState.LOST)) counters.peerDrops++
                    changes += Change.Opened(i.copy())
                } else if (inc != null && st.ordinal > PeerState.values().first { it.id == inc.kind }.ordinal) inc.kind = st.id
            } else if (!st.problem && inc != null) {
                val cause = comeback(p)
                val down = showMs - inc.startMs
                close(inc, showMs, cause)
                p.incident = null
                if (st == PeerState.OK || st == PeerState.ASLEEP) p.back = Back(cause, down, nowMs + cfg.backHoldMs)
            } else if (selfDown && inc != null) {
                // This unit lost its own link: the peer's silence is ours; that incident ends here.
                close(inc, showMs, Cause.UNKNOWN)
                p.incident = null
            }
            p.back?.let { if (nowMs >= it.untilMs) p.back = null }
        }
        endedSim = null
        peers.entries.removeIf { (w, p) -> p.fake && sim?.wall != w && p.back == null && p.incident == null }
        val out = changes.toList()
        changes.clear()
        return out
    }

    @Synchronized
    fun snapshot(nowMs: Long): Snapshot {
        val pv = peers.values.sortedBy { it.wall }.map { p ->
            PeerView(
                wall = p.wall, name = p.name, unit = p.unit, state = p.state,
                forMs = if (p.state.problem) problemFor(p, nowMs) else 0,
                lastHelloAgoMs = if (p.lastHello < 0) null else nowMs - p.lastHello,
                rttMs = if (p.rtt < 0 || p.state == PeerState.SILENT || p.state == PeerState.LOST) null else Math.round(p.rtt).toInt(),
                lossPct = loss(p, nowMs),
                cmdFails = p.cmdFails, lastFail = p.lastFail, awake = p.awake, peerSelf = p.self, back = p.back,
                incident = p.incident != null,
            )
        }
        val probs = problems(pv, nowMs)
        return Snapshot(
            selfWall = selfWall, self = self, selfForMs = if (self == SelfState.OK) 0 else nowMs - selfSince,
            link = link, gwRttMs = gwRtt(), gwLossPct = gwLoss(), gwOk = if (gw.isEmpty()) null else gw.last() >= 0,
            peers = pv, problem = probs.firstOrNull(), problems = probs, counters = counters.copy(),
            open = (listOfNotNull(selfIncident) + peers.values.mapNotNull { it.incident }).map { it.copy() },
            simulating = sim != null,
        )
    }

    /** Closed incidents, newest first (open ones are in [Snapshot.open]). */
    @Synchronized
    fun incidents(limit: Int = cfg.maxIncidents): List<Incident> = log.reversed().take(limit).map { it.copy() }

    // ---- Internals ------------------------------------------------------------------------------

    private fun SelfState.down() = this == SelfState.NO_WIFI || this == SelfState.NO_IP || this == SelfState.NO_ROUTER || this == SelfState.ISOLATED

    private fun severity(s: SelfState) = when (s) {
        SelfState.OK -> 0; SelfState.SLOW -> 1; SelfState.ISOLATED -> 2; SelfState.NO_ROUTER -> 3; SelfState.NO_IP -> 4; SelfState.NO_WIFI -> 5
    }

    private fun selfRawNow(nowMs: Long): SelfState {
        sim?.let { s ->
            when (s.kind) {
                "wifi" -> return SelfState.NO_WIFI
                "router" -> return SelfState.NO_ROUTER
                "isolated" -> return SelfState.ISOLATED
                "slow" -> return SelfState.SLOW
                else -> {}
            }
        }
        val l = link
        if (l != null && !l.connected) return SelfState.NO_WIFI
        if (l != null && !l.hasIp) return SelfState.NO_IP
        if (gwFailRun >= cfg.gwDownFails) return SelfState.NO_ROUTER
        // Every other (awake) wall silent while the router answers: this unit can't reach them.
        // With one other wall it could be either side: that wall's own state says it then.
        val expected = peers.values.filter { !(it.lastHello >= 0 && !it.awake) && !simulated(it.wall, nowMs) }
        if (expected.size >= 2 && expected.all { gap(it, nowMs) > cfg.lostAfterMs }) return SelfState.ISOLATED
        val r = gwRtt()
        val loss = gwLoss()
        if (gw.size >= 5 && ((r != null && r > cfg.gwSlowMs) || (loss != null && loss > cfg.slowLossPct))) return SelfState.SLOW
        return SelfState.OK
    }

    private fun simulated(wall: Int, nowMs: Long) = sim?.let { it.wall == wall && it.kind in PEER_SIMS && nowMs < it.untilMs } == true

    /** ms since the last sign of life (or since it was added / since start, if never heard). */
    private fun gap(p: Peer, nowMs: Long): Long {
        sim?.let { s -> if (s.wall == p.wall && (s.kind == "silent" || s.kind == "reboot")) return nowMs - s.startMs + cfg.blipMs }
        if (p.fake) return 0
        return if (p.lastHello >= 0) nowMs - p.lastHello else nowMs - maxOf(p.addedAt, t0)
    }

    private fun problemFor(p: Peer, nowMs: Long): Long = when (p.state) {
        PeerState.SILENT, PeerState.LOST -> gap(p, nowMs)
        PeerState.SLOW -> if (p.slowSince >= 0) nowMs - p.slowSince else 0
        PeerState.FROZEN -> if (p.gapAt >= 0) nowMs - p.gapAt else 0
        else -> 0
    }

    private fun peerState(p: Peer, nowMs: Long): PeerState {
        val s = sim?.takeIf { it.wall == p.wall && it.kind in PEER_SIMS }
        if (p.fake && s == null) return PeerState.OK
        val g = gap(p, nowMs)
        if (s == null && p.lastHello >= 0 && !p.awake) return PeerState.ASLEEP
        if (p.lastHello < 0 && s == null && nowMs - maxOf(p.addedAt, t0) < cfg.startGraceMs) return PeerState.UNKNOWN
        if (g > cfg.lostAfterMs) return PeerState.LOST
        if (g > cfg.showAfterMs) return PeerState.SILENT
        if (s?.kind == "frozen" ||
            (p.cmdFails >= cfg.frozenFails && p.lastFailAt > p.lastOkAt && nowMs - p.lastFailAt < cfg.frozenWindowMs)) return PeerState.FROZEN
        val slowNow = s?.kind == "peer_slow" ||
            (p.rtt > cfg.slowRttMs) || ((loss(p, nowMs) ?: 0) > cfg.slowLossPct)
        if (slowNow) {
            if (p.slowSince < 0) p.slowSince = nowMs
            if (s != null || nowMs - p.slowSince >= cfg.slowForMs) return PeerState.SLOW
        } else p.slowSince = -1
        return PeerState.OK
    }

    private fun loss(p: Peer, nowMs: Long): Int? {
        if (sim?.let { it.wall == p.wall && it.kind == "peer_slow" } == true) return 35
        if (p.windowStart < 0) return null
        val span = minOf(cfg.lossWindowMs, nowMs - p.windowStart)
        if (span < 5_000) return null
        val expected = span / 1000.0
        val got = p.arrivals.count { nowMs - it <= span }
        return (100 * (1 - got / expected)).coerceIn(0.0, 100.0).toInt()
    }

    private fun gwRtt(): Int? {
        sim?.let { if (it.kind == "slow") return 260 }
        val ok = gw.filter { it >= 0 }
        return if (ok.isEmpty()) null else ok.takeLast(5).average().toInt()
    }

    private fun gwLoss(): Int? {
        sim?.let { if (it.kind == "router") return 100 }
        return if (gw.size < 3) null else 100 * gw.count { it < 0 } / gw.size
    }

    /** The comeback: a smaller uptime = reboot, a younger agent = app restart, else network. */
    private fun comeback(p: Peer): Cause {
        (sim ?: endedSim)?.let { s -> if (s.wall == p.wall && s.kind == "reboot") return Cause.REBOOT }
        if (p.fake) return Cause.NETWORK
        if (p.upAtGap < 0 || p.upS < 0) return if (p.upS < 0) Cause.UNKNOWN else Cause.NETWORK
        if (p.upS < p.upAtGap) return Cause.REBOOT
        if (p.ageAtGap >= 0 && p.ageS < p.ageAtGap) return Cause.APP_RESTART
        return Cause.NETWORK
    }

    /** A stand-in wall "answers" when its simulated silence ends, so the comeback shows. */
    private fun endSim(s: Sim, nowMs: Long) {
        peers[s.wall]?.let { p -> if (p.fake) p.lastHello = nowMs }
    }

    private fun close(i: Incident, showMs: Long, cause: Cause) {
        i.endMs = maxOf(showMs, i.startMs + 1)
        i.cause = cause
        if (!i.simulated) {
            log.addLast(i.copy())
            while (log.size > cfg.maxIncidents) log.removeFirst()
        }
        changes += Change.Closed(i.copy())
    }

    private fun problems(pv: List<PeerView>, nowMs: Long): List<Problem> {
        val out = ArrayList<Problem>()
        val selfFor = nowMs - selfSince
        when (self) {
            SelfState.NO_WIFI -> out += Problem(Kind.NO_WIFI, selfWall, "", selfFor)
            SelfState.NO_IP -> out += Problem(Kind.NO_IP, selfWall, "", selfFor)
            SelfState.NO_ROUTER -> out += Problem(Kind.NO_ROUTER, selfWall, "", selfFor)
            SelfState.ISOLATED -> out += Problem(Kind.ISOLATED, selfWall, "", selfFor)
            else -> {}
        }
        if (!self.down()) {
            val byState = pv.filter { it.state.problem && it.incident }.sortedWith(compareByDescending<PeerView> { it.state.ordinal }.thenByDescending { it.forMs })
            for (p in byState) out += Problem(when (p.state) {
                PeerState.LOST -> Kind.PEER_LOST
                PeerState.SILENT -> Kind.PEER_SILENT
                PeerState.FROZEN -> Kind.PEER_FROZEN
                else -> Kind.PEER_SLOW
            }, p.wall, p.name, p.forMs)
        }
        if (self == SelfState.SLOW) out += Problem(Kind.SLOW, selfWall, "", selfFor)
        for (p in pv) p.back?.let { b -> if (!p.state.problem) out += Problem(Kind.PEER_BACK, p.wall, p.name, b.downMs, b.cause) }
        return out
    }

    companion object {
        val SELF_SIMS = setOf("wifi", "router", "isolated", "slow")
        val PEER_SIMS = setOf("silent", "frozen", "peer_slow", "reboot")
        val SIM_KINDS = SELF_SIMS + PEER_SIMS
    }
}
