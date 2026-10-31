package io.github.bogdanr.polyorama.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.launcher.Cluster
import io.github.bogdanr.polyorama.core.ClockSync
import io.github.bogdanr.polyorama.core.NtpSchedule
import io.github.bogdanr.polyorama.core.SntpClient
import io.github.bogdanr.polyorama.core.api.PowerPolicy
import io.github.bogdanr.polyorama.core.burst
import io.github.bogdanr.polyorama.core.light.LightState
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The agent's long-lived part (plan v3 1.3, 2.1): a foreground service that starts at boot (or
 * from HOME, which comes ~25 s earlier) and runs the watchdog [Guard], the show clock and the
 * HTTP API. Kept alive while asleep, which is when the guard matters most.
 */
class AgentService : Service() {
    companion object {
        const val PORT = 8400
        private const val CHANNEL = "agent"
        private const val PREFS = "agent"
        /** Kinect statuses that mean "no camera here" (KinectBridge.status, Settings row). */
        val NO_CAMERA = setOf(null, "none", "no_probe", "no_service", "blocked", "disabled")

        @Volatile var instance: AgentService? = null
            private set

        /** ms since boot when the service started, and what started it. */
        @Volatile var startedAtElapsed = -1L
            private set
        @Volatile var startedBy = "?"
            private set

        fun start(ctx: Context, by: String) {
            ctx.startForegroundService(Intent(ctx, AgentService::class.java).putExtra("by", by))
        }
    }

    lateinit var power: Power
        private set
    lateinit var guard: Guard
        private set
    val clock = ClockSync()
    @Volatile var ntpHost = "?"
        private set
    /** Where [ntpHost] comes from: `setting` (cluster's Time server), `router` (default gateway) or `pool`. */
    @Volatile var ntpSource = "?"
        private set

    /** The launcher's remote/cluster logic; lives here so it keeps running behind apps and asleep. */
    lateinit var cluster: Cluster
        private set

    /** Last light published on the event stream, so HA hears about a change at once. */
    @Volatile private var lastLight: LightState? = null

    /** Sampled health, lifetime counters, temperature alarm and 24 h history (plan web-ui W1). */
    lateinit var telemetry: Telemetry
        private set

    /** API credentials and pairing (plan web-ui W2.4). */
    lateinit var security: Security
        private set

    /** Rate limits and guard rule for power requests over the API (plan web-ui W2.5). */
    val powerPolicy = PowerPolicy()

    /** The one lamp switch (lamp plan 2026-10-18): fast off/on, auto-off, presence, any key. */
    lateinit var lamp: Lamp
        private set

    /** The action catalogue's runner (plan web-ui W3.1). */
    lateinit var actions: ActionRunner
        private set

    /** Named presets (plan web-ui W3.2), kept in the cluster document. */
    lateinit var presets: PresetStore
        private set

    /** The cluster: identity, members, replicated settings (cluster plan v1 C2/C3). */
    lateinit var store: ClusterStore
        private set

    /** Where the projectors point (room plan v7): the shared room and this unit's tilt sensor. */
    lateinit var room: RoomService
        private set
    /** [room] once the service has started it (the launcher may render before). */
    val roomOrNull: RoomService? get() = if (::room.isInitialized) room else null

    /** Every setting of this wall by the registry (cluster plan v1 C4.1/C5). */
    lateinit var settings: UnitSettings
        private set

    /** The other members' live state (cluster plan v1 C4.3). */
    lateinit var memberView: MemberView
        private set

    /** Front door to the probe's Kinect (plan kinect-lab v1, phase 2). */
    lateinit var kinect: KinectBridge
        private set

    /** Interactive Kinect effects: body layer input, presence, gestures (plan kinect-interactive 3-8). */
    lateinit var kinectFx: io.github.bogdanr.polyorama.agent.kinect.KinectFx
        private set

