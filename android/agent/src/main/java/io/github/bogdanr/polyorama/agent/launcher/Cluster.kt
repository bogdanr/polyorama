package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.Msg
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.RemoteNode
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketException
import kotlin.concurrent.thread

/**
 * The launcher's share of the cluster (launcher plan L5, 4.3-4.4), hosted by the agent service so
 * it keeps running while the launcher is in the background or the unit sleeps:
 *
 *  - one [RemoteNode] (core) fed with the keys this unit hears, the peers' datagrams and a 1 s tick;
 *  - UDP datagrams on [PORT], unicast to every configured peer (each key twice, the second copy
 *    ~15 ms later: Wi-Fi drops come in bursts);
 *  - [Listener]s on the main thread get the replicated state and, on the active wall, the effects.
 *
 * Time is the agent's shared show time ([showMs]) so presses from different units compare.
 */
class Cluster(private val ctx: Context, private val showMs: () -> Long) {
    companion object {
        const val PORT = 8401
    }

    fun interface Listener {
        fun onUpdate(state: UiState, effects: List<Effect>)
    }

    val prefs = LauncherPrefs(ctx)
    private val main = Handler(Looper.getMainLooper())
    private val pm = ctx.getSystemService(PowerManager::class.java)
    private val lock = Any()
    private val listeners = LinkedHashSet<Listener>()
    @Volatile private var running = true
    private var socket: DatagramSocket? = null
    @Volatile private var peerAddrs: List<InetAddress> = emptyList()

    /**
     * Where the other walls are: the cluster members' addresses once the cluster store runs
     * (cluster plan C2.3, they follow DHCP), the old hand-typed list before that.
     */
    @Volatile var peerSource: () -> List<String> = { prefs.peers }

    /** The room's reading order and its ceiling/floor projectors (room plan v7, S6), by number. */
    @Volatile private var roomOrder: Pair<List<Int>, Set<Int>> = emptyList<Int>() to emptySet()

    /** A projector points at the floor (room plan v7): floor-only items appear (menu plan v6). */
    @Volatile var floor = false
        private set

    /** A camera (Kinect) is there now: camera-only items are not dimmed. Set by the agent. */
    @Volatile var kinectSource: () -> Boolean = { false }
    /** Another wall has the camera (Pong opens there, plan kinect-pong-game v4 4.4). Set by the agent. */
    @Volatile var pongElsewhere: () -> Boolean = { false }
    /** The adult section is unlocked for this boot (adult plan v2): its row shows. Set by the agent. */
    @Volatile var adultOpen: () -> Boolean = { false }

    /**
     * Connection diagnostics (plan connection-diagnostics v1, 1.3): every Hello heard, on the rx
     * thread, and the link facts to put on this unit's next Hello. Set by the agent.
     */
    @Volatile var onHello: ((Msg.Hello) -> Unit)? = null
    @Volatile var helloNet: (() -> io.github.bogdanr.polyorama.core.remote.HelloNet?)? = null

    /** This unit's menu for the room as it is now (menu plan v8). */
    fun layout(): Layout = Tiles.layout(prefs, floor, kinectSource(), pongElsewhere(), adultOpen(),
        headband = io.github.bogdanr.polyorama.agent.AgentService.instance?.let { it.bluetooth.headbands().isNotEmpty() || it.muse.demo } ?: false,
        hide = hidden())

    /** Menu faces still in test (Tastez until its pack is released, plan typing-v1). Set by the agent. */
    @Volatile var hidden: () -> Set<String> = { emptySet() }

    var node: RemoteNode = build(false)
        private set

    /** Datagrams in and out, for the status page. */
    @Volatile var rx = 0L
        private set
    @Volatile var tx = 0L
        private set

    /** The fade before the lamp-off, whatever got stored ([SettingsRegistry.fitIdle]). */
    private fun idleMs(): Long = io.github.bogdanr.polyorama.core.cluster.SettingsRegistry.fitIdle(
        prefs.idleMin, runCatching { io.github.bogdanr.polyorama.agent.AgentService.instance?.settings?.effective("standby_idle_min") }.getOrNull()) * 60_000L

    private fun build(peers: Boolean) = RemoteNode(prefs.wall, layout()).also { n ->
        n.cluster = peers
        n.idleMs = idleMs()
        n.order = roomOrder.first
        n.aside = roomOrder.second
        n.screenInFront = { io.github.bogdanr.polyorama.agent.KeyBus.takesRemote }
    }

