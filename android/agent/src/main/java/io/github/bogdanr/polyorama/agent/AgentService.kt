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

    /** The room's light (plan lamp-light-gate v1): keeps presence from lighting the lamp in a bright room. */
    lateinit var roomLight: RoomLightHub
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
    /** The sly duck: a real ball at the wall, while its screen is in front (plan ball-games v1). */
    val duck by lazy { io.github.bogdanr.polyorama.agent.kinect.DuckGame(this) }
    /** To the moon: a basketball dribbled in front of the wall (plan ball-games v1). */
    val hoops by lazy { io.github.bogdanr.polyorama.agent.kinect.HoopsGame(this) }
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
    var localName: LocalName? = null
    /** Phones' YouTube / YouTube Music cast here (plan cast-v1). */
    var dial: io.github.bogdanr.polyorama.agent.cast.DialServer? = null
    /** A phone's screen on this wall (Miracast, Samsung Smart View). */
    @Volatile var mirror: io.github.bogdanr.polyorama.agent.cast.MirrorHost? = null
        private set

    /** Immich: key, client, photo collections (photo gallery plan v1 phase 1, v3). */
    lateinit var immich: io.github.bogdanr.polyorama.agent.photos.ImmichService
        private set
    /** The entity (plan entity-v1): the voice assistant, made on first use. */
    val entity by lazy { io.github.bogdanr.polyorama.agent.entity.Entity(this, io.github.bogdanr.polyorama.agent.entity.AgentEntityHost(this)) }

    /** "Constelatia": stories, the song on the middle wall, the clock for the walls (life journey plan v4). */
    lateinit var journey: io.github.bogdanr.polyorama.agent.journey.JourneyService
        private set

    /** Învățăm: the children's profiles, this unit's answer log, the wall's sessions (plan learn-v1). */
    lateinit var learn: io.github.bogdanr.polyorama.agent.learn.LearnService
        private set

    /** Sport: the adults' profiles, the house's training log, the wall's session (plan sport-v1). */
    lateinit var sport: io.github.bogdanr.polyorama.agent.sport.SportService
        private set

    /** Connection diagnostics (plan connection-diagnostics v1): drops, router probe, incidents. */
    lateinit var net: NetMonitor
        private set

    /** Installed mood packs (content packs v5): registry, install, cluster replication. */
    lateinit var moods: io.github.bogdanr.polyorama.agent.mood.MoodStore
    /** Art collections and their offline copies (art gallery plan). */
    lateinit var art: io.github.bogdanr.polyorama.agent.gallery.ArtStore
    /** Archaeology packs on this unit (plan archeology v1). */
    lateinit var arch: io.github.bogdanr.polyorama.agent.archeology.AgentArchStore
    lateinit var updater: io.github.bogdanr.polyorama.agent.update.Updater
    /**
     * Tastez is in Romanian: while the launcher speaks another language and nobody here learns yet, its card stays out of the
     * menu. Learn is always there: its exam lessons are in English too.
     */
    private fun lessonsHidden(): Set<String> {
        if (io.github.bogdanr.polyorama.agent.launcher.LauncherPrefs(this).lang.resolved() == io.github.bogdanr.polyorama.agent.launcher.Lang.RO) return emptySet()
        val learns = store.doc.live(io.github.bogdanr.polyorama.core.learn.Child.KEY).any {
            io.github.bogdanr.polyorama.core.learn.Child.decode(it.key.removePrefix(io.github.bogdanr.polyorama.core.learn.Child.KEY), it.value)?.preview == false
        } || store.doc.live(io.github.bogdanr.polyorama.core.learn.Guest.KEY).any()
        return if (learns) emptySet() else setOf(io.github.bogdanr.polyorama.core.catalog.Catalog.TYPING)
    }

    lateinit var stats: io.github.bogdanr.polyorama.agent.stats.Stats
    val statsIfStarted get() = if (::stats.isInitialized) stats else null
    val updaterIfStarted get() = if (::updater.isInitialized) updater else null
    /** The same apps on every wall (app sync plan v1). */
    lateinit var appSync: io.github.bogdanr.polyorama.agent.apps.AppSyncer
        private set
    /** What is in front of this wall's launcher, and its way back when the room moves on (owner 2026-12-03). */
    lateinit var appFronts: io.github.bogdanr.polyorama.agent.apps.AppFronts
        private set
    /** The Jungle's plant packs on this unit (plan flora-jungle v4, J13). */
    lateinit var flora: io.github.bogdanr.polyorama.agent.scene.flora.FloraStore
        private set
    val floraOrNull get() = if (::flora.isInitialized) flora else null
    /** The Snow Globe's pictures on this unit (plan snow-globe v1, SG4). */
    lateinit var snowglobe: io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeStore
        private set
    val snowglobeOrNull get() = if (::snowglobe.isInitialized) snowglobe else null
    /** The room speakers (room sound plan). */
    val instrumentPreviews by lazy { io.github.bogdanr.polyorama.agent.instrument.InstrumentPreviews(this) }
    private val instrumentLazy = lazy { io.github.bogdanr.polyorama.agent.instrument.InstrumentHub(this) }
    val instrument by instrumentLazy
    /**
     * The instrument only if it is already built: its first build reads the preview library (10-25 s
     * on p4) and a scene started from the remote meanwhile waited for it on the main thread until
     * Android killed the app (ANR, p4 2026-11-02 21:07). Nothing to close in a room not built yet.
     */
    val instrumentIfBuilt get() = if (instrumentLazy.isInitialized()) instrument else null
    val roomAudio by lazy { io.github.bogdanr.polyorama.agent.audio.RoomAudio(this) }
    /** Films and other apps through the room's speakers (room sound v2, RS5). */
    val roomReceiver by lazy { io.github.bogdanr.polyorama.agent.audio.RoomReceiver(this) }
    /** What this home can use now: the rest is not in its menu. */
    val homeFacts by lazy { HomeFacts(this) }

    /** Bluetooth speakers, pads, MIDI keyboards, headbands (Bluetooth devices plan v1). */
    val bluetooth by lazy { io.github.bogdanr.polyorama.agent.bluetooth.Bt(this) }
    /** Every MIDI device, Bluetooth, USB or injected (SMC-PAD plan PD0). */
    val midi by lazy { io.github.bogdanr.polyorama.agent.midi.MidiHub(this) }
    /** Lessons, tips and their progress on this wall (SMC-PAD plan PD8). */
    val tutorial by lazy { io.github.bogdanr.polyorama.agent.tutorial.Tutorials(this) }
    @Volatile private var tutorialUp = false
    /** [tutorial] once it started, else null (the MIDI and key paths must not start it themselves). */
    val tutorialOrNull get() = if (tutorialUp) tutorial else null
    /** The home's Bluetooth devices as one list and its services' state (owner 2026-12-03). */
    val connections by lazy { RoomConnections(this) }
    /** The room's assistant: the one AI connection of the home (plan studio-inputs v1, A). */
    val assistant by lazy { io.github.bogdanr.polyorama.agent.assistant.RoomAssistant(this) }
    val keyShare by lazy { io.github.bogdanr.polyorama.agent.assistant.KeySharing(this) }
    val aiConnect by lazy { io.github.bogdanr.polyorama.agent.assistant.AiConnect(this) }
    val homeAi by lazy { io.github.bogdanr.polyorama.agent.assistant.HomeAi(this) }
    /** The Muse S headband's streams for screens and toys (Muse plan v1). */
    val muse by lazy { io.github.bogdanr.polyorama.agent.muse.MuseHub(this) }
    /** A DualShock 4's raw reports for Controller Live (Controller Live plan, CL1). */
    val pads by lazy { io.github.bogdanr.polyorama.agent.gamepad.PadLink(this) }
    /** [net] once started (settings apply before it exists). */
    val netOrNull: NetMonitor? get() = if (::net.isInitialized) net else null

    /** elapsedRealtime of the last screen-on, -1 if unknown (the agent started while awake). */
    @Volatile var awakeSinceElapsed = -1L
        private set

    @Volatile private var running = true
    private val poke = LinkedBlockingQueue<Unit>()
    var server: ApiServer? = null
        private set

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
            // HY300 Pro+: whatever put Android to sleep, the fan stops with it and the firmware would power off.
            if (FanErrorGuard.needed) kotlin.concurrent.thread(name = "fan-error-screen") {
                if (i.action == Intent.ACTION_SCREEN_OFF) FanErrorGuard.disarm()?.let { AgentLog.add(it) } else FanErrorGuard.rearmLater()
            }
            if (i.action == Intent.ACTION_SCREEN_OFF && ::lamp.isInitialized) lamp.screenOff()
            poke.offer(Unit)
            telemetry.poke()
        }
    }

    private var bootT0 = 0L
    private var bootLast = 0L
    private val bootSlow = ArrayList<String>()
    /** Startup timing (p4 cold-start ANR, 2026-11-02): steps of onCreate over 100 ms on the main thread. */
    private fun bootMark(what: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - bootLast >= 100) bootSlow += "$what ${now - bootLast}"
        bootLast = now
    }

    override fun onCreate() {
        io.github.bogdanr.polyorama.agent.scene.SceneHost.current = io.github.bogdanr.polyorama.agent.scene.AgentSceneHost
        super.onCreate()
        bootT0 = SystemClock.elapsedRealtime(); bootLast = bootT0
        MainWatch.start()
        Perf.watchActivities(application)
        bootMark("bootT0 = SystemClock.elapsedRealtime(); ")
        CrashLog.install(this)
        bootMark("CrashLog.install(this)")
        startedAtElapsed = SystemClock.elapsedRealtime()
        bootMark("startedAtElapsed = SystemClock.elapsedRe")
        val nm = getSystemService(NotificationManager::class.java)
        bootMark("val nm = getSystemService(NotificationMa")
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "HY300 agent", NotificationManager.IMPORTANCE_LOW))
        bootMark("nm.createNotificationChannel(Notificatio")
        startForeground(1, Notification.Builder(this, CHANNEL)
            .setContentTitle("HY300 agent")
            .setContentText("API on port $PORT")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .build())
        bootMark("startForeground(1, Notification.Builder(")

        // Not a projector (phone-remote plan v2, S1.7): do nothing at all. No HTTP server, no device
        // admin, no lamp, no cluster — half an agent on a phone is worse than none. The phone has its
        // own app (`:remote`). Checked before anything else touches the device.
        if (!Projector.isProjector(this)) {
            AgentLog.add("agent: not a projector (${Build.MODEL}, ${Build.MANUFACTURER}); stopping")
            stopSelf()
            return
        }
        bootMark("if (!Projector.isProjector(this)) {")

        // The jack detect reads "plugged" on an empty jack, which mutes the speaker (owner
        // 2026-10-18): put the speaker back on before anything tries to make a sound.
        AudioRoute.fix()
        bootMark("AudioRoute.fix()")
        // No "choose a launcher" after a crash (default-home v1): root repairs it here, the
        // launcher asks with the role dialog otherwise.
        Thread({ HomeRole.repairSilently(applicationContext); HomeRole.reclaimWall(applicationContext) }, "home-role").start()
        bootMark("Thread({ HomeRole.repairSilently(applica")
        // Scene noise volume off the GL thread (3.5 s there on p2); cached after the first build.
        io.github.bogdanr.polyorama.agent.scene.gfx.Gfx.warm(applicationContext)
        bootMark("scene.gfx.Gfx.warm(applicationContext)")
        power = Power(applicationContext)
        bootMark("power = Power(applicationContext)")
        guard = Guard(power)
        bootMark("guard = Guard(power)")
        lamp = Lamp(this)
        bootMark("lamp = Lamp(this)")
        roomLight = RoomLightHub(this)
        // Guard modes are gone (standby plan v3 1.1): drop the old preference.
        if (prefs().contains("guard_mode")) prefs().edit().remove("guard_mode").apply()
        bootMark("if (prefs().contains(guard_mode)) prefs(")
        AgentLog.add("startup: main thread ${SystemClock.elapsedRealtime() - bootT0} ms; the rest boots in the background")
        bootSlowMain = ArrayList(bootSlow); bootSlow.clear()
        // Fast start (plan fast-start v1): everything else on a boot thread, in the same order as
        // before, so the main thread (screen, remote keys, broadcasts) answers within ~0.3 s of a
        // cold start; it took 3-13 s on p4 and Android killed the agent for it (ANR). [instance]
        // is published last: whoever waits for it (home screen, receivers, activities) sees a
        // fully started service, as before.
        thread(name = "boot", priority = Thread.MAX_PRIORITY) { boot() }
    }

    @Volatile private var booted = false
    private var bootSlowMain: List<String> = emptyList()

    private fun boot() {
        val profile = BootProfile(Thread.currentThread())
        bootLast = SystemClock.elapsedRealtime()
        val bootStart = bootLast
        cluster = Cluster(applicationContext, ::showMs).also { it.start() }
        bootMark("cluster = Cluster(applicationContext, ::")
        store = ClusterStore(this, Security.loadUnitId(applicationContext))
        bootMark("store = ClusterStore(this, Security.load")
        Events.selfUnit = store.unitId
        bootMark("Events.selfUnit = store.unitId")
        store.seed()
        bootMark("store.seed()")
        store.migrateRooms()
        bootMark("store.migrateRooms()")
        security = Security(applicationContext, store)
        bootMark("security = Security(applicationContext, ")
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
            LightPicture.refresh(this) // the panel's brightest picture while it is a room light
        }
        bootMark("cluster.addListener { state, _ ->")
        telemetry = Telemetry(applicationContext, this).also { it.start() }
        bootMark("telemetry = Telemetry(applicationContext")
        actions = ActionRunner(this)
        bootMark("actions = ActionRunner(this)")
        presets = PresetStore(this, actions)
        bootMark("presets = PresetStore(this, actions)")
        kinect = KinectBridge(this)
        bootMark("kinect = KinectBridge(this)")
        kinectFx = io.github.bogdanr.polyorama.agent.kinect.KinectFx(this)
        bootMark("kinectFx = kinect.KinectFx(this)")
        pong = io.github.bogdanr.polyorama.agent.kinect.PongGame(this)
        bootMark("pong = kinect.PongGame(this)")
        fight = io.github.bogdanr.polyorama.agent.kinect.FightGame(this)
        bootMark("fight = kinect.FightGame(this)")
        paint = io.github.bogdanr.polyorama.agent.kinect.PaintGame(this)
        bootMark("paint = kinect.PaintGame(this)")
        catalog = io.github.bogdanr.polyorama.agent.launcher.CatalogRunner(this)
        bootMark("catalog = launcher.CatalogRunner(this)")
        media = Media(this)
        bootMark("media = Media(this)")
        appFronts = io.github.bogdanr.polyorama.agent.apps.AppFronts(this).also { it.start() }
        settings = UnitSettings(this).also { it.start() }
        bootMark("settings = UnitSettings(this).also { it.")
        adult = io.github.bogdanr.polyorama.agent.adult.AdultHub(this)
        bootMark("adult = adult.AdultHub(this)")
        immich = io.github.bogdanr.polyorama.agent.photos.ImmichService(this)
        bootMark("immich = photos.ImmichService(this)")
        homeFacts.photos()
        // The entity looks for fono on the LAN a little after start (off the boot path).
        kotlin.concurrent.thread(name = "entity-init", isDaemon = true) { Thread.sleep(15_000); runCatching { entity } }
        memberView = MemberView(this)
        bootMark("memberView = MemberView(this)")
        // Playback and remote state are room-local; config replication remains home-wide.
        cluster.peerSource = { store.others().filter { it.room == (store.member(store.unitId)?.room ?: "main") }.mapNotNull { store.addrOf(it.unitId) } }
        bootMark("cluster.peerSource = { store.others().fi")
        cluster.reconfigure()
        bootMark("cluster.reconfigure()")
        var clusterId = store.identity.clusterId
        bootMark("var clusterId = store.identity.clusterId")
        store.onChange { es ->
            if (es.any { it.key.startsWith(io.github.bogdanr.polyorama.core.cluster.Keys.MEMBER) }) {
                memberView.sync()
                cluster.reconfigure()
                netOrNull?.refreshMembers()
                Events.publish("members", Json.write(Json.obj("members" to store.membersJson())))
                // Our number may have been changed elsewhere (adopted, swapped, a clash fixed).
                if (es.any { it.key == io.github.bogdanr.polyorama.core.cluster.Keys.member(store.unitId) }) store.followOwnNumber(show = true)
            }
            if (es.any { it.key == io.github.bogdanr.polyorama.core.cluster.Keys.set(io.github.bogdanr.polyorama.agent.photos.ImmichService.SETTING) }) homeFacts.photos()
            if (store.identity.clusterId != clusterId) { clusterId = store.identity.clusterId; readvertise() }
        }
        bootMark("store.onChange { es ->")
        store.followOwnNumber(show = false)
        store.start()
        bootMark("store.start()")
        // Each clip's edit is the room's: read before the player or the API shows a playlist.
        io.github.bogdanr.polyorama.agent.video.VideoEdits.start(this)
        // Ferestre (plan camera-windows v1): the home's cameras and every wall's windows.
        io.github.bogdanr.polyorama.agent.windows.WindowsStore.start(this)
        // Mood packs: the registry first (scene lists, state, actions see installed moods), the
        // GL lab only on first use (its EGL context is made lazily).
        io.github.bogdanr.polyorama.agent.mood.MoodLab.start(applicationContext)
        bootMark("mood.MoodLab.start(applicationContext)")
        moods = io.github.bogdanr.polyorama.agent.mood.MoodStore(this).also { it.start() }
        bootMark("moods = mood.MoodStore(this).also { it.s")
        art = io.github.bogdanr.polyorama.agent.gallery.ArtStore(this).also { it.start() }
        arch = io.github.bogdanr.polyorama.agent.archeology.AgentArchStore(this).also { it.start() }
        io.github.bogdanr.polyorama.agent.audio.VoiceFile.packLater(listOf(java.io.File(filesDir, "learn/voice"), java.io.File(filesDir, "timemachine-voice")))
        updater = io.github.bogdanr.polyorama.agent.update.Updater(this).also { it.start() }
        stats = io.github.bogdanr.polyorama.agent.stats.Stats(this).also { it.start() }
        appSync = io.github.bogdanr.polyorama.agent.apps.AppSyncer(this).also { it.start() }
        flora = io.github.bogdanr.polyorama.agent.scene.flora.FloraStore(this).also { it.start() }
        snowglobe = io.github.bogdanr.polyorama.agent.scene.snowglobe.SnowGlobeStore(this).also { it.start() }
        io.github.bogdanr.polyorama.agent.vms.VmsReady.start(this)
        // the entity's model gods: the chosen avatar's pack, ahead of the first summon (plan entity-v1, E5b)
        io.github.bogdanr.polyorama.agent.entity.EntityModels.start(this) {
            io.github.bogdanr.polyorama.core.entity.EntityAvatar.of(store.effectiveCluster(io.github.bogdanr.polyorama.agent.entity.Entity.AVATAR)).pack
        }
        bootMark("art = gallery.ArtStore(this).also { it.s")
        paint.publishLater()
        room = RoomService(this).also { it.start() }
        bootMark("room = RoomService(this).also { it.start")
        // The remote's wall order and the menu's walls follow the room (room plan v7, S6).
        // A floor projector makes the floor items appear in the menu (menu plan v6), no setting.
        val roomToRemote = {
            val g = room.geometry()
            val (o, a) = g.menuOrder(room.numbers())
            cluster.setRoom(o, a, g.room.spots.any { it.surface == io.github.bogdanr.polyorama.core.room.Surface.FLOOR })
        }
        bootMark("val roomToRemote = {")
        // A camera that answers lights up the camera items (menu plan v8): never a setting.
        cluster.kinectSource = { runCatching { kinect.status }.getOrNull() !in NO_CAMERA }
        bootMark("cluster.kinectSource = { runCatching { k")
        cluster.pongElsewhere = { pong.elsewhere }
        bootMark("cluster.pongElsewhere = { pong.elsewhere")
        cluster.adultOpen = { adult.unlocked }
        bootMark("cluster.adultOpen = { adult.unlocked }")
        // Tastez's card waits for its release (plan typing-v1); the learn service may not be up yet at the first layout.
        cluster.hidden = {
            val rel = runCatching { io.github.bogdanr.polyorama.core.learn.Releases.decode(store.doc.get(io.github.bogdanr.polyorama.core.learn.Releases.KEY)) }.getOrNull()
            (if (rel?.state(io.github.bogdanr.polyorama.core.learn.Pack.TYPING) == io.github.bogdanr.polyorama.core.learn.Release.RELEASED) emptySet()
            else setOf(io.github.bogdanr.polyorama.core.catalog.Catalog.TYPING)) + homeFacts.hidden() + lessonsHidden()
        }
        homeFacts.start()
        room.onChange(roomToRemote)
        bootMark("room.onChange(roomToRemote)")
        roomToRemote()
        bootMark("roomToRemote()")
        memberView.sync()
        bootMark("memberView.sync()")
        net = NetMonitor(this).also { it.start() }
        bootMark("net = NetMonitor(this).also { it.start()")
        journey = io.github.bogdanr.polyorama.agent.journey.JourneyService(this).also { it.start() }
        bootMark("journey = journey.JourneyService(this).a")
        learn = io.github.bogdanr.polyorama.agent.learn.LearnService(this).also { it.start() }
        bootMark("learn = learn.LearnService(this).also {")
        sport = io.github.bogdanr.polyorama.agent.sport.SportService(this).also { it.start() }
        bootMark("sport = sport.SportService(this).also {")
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
        bootMark("})")
        lamp.adopt()
        bootMark("lamp.adopt()")
        thread(name = "guard", isDaemon = true) { guardLoop() }
        bootMark("thread(name = guard, isDaemon = true) { ")
        lamp.start()
        bootMark("lamp.start()")
        thread(name = "sntp", isDaemon = true) { sntpLoop() }
        bootMark("thread(name = sntp, isDaemon = true) { s")
        // Boot on power by default (owner rule); pref "power_on_mode" 0 standby / 1 direct / 2 memory.
        thread(name = "power-on-mode", isDaemon = true) { TvSystem.ensurePowerMode(this, prefs().getInt("power_on_mode", 1)) }
        bootMark("thread(name = power-on-mode, isDaemon = ")
        server = ApiServer(this, PORT).also { it.start() }
        bootMark("server = ApiServer(this, PORT).also { it")
        nsd = Discovery(this).also { it.start() }
        localName = LocalName(this).also { it.start() } // http://polyorama.local/
        dial = io.github.bogdanr.polyorama.agent.cast.DialServer(this).also { it.start() }
        mirror = io.github.bogdanr.polyorama.agent.cast.MirrorHost(this).also { it.start() }
        bootMark("nsd = Discovery(this).also { it.start() ")
        kinect.start()
        bootMark("kinect.start()")
        kinectFx.start()
        bootMark("kinectFx.start()")
        // The built-in camera's NVR stream, only where it was switched on (camera-aware CH6).
        runCatching { io.github.bogdanr.polyorama.agent.camkey.BuiltInNvr.follow(this) }.onFailure { AgentLog.add("camera: NVR: ${it.message}") }
        roomLight.start()
        bluetooth.start()
        bootMark("bluetooth.start()")
        midi.start()
        try { tutorial.start(); tutorialUp = true } catch (e: Exception) { CrashLog.caught("tutorial start", e) }
        bootMark("midi.start()")
        io.github.bogdanr.polyorama.agent.audio.Volume.start(this)
        bootMark("audio.Volume.start(this)")
        io.github.bogdanr.polyorama.agent.launcher.PickerOverlay.watch(this)
        // A pad's PS button goes home / opens the quick menu over any app (Controller Live plan, CL2).
        io.github.bogdanr.polyorama.agent.gamepad.PadKeys.ensureEnabled(this)
        bootMark("gamepad.PadKeys.ensureEnabled(this)")
        io.github.bogdanr.polyorama.agent.gamepad.PadKeys.guardScreens(application)
        bootMark("gamepad.PadKeys.guardScreens(application")
        // Controller Live's model and lines (~4 s of CPU the first time): ready before a pad needs them
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            android.os.SystemClock.sleep(30_000)
            try { io.github.bogdanr.polyorama.agent.launcher.ControllerActivity.loadMesh(this) } catch (e: Exception) { CrashLog.caught("controller model", e) }
        }, "pad-model").start()
        bootMark("}, pad-model).start()")
        io.github.bogdanr.polyorama.agent.audio.LowLatencyAudio.start(this)
        io.github.bogdanr.polyorama.agent.brand.BootAnim.start(this) // Polyorama boot splash + power-on logo over the vendor's (every panel we know, root not needed)
        RemoteKeys.start() // the Bluetooth remote's focus buttons, where there is no focus motor
        HY450Radio.start(this) // snappy plan v1: Bluetooth-remote apps off, once per start (HY450, root only if needed)
        ColourTestOverlay.onKey = ::colourKey
        LightPicture.refresh(this) // a room light's picture left on by a crash or restart goes back
        ColourMatch.start(this) // this projector's colour correction back on the wall (root only; nothing to do at 100, 100, 100)
        DarkCpu.start(this) // lowest CPU speed while the lamp is off (root only)
        FanErrorGuard.start(this) // HY300 Pro+: the firmware's fan-error shutdown held off while the lamp is off (root only)
        runCatching { roomAudio.warmIfFeeding() } // the room speakers' mix compiled before its first sound
        Hardening.start(this) // silent root, the family's debloat profile, factory backdoors off (every start, root only)
        FocusGuard.start(this) // HY450: the projector's own autofocus off, and a lens move nobody asked for logged (focus-v2 FX7)
        Port80.start() // http://<projector>/ with no port: the kernel hands port 80 to the API port (every start, root only)
        SetupHotspot.clean() // a crash with the Wi-Fi screen open
        WifiJoin.start(this) // a network saved as WPA3 only also reaches WPA2-only access points (Android 11, root only)
        WifiWatchdog.start(this) // offline with a saved network in range: Wi-Fi restarted, as a power-cycle would (root only)
        bootMark("audio.LowLatencyAudio.start(this)")
        muse.start()
        bootMark("muse.start()")
        adult.start()
        bootMark("adult.start()")
        io.github.bogdanr.polyorama.agent.launcher.MusicLibrary.warm(this) // snappy plan v1: Music opens without a scan
        booted = true
        instance = this
        profile.stop()
        AgentLog.add("startup: booted in ${SystemClock.elapsedRealtime() - bootStart} ms off the main thread (${SystemClock.elapsedRealtime() - bootT0} ms since onCreate); slow steps: " + bootSlow.joinToString(", ").ifEmpty { "none" } + "; on the main thread: " + bootSlowMain.joinToString(", ").ifEmpty { "none" })
    }

    /** The launcher settings changed (API, action): tell the event stream. */
    fun publishLauncher() { server?.publishLauncher() }

    /**
     * The colour test on this wall (plan colour-test v1): [option] is a [io.github.bogdanr.polyorama.core.colour.TestColour]
     * id, or `off` to end it. False where we may not draw over apps.
     */
    fun colourTest(option: String): Boolean {
        if (option == io.github.bogdanr.polyorama.core.colour.ColourTest.OFF) { ColourTestOverlay.hide(); return true }
        val c = io.github.bogdanr.polyorama.core.colour.TestColour.byId(option) ?: return false
        val l = io.github.bogdanr.polyorama.agent.launcher.L10n.wrap(this)
        val name = l.getString(when (c) {
            io.github.bogdanr.polyorama.core.colour.TestColour.WHITE -> R.string.colour_white
            io.github.bogdanr.polyorama.core.colour.TestColour.RED -> R.string.colour_red
            io.github.bogdanr.polyorama.core.colour.TestColour.GREEN -> R.string.colour_green
            io.github.bogdanr.polyorama.core.colour.TestColour.BLUE -> R.string.colour_blue
            io.github.bogdanr.polyorama.core.colour.TestColour.BLACK -> R.string.colour_black
        })
        return ColourTestOverlay.show(this, c, cluster.prefs.wall + 1, name, l.getString(R.string.colour_test_keys))
    }

    /**
     * The colour test on every wall of this room, started at this wall's remote: this wall leads,
     * so its Left / Right step all of them and any other key ends it everywhere.
     */
    fun colourTestRoom(option: String = io.github.bogdanr.polyorama.core.colour.TestColour.WHITE.id) {
        val (r, err) = io.github.bogdanr.polyorama.core.actions.Actions.resolve(io.github.bogdanr.polyorama.core.actions.Actions.COLOUR_TEST, mapOf("colour" to option))
        if (r == null) { AgentLog.add("colour test: $err"); return }
        val off = option == io.github.bogdanr.polyorama.core.colour.ColourTest.OFF
        if (!off) ColourTestOverlay.lead = true
        val res = actions.runAll(r, exempt = true, who = "remote", only = room.units().toSet())
        for ((u, x) in res) if (!x.ok) AgentLog.add("colour test on ${store.member(u)?.name ?: u}: ${x.result}")
    }

    /** A key on the test field: [step] -1 / +1 = the colour before / after, 0 = end. */
    private fun colourKey(step: Int) {
        val cur = ColourTestOverlay.showing ?: return
        val option = if (step == 0) io.github.bogdanr.polyorama.core.colour.ColourTest.OFF else cur.step(step).id
        Thread({
            try {
                if (ColourTestOverlay.lead) colourTestRoom(option)
                else {
                    lamp.touch("colour test key")
                    colourTest(option)
                }
            } catch (e: Exception) { CrashLog.caught("colour test key", e) }
        }, "colour-key").start()
    }

    /**
     * Show this wall's number, name and address for a few seconds (Identify): over whatever is
     * playing where we may draw over apps, else on the launcher. False when neither is possible.
     */
    fun identifyHere(): Boolean {
        val p = cluster.prefs
        if (IdentifyOverlay.can(this)) {
            IdentifyOverlay.show(this, p.wall + 1, "${p.name} · ${ipv4() ?: "?"}", p.wall)
            return true
        }
        val h = HomeActivity.current ?: return false
        h.runOnUiThread { h.identify() }
        return true
    }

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
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("p2p") } // not a mirrored phone's own little network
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
        if (!booted) { AgentLog.add("agent: stopped before it finished booting"); super.onDestroy(); return }
        lamp.stop()
        adultOrNull?.stop()
        nsd?.stop()
        localName?.stop()
        dial?.stop()
        mirror?.stop()
        netOrNull?.stop()
        memberView.stop()
        kinect.stop()
        instrument.shutdown()
        muse.stop()
        bluetooth.stop()
        midi.stop()
        tutorialOrNull?.stop()
        room.stop()
        store.stop()
        presets.stop()
        cluster.stop()
        telemetry.stop()
        statsIfStarted?.stop()
        unregisterReceiver(screenReceiver)
        server?.close()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