    /** Pong, the first game: runs here while its screen is in front (plan kinect-pong-game v4). */
    lateinit var pong: io.github.bogdanr.polyorama.agent.kinect.PongGame
    /** Stick Fight: runs here while its screen is in front (plan kinect-stick-fight v4). */
    lateinit var fight: io.github.bogdanr.polyorama.agent.kinect.FightGame
        private set
    /** Light painting: runs here while its screen is in front (plan light-painting v1). */
    lateinit var paint: io.github.bogdanr.polyorama.agent.kinect.PaintGame
        private set

    /** The adult section: per-boot lock, simulated partner, the couple's reading (adult plan v2). */
    lateinit var adult: io.github.bogdanr.polyorama.agent.adult.AdultHub
        private set
    val adultOrNull get() = if (::adult.isInitialized) adult else null

    /** One way to start catalogue items (phone-remote plan v2, S1.1): tiles, phone, web UI, HA. */
    lateinit var catalog: io.github.bogdanr.polyorama.agent.launcher.CatalogRunner
        private set

    /** What plays on this projector, and its transport buttons (phone-remote plan v2, S1.8). */
    lateinit var media: Media
        private set

    /** Advertises and browses `_polyorama._tcp` (plan web-ui W6, cluster plan C2.3). */
    var nsd: Discovery? = null
        private set

    /** Immich: key, client, photo collections (photo gallery plan v1 phase 1, v3). */
    lateinit var immich: io.github.bogdanr.polyorama.agent.photos.ImmichService
        private set

    /** "Constelatia": stories, the song on the middle wall, the clock for the walls (life journey plan v4). */
    lateinit var journey: io.github.bogdanr.polyorama.agent.journey.JourneyService
        private set

    /** Connection diagnostics (plan connection-diagnostics v1): drops, router probe, incidents. */
    lateinit var net: NetMonitor
        private set

    /** Installed mood packs (content packs v5): registry, install, cluster replication. */
    lateinit var moods: io.github.bogdanr.polyorama.agent.mood.MoodStore
    /** Art collections and their offline copies (art gallery plan). */
    lateinit var art: io.github.bogdanr.polyorama.agent.gallery.ArtStore
        private set
    /** The room speakers (room sound plan). */
    val instrumentPreviews by lazy { io.github.bogdanr.polyorama.agent.instrument.InstrumentPreviews(this) }
    val instrument by lazy { io.github.bogdanr.polyorama.agent.instrument.InstrumentHub(this) }
    val roomAudio by lazy { io.github.bogdanr.polyorama.agent.audio.RoomAudio(this) }
    /** Bluetooth speakers, pads, MIDI keyboards, headbands (Bluetooth devices plan v1). */
    val bluetooth by lazy { io.github.bogdanr.polyorama.agent.bluetooth.Bt(this) }
    /** The Muse S headband's streams for screens and toys (Muse plan v1). */
    val muse by lazy { io.github.bogdanr.polyorama.agent.muse.MuseHub(this) }
    /** [net] once started (settings apply before it exists). */
    val netOrNull: NetMonitor? get() = if (::net.isInitialized) net else null

    /** elapsedRealtime of the last screen-on, -1 if unknown (the agent started while awake). */
    @Volatile var awakeSinceElapsed = -1L
        private set

    @Volatile private var running = true
    private val poke = LinkedBlockingQueue<Unit>()
    private var server: ApiServer? = null

    /**
     * Why standby isn't safe on this unit right now, or null (standby plan v3 1.3). The guard has
     * no modes: the agent alone owns the lamp. It needs the device admin to put the unit to sleep
     * and a working property write to disarm the watchdog. The text names the fix.
     */
    fun standbyProblem(): String? = when {
        !power.adminActive -> "device admin not active: adb shell dpm set-active-admin $packageName/.AdminReceiver"
        guard.writeFailed -> "the last write of sys.shutdown_backlight failed (${guard.lastEvent})"
        else -> null
    }

