package io.github.bogdanr.polyorama.agent

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * Live events for `GET /api/events` (Server-Sent Events, plan web-ui v1 W2.3), consumed by the
 * web UI and the Home Assistant integration. Publishing never blocks: a client that falls more
 * than [QUEUE] events behind is dropped and reconnects (SSE clients do that on their own, and
 * `Last-Event-ID` is not replayed: the first event after a connect is a full `status`).
 *
 * Event types: `telemetry` (every sample), `power` (interactive/lamp changed), `alarm` (level
 * changed), `guard` (guard state ok|problem changed), `launcher` (settings changed), `key` (a remote key went down
 * on this wall), `pairing` (a code is shown / was used), `settings` (cluster or unit settings
 * changed), `presets`, `members` (cluster membership changed), `bluetooth` (scan results, pairing
 * progress, a device came or went, a MIDI key: `{"what":"found"|"state"|"scan"|"link"|"key"|"adapter",…}`).
 *
 * Two scopes (cluster plan v1 C4.3): `local` clients get this unit's events with their data as
 * is; `cluster` clients (`?scope=cluster`) get this unit's events and every member's (relayed by
 * [MemberView]) as `{"unit_id":"…","data":{…}}`, plus `member` events (online/offline).
 *
 * On connect a client first gets the current state (status, telemetry, kinect; in the cluster scope
 * every member's kept state), then `ready`: what comes after it is a change (web load plan WL1: the
 * web reloaded everything for the replayed events). `?skip=net,kinect` leaves types out,
 * `?only=status,telemetry` takes just those.
 */
object Events {
    private const val QUEUE = 128
    const val MAX_CLIENTS = 12

    /**
     * [only]: the event types this client takes (null = all); [skip]: types it leaves out
     * (`?only=status,telemetry` / `?skip=net,kinect`, web load plan WL1). `ready` always comes.
     */
    class Sub(val cluster: Boolean, val skip: Set<String> = emptySet(), val only: Set<String>? = null) {
        val q = LinkedBlockingQueue<String>(QUEUE)
        @Volatile var dropped = false
        fun wants(type: String) = type == "ready" || ((only == null || type in only) && type !in skip)
    }

    private val subs = CopyOnWriteArrayList<Sub>()
    private val seq = AtomicLong()

    /** This unit's id, for the cluster scope. */
    @Volatile var selfUnit = ""

    val clients get() = subs.size

    fun subscribe(cluster: Boolean = false, skip: Set<String> = emptySet(), only: Set<String>? = null): Sub? {
        if (subs.size >= MAX_CLIENTS) return null
        return Sub(cluster, skip, only).also { subs += it }
    }

    /** `net,kinect` -> the set (only plain type names); null when the argument is absent. */
    fun typesOf(q: String?): Set<String>? =
        q?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '_' } }?.toSet()

    fun unsubscribe(s: Sub) { subs -= s }

    private fun offer(s: Sub, frame: String) {
        if (!s.q.offer(frame)) { s.dropped = true; subs -= s }
    }

    /** [data] is one JSON object (no newlines: Json.write never emits raw ones). */
    fun publish(type: String, data: String) {
        if (subs.isEmpty()) return
        var local: String? = null
        var wrapped: String? = null
        for (s in subs) {
            if (!s.wants(type)) continue
            if (s.cluster) offer(s, wrapped ?: frame(type, wrap(selfUnit, data)).also { wrapped = it })
            else offer(s, local ?: frame(type, data).also { local = it })
        }
    }

    /** An event of member [unit] (or about it): cluster-scope clients only. */
    fun publishCluster(unit: String, type: String, data: String) {
        if (subs.none { it.cluster }) return
        val f = frame(type, wrap(unit, data))
        for (s in subs) if (s.cluster && s.wants(type)) offer(s, f)
    }

    fun wrap(unit: String, data: String) = "{\"unit_id\":${Json.quote(unit)},\"data\":${data.ifEmpty { "null" }}}"

    fun frame(type: String, data: String) = "id: ${seq.incrementAndGet()}\nevent: $type\ndata: $data\n\n"
}