    /**
     * The room changed: the remote's wall order follows it, and the menu gains or loses the
     * floor items (no rebuild, the state stays).
     */
    fun setRoom(order: List<Int>, aside: Set<Int>, floor: Boolean) {
        if (roomOrder == (order to aside) && this.floor == floor) return
        roomOrder = order to aside
        this.floor = floor
        exec { node.order = order; node.aside = aside; node.relayout(layout()); RemoteNode.Out(changed = true) }
    }

    /** Apps were added or removed, or the bar moved: the menu re-lays out at once. */
    fun relayout() = exec { node.relayout(layout()) }

    fun start() {
        reconfigure()
        thread(name = "cluster-rx", isDaemon = true) { rxLoop() }
        thread(name = "cluster-tick", isDaemon = true) {
            while (running) {
                try {
                    tick()
                } catch (e: Throwable) {
                    AgentLog.add("cluster tick: ${e.javaClass.simpleName}: ${e.message}")
                }
                Thread.sleep(1000)
            }
        }
    }

    fun stop() {
        running = false
        socket?.close()
    }

    /** Settings or members changed: rebuild the node (keeps the state if the wall stays the same). */
    @Synchronized
    fun reconfigure() {
        val list = peerSource()
        val addrs = list.mapNotNull { s -> runCatching { InetAddress.getByName(s) }.getOrNull() }
        val same = synchronized(lock) {
            val old = node
            val same = old.wall == prefs.wall && old.cluster == addrs.isNotEmpty() &&
                old.idleMs == idleMs() && addrs == peerAddrs
            if (!same) {
                node = build(addrs.isNotEmpty())
                if (old.wall == node.wall) node.adopt(old)
                peerAddrs = addrs
            }
            same
        }
        // Display/idle/language/bar changes don't rebuild the node, but the launcher redraws on them.
        if (same) { synchronized(lock) { node.relayout(layout()) }; publish(RemoteNode.Out(changed = true)); return }
        AgentLog.add("launcher: wall ${prefs.wall}, " +
            "display ${prefs.display.name.lowercase()}, peers ${list.ifEmpty { listOf("none") }.joinToString(",")}")
        publish(RemoteNode.Out(changed = true))
    }

    fun addListener(l: Listener) {
        synchronized(listeners) { listeners += l }
        main.post { l.onUpdate(node.state, emptyList()) }
    }

    fun removeListener(l: Listener) = synchronized(listeners) { listeners -= l }

    /** A key this unit's IR receiver delivered to the launcher. */
    /** [eventUptime]: the key event's time (`KeyEvent.eventTime`, uptime ms); 0 = now. */
    fun local(key: Key, repeat: Int, long: Boolean, eventUptime: Long = 0L) = exec {
        val now = showMs()
        val t = if (eventUptime > 0L) now - (android.os.SystemClock.uptimeMillis() - eventUptime).coerceIn(0L, 5_000L) else now
        val c0 = node.pool.copies; val d0 = node.pool.duplicates
        node.local(key, repeat, long, now, t).also { press(key, repeat, node.wall, t, now, c0, d0) }
    }

    /** Snappy plan v1: what the room's input pool did with a press (new / copy / duplicate). */
    private fun press(key: Key, repeat: Int, origin: Int, tMs: Long, nowMs: Long, c0: Int, d0: Int) {
        val verdict = when { node.pool.copies > c0 -> "copy"; node.pool.duplicates > d0 -> "dup"; else -> "new" }
        io.github.bogdanr.polyorama.agent.Perf.add("press", key.name, (nowMs - tMs).toDouble(),
            mapOf("verdict" to verdict, "origin" to origin, "repeat" to repeat, "t_ms" to tMs, "wall" to node.wall,
                "active" to node.isActive(nowMs)), show = nowMs)
    }

    /** Counters for `GET /api/perf`. */
    fun perfJson(o: org.json.JSONObject) = synchronized(lock) {
        o.put("wall", node.wall)
        o.put("cluster", org.json.JSONObject().put("copies", node.pool.copies).put("duplicates", node.pool.duplicates)
            .put("window_ms", node.pool.windowMs).put("rx", rx).put("tx", tx).put("live", org.json.JSONArray(node.live(showMs())))
            .put("active", node.activeWall(showMs())))
    }

    /** The mouse on this wall's menu (plan mouse v1): item [card] of mood [page] (-1 = its remembered one) takes the focus, [open] starts it. */
    fun point(page: Int, card: Int, open: Boolean, eventUptime: Long) = exec {
        val now = showMs()
        node.point(page, card, open, now, now - (android.os.SystemClock.uptimeMillis() - eventUptime).coerceIn(0L, 5_000L))
    }

    /** Up held over an app on the active wall: the wall picker over what runs. */
    fun pickOver() = exec { node.pickOver(showMs()) }