    /**
     * Why a lamp-off isn't safe right now, or null: it needs a working watchdog write only (no
     * device admin: Android stays awake).
     */
    fun lampProblem(): String? =
        if (guard.writeFailed) "the last write of sys.shutdown_backlight failed (${guard.lastEvent})" else null

    /** Run the guard now (after a lamp change) instead of at the next poll. */
    fun pokeGuard() { poke.offer(Unit) }

    /** Idle standby can't be applied (e.g. WRITE_SETTINGS not granted), set by [UnitSettings]; null = fine. */
    @Volatile var idleProblem: String? = null

    /** `ok` or the first problem: what status, telemetry, the launcher and the web UI show. */
    fun guardState(): String = standbyProblem() ?: idleProblem ?: "ok"

    fun guardJson(): Json.Obj = Json.obj(
        "state" to guardState(), "last_event" to guard.lastEvent,
        "rearms" to guard.rearms, "recoveries" to guard.recoveries,
    )

    /** Last guard state published on the event stream (a change is announced at once). */
    @Volatile private var lastGuardState: String? = null

    private fun publishGuardIfChanged() {
        val s = guardState()
        if (s == lastGuardState) return
        lastGuardState = s
        AgentLog.add("guard: $s")
        Events.publish("guard", Json.write(guardJson()))
    }

    private fun prefs() = getSharedPreferences(PREFS, MODE_PRIVATE)

