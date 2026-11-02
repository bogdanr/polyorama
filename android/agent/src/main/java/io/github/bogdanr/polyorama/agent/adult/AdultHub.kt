package io.github.bogdanr.polyorama.agent.adult

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Events
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.agent.scene.ScenePreview
import io.github.bogdanr.polyorama.agent.video.VideoLibrary
import io.github.bogdanr.polyorama.core.adult.AdultGate
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.adult.AdultPin
import io.github.bogdanr.polyorama.core.adult.AdultPresence
import io.github.bogdanr.polyorama.core.adult.BodyRead
import io.github.bogdanr.polyorama.core.adult.Bio
import io.github.bogdanr.polyorama.core.adult.BodyHold
import io.github.bogdanr.polyorama.core.adult.BodyScene
import io.github.bogdanr.polyorama.core.adult.NightLog
import io.github.bogdanr.polyorama.core.adult.Phase
import io.github.bogdanr.polyorama.core.adult.Voice
import io.github.bogdanr.polyorama.core.muse.MuseSnap
import io.github.bogdanr.polyorama.agent.muse.MuseHub
import io.github.bogdanr.polyorama.core.adult.IntimacyFeed
import io.github.bogdanr.polyorama.core.adult.IntimacyState
import io.github.bogdanr.polyorama.core.adult.SimDirector
import io.github.bogdanr.polyorama.core.adult.SimMode
import io.github.bogdanr.polyorama.core.adult.SimPosture
import io.github.bogdanr.polyorama.core.adult.SimScript
import io.github.bogdanr.polyorama.core.kinect.BodyFrame
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.io.File
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The adult section on this unit (adult plan v2): the per-boot lock, the simulated partner, the
 * reading of the couple ([IntimacyFeed]) and its push to the other walls, presence start and the
 * Crescendo sound. One per agent ([AgentService.adult]).
 *
 * Where the reading happens: on the unit that has input, i.e. its own Kinect or an active
 * simulator. It pushes the small [IntimacyState] (no grid, no images) to every member 4 times a
 * second; walls without input render from that. With no input anywhere, every wall computes its
 * own (the Crescendo timed arc is deterministic from the scene's shared start time).
 */
class AdultHub(private val svc: AgentService) {
    // Asked on every render (is 18+ open?): the boot id never changes while the unit is up and the
    // unlock file is only written here, so both are read from disk once (fast start).
    val gate = AdultGate(::bootId, object : AdultGate.Store {
        private val f = File(svc.filesDir, "adult_unlock.txt")
        @Volatile private var cached: Any? = UNREAD
        override fun read(): String? {
            val c = cached
            if (c !== UNREAD) return c as String?
            return runCatching { f.readText() }.getOrNull().also { cached = it }
        }
        override fun write(v: String?) { if (v == null) f.delete() else f.writeText(v); cached = v }
    })
    val sim = SimDirector()
    private val feed = IntimacyFeed()
    private val sound = AdultSound()

    // ---- Headband and microphones (adult-muse plan v1): optional, silent when absent ----------
    private val dir = File(svc.filesDir, "adult")
    private val baseFile = File(dir, "baseline.txt")
    private val micFile = File(dir, "mic_side.txt")
    val afterglowDir = File(dir, "afterglow")
    private val snap = MuseSnap()
    private val readySnap by lazy { MuseSnap() }
    private val serveSnap by lazy { MuseSnap() }
    /** The band paired to another projector, read over the cluster when this one has none. */
    private val peerBand = PeerBand { svc.store.peerAddrs() }
    /** The couple stays on the wall while the tracker drops them and the bed still moves. */
    private val hold = BodyHold()
    private var motionTouchMs = 0L
    private var lampTouchMs = 0L
    private var voice = Voice()
    private val night = NightLog()
    private var ear: AdultEar? = null
    private var lastStepMs = 0L
    private var hush = 1f
    private var lastPhase = Phase.REST
    private var nightName: String? = null
    @Volatile private var bio: Bio? = null
    /** elapsedRealtime of [state] (renderers move her beat phase on from it). */
    @Volatile var stateAtMs = 0L; private set
    private val saver = Executors.newSingleThreadExecutor { r -> Thread(r, "adult-afterglow").apply { isDaemon = true } }

    /** What this wall's renderer draws from: the composed room, its reading, and the simulated
     *  bodies' poses (camera frame; drawn on the wall as figures, not from the coarse grid). */
    class Frame(val scene: BodyScene, val read: BodyRead, val atMs: Long, val poses: List<io.github.bogdanr.polyorama.core.adult.SimPose> = emptyList())

    @Volatile var frame: Frame? = null; private set
    @Volatile var state = IntimacyState(); private set
    /** Where [state] comes from: kinect, sim, arc, peer:<unit>, none. */
    @Volatile var source = "none"; private set
    @Volatile private var peerAt = 0L
    @Volatile private var peerFrom = ""

    // The raw Kinect feed (only while an adult scene runs, or presence start is armed).
    @Volatile private var body: BodyFrame? = null
    @Volatile private var bodyAt = 0L
    private val listener: (BodyFrame) -> Unit = { f -> body = f; bodyAt = SystemClock.elapsedRealtime() }
    private var listening = false

    @Volatile private var running = true
    private var simT0 = SystemClock.elapsedRealtime()
    private var lastPush = 0L
    private var lastEvent = 0L
    private var lastEventKey = ""
    private var wasActive = false
    private var presenceSince = -1L
    private var presenceQuietUntil = 0L
    private val pushing = AtomicBoolean(false)
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "adult-push").apply { isDaemon = true } }

    val unlocked: Boolean get() = gate.isUnlocked()

    /** Wrong-PIN brake of this wall (adult lock plan v3). */
    private val brake = AdultPin.Brake()

    fun start() {
        gate.onChange = ::gateChanged
        AdultLabels.open = { unlocked }
        AdultLabels.keys = AdultLabels.decode(svc.store.doc.get(AdultLabels.DOC_KEY))
        svc.store.onChange { es -> if (es.any { it.key == AdultLabels.DOC_KEY }) labelsChanged() }
        thread(name = "adult", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        sound.stop()
        listen(false)
        ear?.stop(); ear = null
    }

    private val bootIdOnce: String? by lazy { runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull() }
    private fun bootId(): String? = bootIdOnce

    // ---- The lock -------------------------------------------------------------------------------

    /**
     * Unlocks ([on]) or locks the section here and, unless the call came from a member
     * ([fromPeer]), on every member too. Returns false when this unit can't read its boot id.
     */
    fun setUnlocked(on: Boolean, who: String, fromPeer: Boolean): Boolean {
        val ok = if (on) gate.unlock() else { gate.lock(); true }
        AgentLog.add("adult: ${if (on) "unlocked" else "locked"} by $who")
        if (!fromPeer) {
            val action = if (on) "unlock" else "lock"
            for (addr in svc.store.peerAddrs()) net.execute {
                val r = Peers.request(addr, "POST", "/api/adult?action=$action", timeoutMs = 2500)
                if (!r.ok) AgentLog.add("adult: $action on $addr failed (${r.code})")
            }
        }
        return ok
    }

    private fun gateChanged(on: Boolean) {
        Events.publish("adult", Json.write(json()))
        // The Adult row and every 18+ item appear or go (Catalog.rows), on this unit's menu.
        svc.cluster.relayout()
        VideoLibrary.touch()
        if (!on) {
            sound.stop()
            sim.mode = SimMode.OFF
            enforce()
        }
    }

    // ---- PIN (adult lock plan v3) -------------------------------------------------------------

    val pinSet: Boolean get() = !svc.store.doc.get(AdultPin.DOC_KEY).isNullOrEmpty()

    /**
     * Unlocks with [pin] (and on every member). With no PIN set yet, [pin] becomes the PIN.
     * Returns null, or why not: `pin_wait:<s>`, `pin_wrong`, `pin_format`, or a boot-id error.
     */
    fun unlockWithPin(pin: String, who: String): String? {
        if (!AdultPin.valid(pin)) return "pin_format"
        val wait = brake.waitMs()
        if (wait > 0) return "pin_wait:${(wait + 999) / 1000}"
        val stored = svc.store.doc.get(AdultPin.DOC_KEY)
        if (stored.isNullOrEmpty()) {
            svc.store.put(AdultPin.DOC_KEY, AdultPin.hash(pin), "18+ PIN set by $who")
            AgentLog.add("adult: PIN created by $who")
        } else if (!AdultPin.check(stored, pin)) {
            brake.miss()
            AgentLog.add("adult: wrong PIN from $who")
            return "pin_wrong"
        }
        brake.ok()
        return if (setUnlocked(true, who, fromPeer = false)) null else "boot id unreadable; stays locked"
    }

    /** Changes the PIN: the section must be open and [old] right. Null, or why not. */
    fun changePin(old: String, new: String, who: String): String? {
        if (!unlocked) return AdultGate.LOCKED
        if (!AdultPin.valid(new)) return "pin_format"
        val stored = svc.store.doc.get(AdultPin.DOC_KEY)
        if (!stored.isNullOrEmpty() && !AdultPin.check(stored, old)) { brake.miss(); return "pin_wrong" }
        svc.store.put(AdultPin.DOC_KEY, AdultPin.hash(new), "18+ PIN changed by $who")
        AgentLog.add("adult: PIN changed by $who")
        return null
    }

    /** Forgets the PIN (owner, `/api/dev/adult/pin-reset`): the next unlock sets a new one. */
    fun resetPin(who: String) {
        lockNow(who)
        svc.store.put(AdultPin.DOC_KEY, null, "18+ PIN reset by $who")
        brake.ok()
        AgentLog.add("adult: PIN reset by $who")
    }

    private fun lockNow(who: String) = setUnlocked(false, who, fromPeer = false)

    // ---- Labels (adult lock plan v3) ----------------------------------------------------------

    /** Labels [key] 18+ ([on]) or not, for the whole cluster. Null, or why not. */
    fun setLabel(key: String, on: Boolean, who: String): String? {
        if (!unlocked) return AdultGate.LOCKED
        if (!AdultLabels.valid(key)) return "key=scene:<id>|video:<file>|gallery:<slot>"
        if (key in AdultLabels.BUILT_IN) return if (on) null else "built-in adult scenes are always 18+"
        val cur = AdultLabels.decode(svc.store.doc.get(AdultLabels.DOC_KEY))
        val next = if (on) cur + key else cur - key
        if (next == cur) return null
        svc.store.put(AdultLabels.DOC_KEY, AdultLabels.encode(next), "18+ ${if (on) "label" else "unlabel"} $key by $who")
        AgentLog.add("adult: ${if (on) "labelled" else "unlabelled"} $key by $who")
        return null
    }

    /** Drops [key]'s label (content deleted), whatever the lock state. */
    fun forget(key: String) {
        val cur = AdultLabels.decode(svc.store.doc.get(AdultLabels.DOC_KEY))
        if (key in cur) svc.store.put(AdultLabels.DOC_KEY, AdultLabels.encode(cur - key), "18+ label dropped: $key deleted")
    }

    private fun labelsChanged() {
        AdultLabels.keys = AdultLabels.decode(svc.store.doc.get(AdultLabels.DOC_KEY))
        Events.publish("adult", Json.write(json()))
        svc.cluster.relayout()
        VideoLibrary.touch()
        if (!unlocked) enforce()
    }

    /**
     * While locked, nothing 18+ stays on this wall (adult lock plan v3): an 18+ scene or gallery
     * collection stops (back to the menu), a trial ends, and the video player skips 18+ clips
     * ([io.github.bogdanr.polyorama.agent.video.VideoDraw]) or stops when only those are left.
     */
    private fun enforce() {
        if (unlocked) return
        ScenePreview.active(svc.showMs())?.takeIf { Scenes.hiddenNow(it.def, it.params) }?.let {
            ScenePreview.stop()
            HomeActivity.current?.sceneTrialChanged()
        }
        val s = svc.cluster.view().state
        if (s.overlay != Overlay.SCENE) return
        val d = Scenes.byId(s.scene) ?: return
        val stop = Scenes.hiddenNow(d, d.normalize(s.params)) ||
            (d == Scenes.VIDEO && VideoLibrary.readBook(svc).playable { !AdultLabels.videoHidden(it.file) } == null)
        if (stop) {
            AgentLog.add("adult: '${d.id}' stopped, 18+ and locked")
            svc.cluster.stopScene()
        }
    }

    // ---- What runs ------------------------------------------------------------------------------

    class Active(val def: SceneDef, val params: List<Int>, val t0Ms: Long)

    /** The adult scene this wall shows now (shared state or a trial here), or null. */
    fun active(): Active? {
        ScenePreview.active(svc.showMs())?.let { t -> return if (t.def.adult) Active(t.def, t.params, t.t0Ms) else null }
        val s = svc.cluster.view().state
        if (s.overlay != Overlay.SCENE) return null
        val d = Scenes.byId(s.scene)?.takeIf { it.adult } ?: return null
        return Active(d, d.normalize(s.params), s.sceneT0)
    }

    private fun activeDef(): SceneDef? = active()?.def

    private fun camera(): Boolean = runCatching { svc.cluster.kinectSource() }.getOrDefault(false)

    /** Timed arc length in minutes (Crescendo `arc` = 20/40/60), 0 = follow the room. */
    private fun arcMin(a: Active): Float =
        if (a.def.index("arc") >= 0) a.def.option(a.params, "arc").toFloatOrNull() ?: 0f else 0f

    private fun opt(a: Active, key: String, def: String): String = if (a.def.index(key) >= 0) a.def.option(a.params, key) else def

    // ---- The loop -------------------------------------------------------------------------------

    private fun loop() {
        while (running) {
            try {
                step()
            } catch (e: Throwable) {
                AgentLog.add("adult: ${e.javaClass.simpleName}: ${e.message}")
                Thread.sleep(1000)
            }
            Thread.sleep(if (wasActive) 66 else 250)
        }
    }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        val open = unlocked
        val a = if (open) active() else null
        if (a == null) {
            if (wasActive) {
                wasActive = false
                sound.stop()
                endNight()
                frame = null
                // Stopped by hand: presence doesn't start it again at once.
                presenceQuietUntil = now + PRESENCE_QUIET_MS
                publish(now, force = true)
            }
            val armed = open && presenceArmed()
            listen(armed)
            if (armed) presence(now)
            return
        }
        if (!wasActive) { wasActive = true; simT0 = now; presenceSince = -1L; startNight() }
        val dtS = if (lastStepMs == 0L) 0.066f else ((now - lastStepMs) / 1000f).coerceIn(0f, 1f)
        lastStepMs = now
        listen(camera())
        ears(camera())
        bio = localBio(snap) ?: if (camera() || sim.mode != SimMode.OFF) { peerBand.want(); peerBand.reading()?.bio } else null
        val f = body?.takeIf { now - bodyAt < 1000 }
        val input = f != null || sim.mode != SimMode.OFF
        val local = input || arcMin(a) > 0f || now - peerAt > PEER_STALE_MS
        if (local) {
            val show = svc.showMs()
            val base = if (f != null) BodyScene.of(f).let { BodyScene(show, it.pitchDeg, it.mountH, it.w, it.h, it.cells, it.people) }
                else BodyScene.empty(show)
            // Lying down the tracker flickers; the depth motion says they are still there (BodyHold).
            val motion = if (f != null) motionLevel(now) else -1f
            val held = if (f != null) hold.step(now, base, motion) else base
            // People moving here are people: the lamp's idle timer and its no-input cap must not
            // end the night while the tracker flickers (an empty room is otherwise "idle").
            if (f != null && motion >= BodyHold.MOVING && (held.realPeople.isNotEmpty() || hold.holding) && now - lampTouchMs > 30_000) {
                lampTouchMs = now
                runCatching { svc.lamp.touch("adult scene: people moving") }
            }
            val scene = sim.apply(held, (now - simT0) / 1000f)
            feed.crescendo.pace = when (opt(a, "intensity", "hot")) { "gentle" -> 0.6f; "wild" -> 1.7f; else -> 1f }
            val e = ear
            voice.step(now, dtS, e?.drain().orEmpty(), scene.people, scene.realPeople.map { it.id }.toSet())
            val mic = maxOf(if (e?.live == true) voice.mic else 0f, 0.5f * hold.moving)
            val st = feed.step(scene, arcMin(a), a.t0Ms, linked = opt(a, "crescendo", "on") == "on", mic = mic,
                bio = bio, teaseOn = svc.settings.effective("adult_tease") == "true",
                voiceBlooms = voice.blooms, voiceBloomId = voice.bloomId)
            night.step(dtS, st, mic)
            // The afterglow over (or the scene ends, see endNight): the night's picture, if it was one.
            if (lastPhase == Phase.AFTERGLOW && st.phase != Phase.AFTERGLOW) saveAfterglow()
            lastPhase = st.phase
            frame = feed.last?.let { Frame(scene, it, now, sim.lastPoses) }
            state = st
            stateAtMs = now
            source = when { f != null -> "kinect"; sim.mode != SimMode.OFF -> "sim"; arcMin(a) > 0f -> "arc"; else -> "none" }
            if (input && now - lastPush >= PUSH_MS && (now - lastPush >= PUSH_IDLE_MS || changed(st))) { lastPush = now; lastPushed = st; push(st) }
        } else {
            frame = null
            source = "peer:$peerFrom"
        }
        // Sound on the wall with the input, else (no input anywhere) on wall 0 only.
        val hero = input || (local && svc.cluster.prefs.wall == 0)
        val gain = when (opt(a, "sound", "off")) { "quiet" -> 0.5f; "normal" -> 1f; else -> 0f }
        // The room hushes with it when it goes quiet (only when the microphones can tell).
        val e = ear
        val busy = maxOf(voice.mic, (state.energy * 2f).coerceAtMost(1f), if (state.touch) 1f else 0f)
        val hushWant = if (e?.live == true) 0.65f + 0.35f * busy else 1f
        hush += (hushWant - hush) * (1f - Math.exp(-dtS / 4.0).toFloat())
        val tempo = e?.rhythm?.now(now) ?: 0f
        if (hero) sound.tick(gain * hush, state, tempo) { voice.ownBeat(it) } else sound.stop()
        publish(now, force = false)
    }

    /** Worth a push before [PUSH_IDLE_MS]: a phase, touch or child change, or a visible step. */
    private fun changed(st: IntimacyState): Boolean {
        val p = lastPushed ?: return true
        return st.phase != p.phase || st.touch != p.touch || st.kid != p.kid || st.people != p.people ||
            st.sparks != p.sparks || st.voiceBlooms != p.voiceBlooms || st.wearer != p.wearer ||
            Math.abs(st.level - p.level) > 0.02f || Math.abs(st.tension - p.tension) > 0.04f
    }

    /** Pushes [st] to every member (fire and forget; skipped while the last push still runs). */
    private fun push(st: IntimacyState) {
        val now = SystemClock.elapsedRealtime()
        // A member without the adult section (older build: 404) is asked again only every minute.
        val peers = svc.store.peerAddrs().filter { (noAdultUntil[it] ?: 0L) < now }
        if (peers.isEmpty() || !pushing.compareAndSet(false, true)) return
        net.execute {
            try {
                val body = st.encode().toByteArray()
                for (addr in peers) {
                    val r = Peers.request(addr, "POST", "/api/adult/state", timeoutMs = 600, body = body, contentType = "text/plain", connectMs = 400)
                    if (r.code == 404) noAdultUntil[addr] = SystemClock.elapsedRealtime() + 60_000L else noAdultUntil.remove(addr)
                }
            } finally { pushing.set(false) }
        }
    }
    private val noAdultUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var lastPushed: IntimacyState? = null

    /** A member's reading (`POST /api/adult/state`); ignored while this unit has its own input. */
    fun offer(text: String, from: String): Boolean {
        val st = IntimacyState.decode(text) ?: return false
        val now = SystemClock.elapsedRealtime()
        val ownInput = sim.mode != SimMode.OFF || (body != null && now - bodyAt < 1000)
        if (ownInput) return true
        peerAt = now
        peerFrom = from
        state = st
        stateAtMs = now
        return true
    }

    private fun listen(on: Boolean) {
        if (on == listening) return
        listening = on
        val link = svc.kinect.link
        if (on) link.listen(listener) else { link.unlisten(listener); body = null }
    }

    /** Events for HA and the web UI: on a phase or touch change, and every 2 s while it runs. */
    private fun publish(now: Long, force: Boolean) {
        val s = state
        val key = "${s.phase.id}:${s.touch}:${s.kid}:${wasActive}"
        if (!force && key == lastEventKey && now - lastEvent < 2000) return
        lastEventKey = key
        lastEvent = now
        Events.publish("adult", Json.write(json()))
    }

    // ---- Headband, microphones, the night (adult-muse plan v1) -----------------------------------

    /** A new adult scene: the band's reading starts over from the last night's resting rate. */
    /** The room's depth motion 0..1 (the state poll kept at 1 s while the night runs), -1 unknown. */
    private fun motionLevel(now: Long): Float {
        val k = runCatching { svc.kinect }.getOrNull() ?: return -1f
        if (now - motionTouchMs > 5000) { motionTouchMs = now; k.touch() }
        return BodyHold.level(k.motionCells())
    }

    private fun startNight() {
        hold.reset()
        val (bpm, conf) = runCatching {
            baseFile.readText().trim().split(' ').let { it[0].toFloat() to it[1].toFloat() }
        }.getOrDefault(Float.NaN to 0f)
        feed.newNight(bpm, conf)
        voice = runCatching {
            micFile.readText().trim().split(' ').let { Voice(it[0].toInt(), it[1].toInt()) }
        }.getOrDefault(Voice())
        night.reset()
        lastStepMs = 0L; hush = 1f; lastPhase = Phase.REST
        nightName = "afterglow-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".png"
    }

    /** The scene ended: keep what was learned, save the night's picture, close the microphones. */
    private fun endNight() {
        ears(false)
        runCatching {
            dir.mkdirs()
            val b = feed.baseline
            if (b.confidence >= 0.2f) baseFile.writeText("${b.bpm} ${b.confidence}")
            if (voice.sign != 0) micFile.writeText("${voice.sign} ${voice.signVotes}")
        }.onFailure { AgentLog.add("adult: keep baseline: ${it.message}") }
        saveAfterglow()
        bio = null
    }

    /** Renders and writes the night's picture off the hub thread (same name all night: the latest wins). */
    private fun saveAfterglow() {
        if (!night.worthSaving()) return
        val name = nightName ?: return
        val samples = night.samples
        val withBand = night.bio
        saver.execute {
            try {
                afterglowDir.mkdirs()
                val bmp = AfterglowArt.render(samples, withBand)
                val tmp = File(afterglowDir, "$name.tmp")
                tmp.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
                tmp.renameTo(File(afterglowDir, name))
                AgentLog.add("adult: afterglow picture saved")
            } catch (t: Throwable) {
                io.github.bogdanr.polyorama.agent.CrashLog.caught("adult afterglow", t)
            }
        }
    }

    /** The night's pictures, newest first (only while unlocked; the caller checks). */
    fun afterglows(): List<File> =
        afterglowDir.listFiles { f -> f.name.startsWith("afterglow-") && f.name.endsWith(".png") }?.sortedByDescending { it.name }.orEmpty()

    /** Deletes one picture ([name]) or all of them (null), and the stored resting rate with all. */
    fun deleteAfterglow(name: String?): Boolean {
        if (name == null) {
            afterglows().forEach { it.delete() }
            baseFile.delete()
            return true
        }
        val f = afterglows().firstOrNull { it.name == name } ?: return false
        return f.delete()
    }

    /** The microphones, on the unit whose Kinect reads the room, while an adult scene runs. */
    private fun ears(on: Boolean) {
        if (on && ear == null) ear = AdultEar(svc.kinect, svc.kinect.link).also { it.start() }
        else if (!on && ear != null) { ear?.stop(); ear = null }
    }

    /** The headband's reading now, or null (no band, or not streaming a pulse). Keeps it streaming. */
    /** This unit's own band, or null (none, not streaming, no pulse sensor). */
    private fun localBio(snap: MuseSnap): Bio? {
        val m = try { svc.muse } catch (_: Throwable) { return null }
        if (m.state == MuseHub.State.NO_HEADBAND || m.state == MuseHub.State.UNSUPPORTED) return null
        m.lease(3000)
        if (m.state != MuseHub.State.STREAMING) return null
        m.snapshot(snap)
        if (!snap.ppgLive) return null
        fun f(v: Double) = if (v.isFinite()) v.toFloat() else 0f
        return Bio(
            bpm = f(snap.bpm), locked = snap.heartLocked, beatPhase = f(snap.beatPhase).coerceIn(0f, 1f),
            motion = f(snap.motion),
            headRate = Math.sqrt(snap.pitchRate * snap.pitchRate + snap.rollRate * snap.rollRate + snap.yawRate * snap.yawRate).toFloat(),
            pitchDeg = if (snap.imuLive) f(snap.pitch) else Float.NaN,
            clench = snap.eegLive && snap.clenching, calm = f(snap.calm),
            eegOk = snap.eegLive && snap.allGood,
        )
    }

    /**
     * `GET /api/adult/band` for a member whose wall runs the scene (PeerBand): this unit's own band
     * only (never one it reads from elsewhere), the same aggregates the scene uses, no raw waves.
     */
    fun bandJson(): Json.Obj {
        val m = try { svc.muse } catch (_: Throwable) { null }
        return synchronized(serveSnap) {
            m?.snapshot(serveSnap)
            val b = if (m != null) localBio(serveSnap) else null
            Json.obj(
                "unit" to svc.store.unitId,
                "state" to (m?.state?.id ?: "no_headband"),
                "battery_pct" to (if (m != null) serveSnap.batteryPct.takeIf { it >= 0 }?.let { Math.round(it) } else null),
                "pulse_live" to (b != null),
                "bpm" to b?.bpm, "locked" to b?.locked, "beat_phase" to b?.beatPhase, "motion" to b?.motion,
                "head_rate" to b?.headRate, "pitch" to b?.pitchDeg?.takeIf { it.isFinite() },
                "clench" to b?.clench, "calm" to b?.calm, "eeg_ok" to b?.eegOk,
            )
        }
    }

    /** What the owner checks before the night (web Adult tab): no numbers about her, only readiness. */
    fun readyJson(): Json.Obj {
        val m = try { svc.muse } catch (_: Throwable) { null }
        val b = bio
        val e = ear
        // No band streaming here: the one paired to another projector, if any (PeerBand).
        val here = m?.state == MuseHub.State.STREAMING || m?.state == MuseHub.State.IDLE
        val far = if (here) null else { peerBand.want(); peerBand.reading() }
        return Json.obj(
            "headband" to (far?.state ?: m?.state?.id ?: "no_headband"),
            "headband_unit" to far?.unit,
            "battery_pct" to (far?.batteryPct ?: m?.let { h -> synchronized(readySnap) { h.snapshot(readySnap); readySnap.batteryPct.takeIf { it >= 0 }?.let { Math.round(it) } } }),
            "pulse" to (b?.ok == true || far?.bio?.ok == true),
            "microphones" to (e?.live == true),
            "mic_side_known" to (voice.sign != 0),
            "baseline_known" to (feed.baseline.confidence >= 0.2f || baseFile.exists()),
            "tease" to (svc.settings.effective("adult_tease") == "true"),
            "afterglows" to afterglows().size,
        )
    }

    // ---- Presence start (8.4) --------------------------------------------------------------------

    private fun presenceScene(): SceneDef? =
        svc.settings.effective("adult_presence")?.takeIf { it != "off" }?.let { Scenes.byId(it) }?.takeIf { it.adult }

    private fun presenceArmed() = camera() && presenceScene() != null

    private fun presence(now: Long) {
        val def = presenceScene() ?: return
        if (now < presenceQuietUntil) return
        val f = body?.takeIf { now - bodyAt < 1000 }
        val people = f?.people.orEmpty()
        val kid = people.any { IntimacyFeed.isKid(it) }
        val min = svc.settings.effective("adult_presence_min_people")?.toIntOrNull() ?: 2
        val window = svc.settings.effective("adult_presence_window") ?: "any"
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val may = AdultPresence.mayStart(true, def.id, people.size, min, kid, window, hour, adultRunning = false)
        if (!may) { presenceSince = -1L; return }
        if (presenceSince < 0) presenceSince = now
        if (now - presenceSince < AdultPresence.HOLD_MS) return
        presenceSince = -1L
        // Nothing else of the room is taken over: only from the menu or the ambient field.
        val ov = svc.cluster.view().state.overlay
        if (ov != Overlay.MENU && ov != Overlay.AMBIENT) { presenceQuietUntil = now + PRESENCE_QUIET_MS; return }
        AgentLog.add("adult: presence starts '${def.id}' (${people.size} people)")
        svc.cluster.startScene(def, ScenePrefs(svc).params(def), java.util.Random().nextLong() and 0xFFFF_FFFFL)
    }

    // ---- The simulator (2.4) ---------------------------------------------------------------------

    /** `POST /api/adult/sim`: null = applied, else the error. */
    fun setSim(q: Map<String, String>): String? {
        q["mode"]?.let { sim.mode = SimMode.byId(it) ?: return "mode=${SimMode.ids.joinToString("|")}" }
        q["script"]?.let { sim.script = SimScript.byId(it) ?: return "script=${SimScript.ids.joinToString("|")}"; simT0 = SystemClock.elapsedRealtime() }
        q["gap"]?.let { sim.gap = it.toFloatOrNull()?.coerceIn(-0.2f, 3f) ?: return "gap=metres" }
        q["speed"]?.let { sim.speed = it.toFloatOrNull()?.coerceIn(0.25f, 4f) ?: return "speed=0.25..4" }
        q["energy"]?.let { sim.energy = it.toFloatOrNull()?.coerceIn(-1f, 1f) ?: return "energy=0..1 (-1 = script)" }
        q["side"]?.let { sim.side = if (it == "left" || it == "-1") -1 else 1 }
        q["seed"]?.let { sim.seed = it.toLongOrNull() ?: return "seed=number" }
        q["posture"]?.let {
            sim.posture = if (it == "auto") null else SimPosture.values().firstOrNull { p -> p.name.equals(it, true) } ?: return "posture=auto|standing|sitting|lying"
        }
        if (q["x"] != null || q["z"] != null) {
            if (q["x"] == "" || q["x"] == "auto") { sim.manualX = null; sim.manualZ = null }
            else {
                sim.manualX = q["x"]?.toFloatOrNull()?.coerceIn(-3f, 3f) ?: sim.manualX
                sim.manualZ = q["z"]?.toFloatOrNull()?.coerceIn(0.6f, 6f) ?: sim.manualZ
            }
        }
        if (q["restart"] == "1") simT0 = SystemClock.elapsedRealtime()
        return null
    }

    fun simJson(): Json.Obj = Json.obj(
        "mode" to sim.mode.id, "script" to sim.script.id, "gap" to sim.gap, "speed" to sim.speed,
        "energy" to sim.energy, "side" to (if (sim.side < 0) "left" else "right"), "seed" to sim.seed,
        "posture" to (sim.posture?.name?.lowercase() ?: "auto"), "x" to sim.manualX, "z" to sim.manualZ,
        "modes" to SimMode.ids, "scripts" to SimScript.ids,
        "people" to frame?.scene?.people?.map { p ->
            Json.obj("id" to p.id, "sim" to (p.id in frame!!.scene.sim), "x" to r2(p.x), "z" to r2(p.z),
                "height" to r2(p.height), "posture" to p.postureName, "energy" to r2(p.energy))
        },
    )

    // ---- JSON ------------------------------------------------------------------------------------

    fun stateJson(s: IntimacyState = state): Json.Obj = Json.obj(
        "people" to s.people, "simulated" to s.sim, "distance_m" to r2(s.distance), "tension" to r2(s.tension),
        "touch" to s.touch, "touch_s" to r2(s.touchAgeS), "touches_10min" to s.touches, "energy" to r2(s.energy),
        "level" to r2(s.level), "level_pct" to Math.round(s.level * 100), "phase" to s.phase.id, "kid_blackout" to s.kid,
        "bpm" to Math.round(s.bpm),
        "headband" to r2(s.bio), "sparks" to s.sparks, "wearer" to s.wearer, "voice_blooms" to s.voiceBlooms,
    )

    fun json(): Json.Obj {
        val open = unlocked
        val a = if (open) active() else null
        return Json.obj(
            "unlocked" to open,
            "pin_set" to pinSet,
            "pin_wait_s" to (brake.waitMs() + 999) / 1000,
            // What is labelled 18+ (only while open: a locked wall doesn't say what it hides).
            "labels" to (if (open) (AdultLabels.BUILT_IN + AdultLabels.keys).sorted() else null),
            "built_in" to (if (open) AdultLabels.BUILT_IN.sorted() else null),
            "scenes" to Scenes.adult.map { it.id },
            "running" to a?.def?.id,
            // The running scene's settings and their options (web UI: colour / brightness buttons).
            "settings" to a?.let { x -> Json.obj(x.def.settings.mapIndexed { i, s -> s.key to s.options[x.params[i]] }) },
            "options" to a?.let { x -> Json.obj(x.def.settings.map { s -> s.key to s.options }) },
            "trial" to (ScenePreview.active(svc.showMs())?.def?.adult == true),
            "source" to (if (a != null) source else null),
            "state" to (if (a != null) stateJson() else null),
            "sound" to sound.on,
            "presence" to (if (open) svc.settings.effective("adult_presence") else null),
            "ha_unlock" to (svc.settings.effective("adult_ha_unlock") == "true"),
            "ready" to (if (open) readyJson() else null),
        )
    }

    private fun r2(v: Float) = Math.round(v * 100) / 100.0

    companion object {
        private val UNREAD = Any()
        const val PUSH_MS = 250L
        /** A steady reading is re-sent this often (members drop a source after [PEER_STALE_MS]). */
        const val PUSH_IDLE_MS = 1000L
        const val PEER_STALE_MS = 2500L
        /** After an adult scene stops (or presence was refused), presence waits this long. */
        const val PRESENCE_QUIET_MS = 15 * 60_000L
    }
}