    /** The active wall's launcher left the front for an app, or came back. */
    fun setOverlay(o: Overlay) = exec { node.setOverlay(o, showMs()) }

    /**
     * A screen of ours is in front here (its onResume) and takes the remote. Every wall hears the remote and passes the
     * press on, so without this the menu under the screen acted on it too (Sport, 2026-12-23: OK started things; the
     * lessons, 2026-12-24: → OK on the second child's name also opened Tastez, the next card). The launcher takes the
     * menu back when it resumes.
     */
    fun keysHere() { io.github.bogdanr.polyorama.agent.KeyBus.takeRemote(); quietTarget(prefs.wall); setOverlay(Overlay.EXTERNAL) }

    /**
     * Start a scene on every wall (tile on the active wall, or the API on any wall). An adult scene
     * is refused while the adult section is locked (adult plan v2, 1.3): false, nothing changes.
     */
    fun startScene(def: SceneDef, params: List<Int>, seed: Long): Boolean {
        if (locked18(def, params)) return false
        exec { node.startScene(def, params, styled(def, seed), showMs()) }
        return true
    }

    /**
     * 18+ content while the section is locked (adult lock plan v3): the scene, or the gallery
     * collection [params] pick. The last line of defence under every start path.
     */
    private fun locked18(def: SceneDef, params: List<Int>): Boolean {
        if (adultOpen() || !Scenes.hiddenNow(def, params)) return false
        AgentLog.add("launcher: '${def.id}' refused, 18+ and locked")
        return true
    }

    /** The Cimitir's ghosts take this unit's Fantome style, carried in the seed (plan cemetery v3). */
    private fun styled(def: SceneDef, seed: Long) = io.github.bogdanr.polyorama.agent.scene.ScenePrefs(ctx).seedFor(def, seed)

    fun setSceneParams(def: SceneDef, params: List<Int>): Boolean {
        if (locked18(def, params)) return false
        exec { node.setSceneParams(def, params, showMs()) }
        return true
    }

    fun stopScene() = exec { node.stopScene() }

    /** A cue for the running scene, now on the show clock, on every wall (the Snow Globe, plan snow-globe v1 SG8). */
    fun sceneCue(sceneId: String, kind: Long, value: Int) =
        exec { node.sceneCue(sceneId, io.github.bogdanr.polyorama.core.scene.PaceAnchor(showMs(), kind, value)) }

    /** The running scene's anchor as [change] makes it (the time machine: what the room did goes over the trip it is on). */
    fun sceneAnchor(sceneId: String, change: (io.github.bogdanr.polyorama.core.scene.PaceAnchor, Long, Long) -> io.github.bogdanr.polyorama.core.scene.PaceAnchor) =
        exec { node.sceneCue(sceneId, change(node.state.pace, node.state.sceneT0, showMs())) }

    // ---- Silent commands (phone-remote plan v2, S1.2) -------------------------------------------
    // The phone and the web UI change the room without opening the menu on any wall.

    /** [def] starts on every wall; the menu and the target wall stay as they are. */
    fun quietStart(def: SceneDef, params: List<Int>, seed: Long): Boolean {
        if (locked18(def, params)) return false
        exec { node.quietStart(def, params, styled(def, seed), showMs()) }
        return true
    }

    /** The ambient field on every wall, no menu. */
    fun quietAmbient() = exec { node.quietAmbient(showMs()) }

    /** The next/previous item of the running carousel (an id for [CatalogRunner.start]). */
    fun quietStep(d: Int): String? = synchronized(lock) { node.quietStep(d, showMs()) }

    /** The wall the remote commands (the phone's projector rail); the menu stays as it is. */
    fun quietTarget(wall: Int) = exec { node.quietTarget(wall) }

    /** The room's volume (volume plan v2): from the web UI, the phone, HA, or the seed at start. */
    fun setVolume(v: io.github.bogdanr.polyorama.core.remote.RoomVolume) = exec { node.setVolume(v, showMs()) }

    /** This unit has a USB sound card; the other walls hear it with the next hello. */
    fun setCard(on: Boolean) { synchronized(lock) { node.card = on } }

    /** Any live projector of the room has one ([io.github.bogdanr.polyorama.core.remote.RoomVolume.HOLD_STOP]). */
    fun cardInRoom(): Boolean = synchronized(lock) { node.cardInRoom(showMs()) }

    /** The projector as a lamp (plan light-fixtures v3): from HA, the web UI or the on-wall menu. */
    fun setLight(l: LightState, replay: Boolean = false) = exec { node.setLight(l, showMs(), replay) }