    /** Screen on/off: run the guard now instead of at the next poll, under a short wake lock. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hy300agent:guard").acquire(15_000)
            AgentLog.add(if (i.action == Intent.ACTION_SCREEN_OFF) "screen off" else "screen on")
            awakeSinceElapsed = if (i.action == Intent.ACTION_SCREEN_ON) SystemClock.elapsedRealtime() else -1L
            if (i.action == Intent.ACTION_SCREEN_OFF && ::lamp.isInitialized) lamp.screenOff()
            poke.offer(Unit)
            telemetry.poke()
        }
    }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        startedAtElapsed = SystemClock.elapsedRealtime()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "HY300 agent", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, CHANNEL)
            .setContentTitle("HY300 agent")
            .setContentText("API on port $PORT")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .build())

        // Not a projector (phone-remote plan v2, S1.7): do nothing at all. No HTTP server, no device
        // admin, no lamp, no cluster — half an agent on a phone is worse than none. The phone has its
        // own app (`:remote`). Checked before anything else touches the device.
        if (!Projector.isProjector(this)) {
            AgentLog.add("agent: not a projector (${Build.MODEL}, ${Build.MANUFACTURER}); stopping")
            stopSelf()
            return
        }

        // The jack detect reads "plugged" on an empty jack, which mutes the speaker (owner
        // 2026-10-18): put the speaker back on before anything tries to make a sound.
        AudioRoute.fix()
        // No "choose a launcher" after a crash (default-home v1): root repairs it here, the
        // launcher asks with the role dialog otherwise.
        Thread({ HomeRole.repairSilently(applicationContext); HomeRole.reclaimWall(applicationContext) }, "home-role").start()
        // Scene noise volume off the GL thread (3.5 s there on p2); cached after the first build.
        io.github.bogdanr.polyorama.agent.scene.gfx.Gfx.warm(applicationContext)
        power = Power(applicationContext)
        guard = Guard(power)
        lamp = Lamp(this)
        // Guard modes are gone (standby plan v3 1.1): drop the old preference.
        if (prefs().contains("guard_mode")) prefs().edit().remove("guard_mode").apply()
        cluster = Cluster(applicationContext, ::showMs).also { it.start() }
        store = ClusterStore(this, Security.loadUnitId(applicationContext))
        Events.selfUnit = store.unitId
        store.seed()
        store.migrateRooms()
        security = Security(applicationContext, store)
        // Publish the light on the event stream whenever it changes (HA/web UI update at once,
        // not only on the 60 s poll). The state is replicated, so a change from any wall or HA
        // reaches every unit and is announced here.
        cluster.addListener { state, _ ->
            val l = state.light
            if (l != lastLight) {
                lastLight = l
                Events.publish("light", Json.write(Json.obj(
                    "on" to l.on, "brightness" to l.brightness, "rgb" to l.rgb,
                    "color_temp_k" to l.colorTempK, "mask" to l.mask, "fade_ms" to l.fadeMs,
                    "transition" to l.transition.name.lowercase(), "content" to l.content,
                )))
            }
        }
        telemetry = Telemetry(applicationContext, this).also { it.start() }
        actions = ActionRunner(this)
        presets = PresetStore(this, actions)
        kinect = KinectBridge(this)
        kinectFx = io.github.bogdanr.polyorama.agent.kinect.KinectFx(this)
        pong = io.github.bogdanr.polyorama.agent.kinect.PongGame(this)
        fight = io.github.bogdanr.polyorama.agent.kinect.FightGame(this)
        paint = io.github.bogdanr.polyorama.agent.kinect.PaintGame(this)
        catalog = io.github.bogdanr.polyorama.agent.launcher.CatalogRunner(this)
        media = Media(this)
        settings = UnitSettings(this).also { it.start() }
        adult = io.github.bogdanr.polyorama.agent.adult.AdultHub(this)
        immich = io.github.bogdanr.polyorama.agent.photos.ImmichService(this)
        memberView = MemberView(this)
        // Playback and remote state are room-local; config replication remains home-wide.
        cluster.peerSource = { store.others().filter { it.room == (store.member(store.unitId)?.room ?: "main") }.mapNotNull { store.addrOf(it.unitId) } }
        cluster.reconfigure()
        var clusterId = store.identity.clusterId
        store.onChange { es ->
            if (es.any { it.key.startsWith(io.github.bogdanr.polyorama.core.cluster.Keys.MEMBER) }) {
                memberView.sync()
                cluster.reconfigure()
                netOrNull?.refreshMembers()
                Events.publish("members", Json.write(Json.obj("members" to store.membersJson())))
            }
            if (store.identity.clusterId != clusterId) { clusterId = store.identity.clusterId; readvertise() }
        }
        store.start()
        // Mood packs: the registry first (scene lists, state, actions see installed moods), the
        // GL lab only on first use (its EGL context is made lazily).
        io.github.bogdanr.polyorama.agent.mood.MoodLab.start(applicationContext)
        moods = io.github.bogdanr.polyorama.agent.mood.MoodStore(this).also { it.start() }
        art = io.github.bogdanr.polyorama.agent.gallery.ArtStore(this).also { it.start() }
        room = RoomService(this).also { it.start() }
        // The remote's wall order and the menu's walls follow the room (room plan v7, S6).
        // A floor projector makes the floor items appear in the menu (menu plan v6), no setting.
        val roomToRemote = {
            val g = room.geometry()
            val (o, a) = g.menuOrder(room.numbers())
            cluster.setRoom(o, a, g.room.spots.any { it.surface == io.github.bogdanr.polyorama.core.room.Surface.FLOOR })
        }
        // A camera that answers lights up the camera items (menu plan v8): never a setting.
        cluster.kinectSource = { runCatching { kinect.status }.getOrNull() !in NO_CAMERA }
        cluster.pongElsewhere = { pong.elsewhere }
        cluster.adultOpen = { adult.unlocked }
        room.onChange(roomToRemote)
        roomToRemote()
        memberView.sync()
        net = NetMonitor(this).also { it.start() }
        journey = io.github.bogdanr.polyorama.agent.journey.JourneyService(this).also { it.start() }
        instance = this
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
        lamp.adopt()
        thread(name = "guard", isDaemon = true) { guardLoop() }
        lamp.start()
        thread(name = "sntp", isDaemon = true) { sntpLoop() }
        // Boot on power by default (owner rule); pref "power_on_mode" 0 standby / 1 direct / 2 memory.
        thread(name = "power-on-mode", isDaemon = true) { TvSystem.ensurePowerMode(this, prefs().getInt("power_on_mode", 1)) }
        server = ApiServer(this, PORT).also { it.start() }
        nsd = Discovery(this).also { it.start() }
        kinect.start()
        kinectFx.start()
        bluetooth.start()
        muse.start()
        adult.start()
    }

    /** The launcher settings changed (API, action): tell the event stream. */
    fun publishLauncher() { server?.publishLauncher() }