    /** [layout]: this unit's menu, the one [state] indexes. */
    /** [live]: the remote's walls (no ceiling or floor while a wall is live); [everyLive]: every live projector. */
    data class View(val state: UiState, val live: List<Int>, val active: Int, val clustered: Boolean, val layout: Layout,
                    val everyLive: List<Int> = live)

    fun view(): View = synchronized(lock) {
        val now = showMs()
        val live = node.live(now)
        View(node.state, live, node.activeWall(now), node.cluster && live.size > 1, node.layout, node.everyLive(now))
    }

    private fun exec(f: () -> RemoteNode.Out) {
        val out = synchronized(lock) { f() }
        send(out.send)
        publish(out)
    }

    private fun tick() {
        val out = synchronized(lock) {
            node.awake = pm.isInteractive
            // A camera plugged in or out: its items light up or dim (cheap: a cached status).
            node.relayout(layout()) + node.tick(showMs())
        }
        // The 1 s hello goes from this thread: a new thread for each was a thread a second on every wall.
        if (out.send.isNotEmpty() && out.send.all { it is Msg.Hello }) {
            val sock = socket; val addrs = peerAddrs
            if (sock != null && addrs.isNotEmpty()) transmit(out.send, addrs, sock)
        } else send(out.send)
        // Liveness changes move pages between walls without a state change: refresh anyway.
        publish(RemoteNode.Out(effects = out.effects, changed = true))
    }

    private fun publish(out: RemoteNode.Out) {
        if (!out.changed && out.effects.isEmpty()) return
        val s = node.state
        val ls = synchronized(listeners) { listeners.toList() }
        main.post { ls.forEach { it.onUpdate(s, out.effects) } }
    }

    private fun send(msgs: List<Msg>) {
        if (msgs.isEmpty()) return
        val addrs = peerAddrs
        if (addrs.isEmpty()) return
        val sock = socket ?: return
        // Off the caller's thread (often the main thread): network on main is forbidden.
        thread(name = "cluster-tx", isDaemon = true) { transmit(msgs, addrs, sock) }
    }

    private fun transmit(msgs: List<Msg>, addrs: List<java.net.InetAddress>, sock: java.net.DatagramSocket) {
        var lastKey: Msg? = null
        for (m in msgs) {
            if (m is Msg.KeyMsg && m == lastKey) Thread.sleep(15) // the second copy, a bit later
            lastKey = m
            val out = if (m is Msg.Hello) helloNet?.let { f -> runCatching { f() }.getOrNull() }?.let { m.copy(net = it) } ?: m else m
            val b = MsgCodec.encode(out).toByteArray()
            for (a in addrs) try {
                sock.send(DatagramPacket(b, b.size, a, PORT)); tx++
            } catch (e: Exception) {
                // Unreachable peer (asleep, offline): liveness handles it.
            }
        }
        // A state change goes again 40 and 200 ms later (snappy plan v1): one lost Wi-Fi packet
        // left p4 on the old scene until the next 1 s hello (a 2 s late start). Repeats are
        // harmless: a state older than the receiver's is ignored.
        val st = msgs.lastOrNull { it is Msg.StateMsg } ?: return
        val b = MsgCodec.encode(st).toByteArray()
        for (delay in longArrayOf(40L, 160L)) {
            Thread.sleep(delay)
            for (a in addrs) try { sock.send(DatagramPacket(b, b.size, a, PORT)); tx++ } catch (e: Exception) {}
        }
    }

    private fun rxLoop() {
        val sock = try {
            DatagramSocket(PORT).also { socket = it }
        } catch (e: SocketException) {
            AgentLog.add("cluster: cannot bind udp :$PORT: ${e.message}")
            return
        }
        AgentLog.add("cluster: udp :$PORT")
        val buf = ByteArray(1500)
        while (running) {
            val pkt = DatagramPacket(buf, buf.size)
            try {
                sock.receive(pkt)
            } catch (e: Exception) {
                if (!running) break else continue
            }
            if (peerAddrs.none { it == pkt.address }) continue // only configured peers
            val msg = MsgCodec.decode(String(pkt.data, 0, pkt.length)) ?: continue
            rx++
            if (msg is Msg.Hello) onHello?.let { f -> try { f(msg) } catch (e: Exception) { /* diagnostics only */ } }
            exec {
                val now = showMs()
                val c0 = node.pool.copies; val d0 = node.pool.duplicates
                node.receive(msg, now).also { if (msg is Msg.KeyMsg) press(msg.press.key, msg.press.repeat, msg.press.origin, msg.press.tMs, now, c0, d0) }
            }
        }
    }
}