    /** Name or wall changed: zeroconf carries them, advertise again (off the caller's thread). */
    fun readvertise() { thread(name = "nsd") { nsd?.restart() } }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (startedBy == "?") {
            startedBy = intent?.getStringExtra("by") ?: "restart"
            AgentLog.add("service started by $startedBy at $startedAtElapsed ms since boot, guard ${guardState()}")
        }
        return START_STICKY
    }

    private fun guardLoop() {
        while (running) {
            try {
                guard.tick()
                publishGuardIfChanged()
            } catch (e: Throwable) {
                AgentLog.add("guard: ${e.javaClass.simpleName}: ${e.message}")
            }
            poke.poll(1, TimeUnit.SECONDS)
            poke.clear()
        }
    }

    /**
     * The router rate-limits NTP per client (~2 answers, then ~1 per 8 s), so polling follows
     * the shared [NtpSchedule]: the simulator runs the same policy against a model of that
     * limiter (`:core:simulate`, `--legacy` replays the schedule that locked p1 out).
     */
    private fun sntpLoop() {
        val schedule = NtpSchedule()
        while (running) {
            val set = prefs().getString("ntp_host", null)?.takeIf { it.isNotBlank() }
            val gw = if (set == null) gateway() else null
            ntpHost = set ?: gw ?: "pool.ntp.org"
            ntpSource = if (set != null) "setting" else if (gw != null) "router" else "pool"
            var answers = 0
            try {
                val samples = SntpClient(ntpHost).burst(schedule.burst, schedule.gapMs)
                answers = samples.size
                val ev = clock.addBurst(samples, System.nanoTime())
                val empty = schedule.emptyRun
                if (answers == 0) {
                    if (empty == 0 || (empty + 1) % 10 == 0) AgentLog.add("clock $ntpHost: no answers (${empty + 1} empty bursts), backing off")
                } else {
                    if (empty > 0) AgentLog.add("clock $ntpHost: answers again after $empty empty bursts")
                    if (!ev.startsWith("slew")) AgentLog.add("clock $ntpHost: $ev")
                }
            } catch (e: Throwable) {
                AgentLog.add("clock: ${e.javaClass.simpleName}: ${e.message}")
            }
            // Quiet standby (plan parallel-lanes v2 A7): asleep, poll at the locked rate even
            // while acquiring; the wake path doesn't need a converged clock within seconds.
            val waitS = schedule.next(answers, clock.acquiring && power.interactive)
            var waited = 0L
            while (running && waited < waitS * 10) { Thread.sleep(100); waited++ }
        }
    }

    /**
     * Shared show time in ms (plan v3 4.1): what the walls compare key presses and animation
     * starts against. Falls back to the system clock until the first NTP burst is accepted.
     */
    fun showMs(): Long = clock.showNs(System.nanoTime())?.div(1_000_000) ?: System.currentTimeMillis()

    /** This unit's site-local IPv4 address (for Identify and the status page). */
    fun ipv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    } catch (e: Exception) {
        null
    }

    /** IPv4 default gateway: every node asks the same router (plan v3 4.1). */
    private fun gateway(): String? = try {
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
    } catch (e: Exception) {
        null
    }

    override fun onDestroy() {
        running = false
        instance = null
        lamp.stop()
        adultOrNull?.stop()
        nsd?.stop()
        netOrNull?.stop()
        memberView.stop()
        kinect.stop()
        instrument.shutdown()
        muse.stop()
        bluetooth.stop()
        room.stop()
        store.stop()
        presets.stop()
        cluster.stop()
        telemetry.stop()
        unregisterReceiver(screenReceiver)
        server?.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
