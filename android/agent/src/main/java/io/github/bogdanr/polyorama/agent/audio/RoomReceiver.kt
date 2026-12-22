package io.github.bogdanr.polyorama.agent.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.AudioEffect
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.MagiskQuiet
import io.github.bogdanr.polyorama.core.audio.Ch
import io.github.bogdanr.polyorama.core.audio.CardWatch
import io.github.bogdanr.polyorama.core.audio.ReceiverPlan
import io.github.bogdanr.polyorama.core.audio.SoundSetup
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/**
 * Films and every other app through the room's speakers, as a receiver plays them (room sound v2, RS5).
 *
 * The projector that drives the speakers through a USB card mixes all its apps into the card's channels.
 * Our own sounds go through [RoomAudio]; everything else (Plex, YouTube, a game) Android mixes itself, and
 * plain stereo then lands on the card's first two outputs, whatever is wired to them. Capturing that sound
 * and playing it again would cost a buffer (the picture runs ahead) and a second mix. Instead the room's
 * arithmetic runs inside Android's mixer: an audio effect (`synth/src/main/cpp/roomfx`, plain C) that the
 * audio service loads and puts on every music session. It works in the mixer's own cycle, so it adds no
 * delay, and costs about a hundredth of a core while something plays.
 *
 * What this does, on a rooted projector whose card has speakers in the room's setup:
 *  - **in place**: the library and the projector's effects list with our entry, under [STAGE], bind-mounted
 *    over `/vendor` (nothing on /vendor is written); with Magisk a module repeats the mounts at boot;
 *  - **loaded**: the audio services start again once, only in silence ([QUIET_MS]; a restart under a film
 *    has locked a HAL, see [LowLatencyAudio]);
 *  - **told**: the numbers for the room ([ReceiverPlan.of]) go to the effect whenever the setup changes;
 *  - **exempt**: the room engine's own output already holds finished channels ([exempt]).
 * Speakers taken off this projector: the mounts and files go, the audio services start again (in silence).
 *
 * Without root nothing changes: films play as Android routes them.
 *
 *   GET /api/audio/room -> units[].receiver: {"state": "on" | "off" | "waiting for silence" | "no root" | ...,
 *     "cpu_pct": the effect's arithmetic in the last second (% of a core), "in_peak"/"out_peak": per channel of
 *     the apps' sound and per output of the card over the last two seconds, "film_check": the last one's timing}
 */
class RoomReceiver(private val svc: AgentService) {
    /** on | off | preparing | waiting for silence | restarting the sound | no root | not this projector: why | failed: why */
    @Volatile var state = "not checked"; private set
    private val busy = AtomicBoolean(false)
    @Volatile private var control: AudioEffect? = null
    @Volatile private var pushed: ByteArray? = null
    /** The audio service knows the effect (asked once, and again after the services restart). */
    @Volatile private var loaded: Boolean? = null
    /** The files are staged: the audio services must start again to take them (or to let them go). */
    @Volatile private var pending = false
    @Volatile private var prepared = false
    @Volatile private var su: String? = null
    /** One restart of the audio services for each reason, per run of the agent: never a loop of them. */
    private var restarts = 0
    private var quietSince = -1L
    private var noPlanSince = -1L
    private var triedAt = 0L
    /** The effect is loaded but could not be reached, or is another build's. */
    private var reach = ""
    private var stale = false
    private var allowTried = false
    private val startedAt = SystemClock.elapsedRealtime()
    @Volatile private var stats: ReceiverPlan.Stats? = null
    @Volatile private var statsAt = 0L

    /** A dev build's test of the way out: as if the speakers had been taken off this projector's card. */
    @Volatile private var devOff = false
    @Volatile private var devNow = false

    /** `POST /api/audio/receiver?off=1|0[&now=1]` on a dev build: [off] takes the effect out (in silence), 0 puts it back. */
    fun dev(off: Boolean, now: Boolean): Json.Obj {
        devOff = off; devNow = now
        if (!off) { restarts = 0; prepared = false; pending = false }
        return json()
    }

    /** A sound card the kernel reset under Android's open output ([CardWatch] has the story). */
    private val cardWatch = CardWatch()
    @Volatile private var cardReset = false
    private var stormSaid = false
    @Volatile private var cardHealedAt = 0L
    /** The cards whose buttons were looked at ([detachButtons]). */
    @Volatile private var buttonsChecked: Map<String, Long> = emptyMap()
    @Volatile private var buttons = "not looked at"

    /** Every USB sound card now: its name -> the number of its kernel object (another one after a reset), and its USB device. */
    private fun usbCards(): Map<String, Pair<Long, File>> = runCatching {
        File("/sys/class/sound").listFiles().orEmpty().filter { it.name.startsWith("card") }.mapNotNull { c ->
            val real = c.canonicalFile // .../usb3/3-1/3-1.3/3-1.3.1/3-1.3.1:1.0/sound/card5
            val dev = real.parentFile?.parentFile?.parentFile
            if ("/usb" !in real.path || dev == null) null else c.name to (android.system.Os.stat(real.path).st_ino to dev)
        }.toMap()
    }.getOrDefault(emptyMap())

    /**
     * A sound card's volume buttons are a keyboard to the kernel (usbhid), and that driver resets the whole device
     * after a second of transfer errors on them: the card is gone for half a second and every film stalls
     * ([CardWatch]). The buttons are taken from that driver, so that an error on them stays an error on them.
     * They do nothing on a wall anyway (the room's level is the app's). Until the card is plugged in again.
     */
    private fun detachButtons(cards: Map<String, Pair<Long, File>>) {
        val names = cards.values.flatMap { (_, dev) ->
            dev.listFiles().orEmpty().filter { i ->
                i.name.startsWith(dev.name + ":") && INTERFACE.matches(i.name) &&
                    runCatching { File(i, "bInterfaceClass").readText().trim() == "03" && File(i, "driver").canonicalFile.name == "usbhid" }.getOrDefault(false)
            }.map { it.name }
        }
        if (names.isNotEmpty()) {
            val su = SU.firstOrNull { File(it).exists() }
            val ok = su != null && sh(su, MagiskQuiet.prefix() + names.joinToString("; ") { "echo -n $it > /sys/bus/usb/drivers/usbhid/unbind" }).first
            buttons = if (ok) "taken from the keyboard driver" else if (su == null) "with the keyboard driver (no root)" else "with the keyboard driver (could not be taken)"
            AgentLog.add(if (ok) "sound: the sound card's volume buttons (${names.joinToString()}) taken from the keyboard driver: its error handling resets the whole card, and films stall"
                else "sound: the sound card's volume buttons stay with the keyboard driver (${if (su == null) "no root" else "unbind failed"}): an error on them resets the card")
        } else if (cards.isNotEmpty() && buttons == "not looked at") buttons = "none with the keyboard driver"
        buttonsChecked = cards.mapValues { it.value.first }
    }

    /**
     * The card was reset and Android did not notice: its output's clock is seconds behind and players that go
     * by it stall. At once, not in the next silence: what plays is already broken, and stays so until this.
     */
    private fun afterCardReset() {
        val su = SU.firstOrNull { File(it).exists() }
        if (su == null) {
            AgentLog.add("sound: the USB sound card was reset on its port; films may stall until this projector is restarted (no root to start its sound again)")
            return
        }
        val before = state
        state = "restarting the sound"
        Thread.sleep(1000) // the driver has the card again; Android's list of cards follows within the second
        val (ok, out) = sh(su, MagiskQuiet.prefix() + RESTART, timeoutS = 45)
        drop(); loaded = null; triedAt = 0; stale = false
        AudioPriority.audioRestarted()
        cardHealedAt = System.currentTimeMillis()
        state = if (ok && "back" in out) before else "failed: ${out.lines().lastOrNull().orEmpty().take(80)}"
        AgentLog.add("sound: the USB sound card was reset on its port (${cardWatch.resets} since the start); " +
            if (ok && "back" in out) "the audio services started again, as their clock was left behind" else "the audio services did NOT start again: ${out.takeLast(120)}")
    }

    /** The effect's numbers for this projector now, or null when its card drives no speaker. */
    private fun plan(): ByteArray? = if (devOff) null else runCatching { svc.roomAudio.setup()?.let { ReceiverPlan.of(it, svc.store.unitId, RoomAudio.RATE) } }.getOrNull()

    /** Every 2 s from the lamp's loop. [sound]: any media sound plays on this wall, ours included. */
    fun step(sound: Boolean) {
        val now = SystemClock.elapsedRealtime()
        quietSince = if (sound) -1 else if (quietSince < 0) now else quietSince
        // Before the check below, so that no look at the card is skipped while something else is under way.
        val cards = usbCards()
        if (cardWatch.step(now, cards.mapValues { it.value.first })) cardReset = true
        if (busy.get() || LowLatencyAudio.busy.get()) return
        if (cards.mapValues { it.value.first } != buttonsChecked) { work("room-receiver-buttons") { detachButtons(cards) }; return }
        if (cardReset) { cardReset = false; work("room-receiver-card") { afterCardReset() }; return }
        if (cardWatch.storm != stormSaid) {
            stormSaid = cardWatch.storm
            if (stormSaid) AgentLog.add("sound: the USB sound card keeps resetting (${cardWatch.resets} times); its sound is started again when it has been left alone for a minute. Its cable, hub or power?")
        }
        val plan = plan()
        // The calls this needs are kept from apps on Android 14 until a setting names the class: asked for once,
        // as soon as this projector has speakers on its card (the agent's next start then has them).
        if (plan != null && calls == null) {
            // What the effect was last told still holds meanwhile, and the room's own output is kept off it.
            state = if (File(LIBS).isDirectory && SU.any { File(it).exists() }) NEXT_START else "no root"
            if (!allowTried) {
                allowTried = true
                SU.firstOrNull { File(it).exists() }?.let { su -> work("room-receiver-calls") { allowCalls(su) } }
            }
            return
        }
        // Quiet, and not just looked at: another app's player (a paused film) makes a restart wait ([free]).
        val quiet = quietSince >= 0 && now - quietSince >= QUIET_MS && !svc.roomAudio.open && !LowLatencyAudio.busy.get() && now >= heldUntil
        if (plan == null) {
            if (noPlanSince < 0) noPlanSince = now
            control?.let { c -> runCatching { set(c, ReceiverPlan.PARAM_PLAN, ByteArray(4)) }; drop() }
            if (!isLoaded()) { state = "off"; return }
            // Speakers no longer on this projector's card: the effect goes, so that a session costs nothing again.
            // Not in the agent's first minutes (the room's setup may not be read yet), and only once it has held.
            state = "off"
            if (restarts >= MAX_RESTARTS || (!devNow && (now - startedAt < SETTLE_MS || now - noPlanSince < SETTLE_MS / 2))) return
            state = "waiting for silence"
            if (quiet) work("room-receiver-remove") { if (free()) remove() }
            return
        }
        noPlanSince = -1
        if (isLoaded()) {
            if (ensureControl(now)) {
                if (!plan.contentEquals(pushed)) push(plan)
                state = "on"
                return
            }
            // Loaded and not reached is not cured by loading it again.
            if (!stale) { if (reach.isNotEmpty()) state = "failed: $reach"; return }
        }
        when {
            !prepared -> work("room-receiver-prepare") { prepare() }
            pending && restarts >= MAX_RESTARTS -> state = "failed: the audio service did not take the effect"
            pending -> { state = "waiting for silence"; if (quiet) work("room-receiver-load") { if (free()) activate() } }
        }
    }

    /**
     * No other app holds a player ([AudioCare.otherPlayers]: a restart under a paused film leaves its sound behind
     * its picture). Else the restart waits, and is asked about again in a quarter of a minute.
     */
    private fun free(): Boolean {
        val held = OtherPlayers.now()
        if (held.isNullOrEmpty()) return true
        heldUntil = SystemClock.elapsedRealtime() + HELD_AGAIN_MS
        state = "waiting for ${OtherPlayers.name(svc, held.first())} to close its player"
        return false
    }
    @Volatile private var heldUntil = 0L

    /** A setup was saved on this wall: the effect has it before the next step. */
    fun setupChanged() {
        val c = control ?: return
        val plan = plan() ?: return
        if (!plan.contentEquals(pushed)) runCatching { push(plan, c) }
    }

    /** The audio services were restarted by someone else (an audio profile change): what we held is gone. */
    fun audioRestarted() { drop(); loaded = null; triedAt = 0; stale = false }

    /**
     * The room engine's own output ([session]) is not a film: its channels are already the card's. Close what
     * this returns with the track. Null when the effect is not there (nothing to keep off).
     */
    fun exempt(session: Int): AutoCloseable? {
        if (!isLoaded()) return null
        return try {
            val fx = open(1000, session)
            // Ours first and in control: Android's own handle on this session then cannot turn it on. The flag
            // covers what is left (it is the one call that may not be there: see [Calls]).
            runCatching { set(fx, ReceiverPlan.PARAM_BYPASS, int(1)) }
            if (fx.enabled) fx.enabled = false
            AutoCloseable { runCatching { fx.release() } }
        } catch (e: Throwable) {
            AgentLog.add("sound: the room output is not kept off the receiver: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    fun json(): Json.Obj {
        val c = control
        if (c != null && SystemClock.elapsedRealtime() - statsAt > 400) runCatching {
            val b = ByteArray(ReceiverPlan.STATS_SIZE)
            if (get(c, ReceiverPlan.PARAM_STATS, b) == b.size) { stats = ReceiverPlan.Stats(b); statsAt = SystemClock.elapsedRealtime() }
        }
        val s = stats?.takeIf { c != null }
        fun r(x: Double) = Math.round(x * 1000) / 1000.0
        return Json.obj(
            "state" to state, "loaded" to loaded, "card_resets" to cardWatch.resets, "card_healed_at" to cardHealedAt.takeIf { it > 0 }, "card_buttons" to buttons,
            "sessions" to s?.let { (it.sessions - 1).coerceAtLeast(0) }, // without our own
            "surround" to s?.surround,
            "cpu_pct" to s?.let { Math.round(it.cpuPct * 100) / 100.0 }, "max_us" to s?.maxUs, "cycles" to s?.cycles,
            "limiter_db" to s?.let { Math.round(it.limiterDb * 10) / 10.0 },
            "in_peak" to s?.inPeak?.map { r(it) }, "out_peak" to s?.outPeak?.map { r(it) },
            "passed" to s?.passed, "handled" to s?.blocks, "device" to s?.device, "device_cmds" to s?.deviceCmds, "film_check" to lastCheck,
        )
    }

    // ---- The effect, through Android's own handle --------------------------------------------------------

    /**
     * `AudioEffect`'s constructor and byte parameters are not in the SDK. The constructor is open to an app of our
     * target; the parameters are not on Android 14, until `hidden_api_blacklist_exemptions` names the class (a
     * global setting, read when a process starts: [allowCalls] sets it, and the agent's next start has them).
     */
    private class Calls {
        val set = AudioEffect::class.java.getMethod("setParameter", ByteArray::class.java, ByteArray::class.java)
        val get = AudioEffect::class.java.getMethod("getParameter", ByteArray::class.java, ByteArray::class.java)
    }
    private val calls: Calls? by lazy { runCatching { Calls() }.getOrNull() }
    private val ctor by lazy { AudioEffect::class.java.getConstructor(UUID::class.java, UUID::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }

    private fun open(priority: Int, session: Int): AudioEffect =
        try { ctor.newInstance(TYPE, IMPL, priority, session) } catch (e: InvocationTargetException) { throw e.targetException }

    /** Names `AudioEffect` in Android's list of hidden classes apps may use (kept: others' entries stay). */
    private fun allowCalls(su: String) {
        val key = "hidden_api_blacklist_exemptions"
        val cur = runCatching { android.provider.Settings.Global.getString(svc.contentResolver, key) }.getOrNull()?.takeIf { it != "null" }.orEmpty()
        if (EXEMPT in cur.split(',')) return
        val next = (cur.split(',').filter { it.isNotBlank() } + EXEMPT).joinToString(",")
        if (next.any { !(it.isLetterOrDigit() || it in "/;,\$_") }) return // never a value we do not understand into a root shell
        val (ok, out) = sh(su, "settings put global $key '$next'")
        AgentLog.add(if (ok) "sound: receiver: Android lets Polyorama set the effect from its next start" else "sound: receiver: $key not set: ${out.take(80)}")
    }

    private fun int(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(v).array()
    private fun set(fx: AudioEffect, id: Int, value: ByteArray): Int = (calls ?: throw IllegalStateException("no calls")).set.invoke(fx, int(id), value) as Int
    private fun get(fx: AudioEffect, id: Int, value: ByteArray): Int = (calls ?: throw IllegalStateException("no calls")).get.invoke(fx, int(id), value) as Int

    /** A "no" is asked again (the list is short while the services come up); a "yes" holds until they restart. */
    private fun isLoaded(): Boolean {
        loaded?.let { if (it || SystemClock.elapsedRealtime() - askedAt < ASK_MS) return it }
        askedAt = SystemClock.elapsedRealtime()
        val r = try {
            val all = AudioEffect.queryEffects()
            all?.any { it.uuid == IMPL } == true
        } catch (e: Throwable) { false }
        loaded = r
        return r
    }
    private var askedAt = 0L

    private fun drop() {
        control?.let { runCatching { it.release() } }
        control = null; pushed = null; stats = null
    }

    /** Our handle on the effect (a session of our own, with no sound): alive, and of this build's library. */
    private fun ensureControl(now: Long): Boolean {
        control?.let { c ->
            val v = ByteArray(4)
            if (runCatching { get(c, ReceiverPlan.PARAM_VERSION, v) }.getOrDefault(-1) == 4) return true
            drop(); loaded = null // the audio service went away under us
            if (!isLoaded()) return false
        }
        if (now - triedAt < RETRY_MS) return false
        triedAt = now
        return try {
            val am = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val c = open(0, am.generateAudioSessionId())
            val v = ByteArray(4)
            val n = get(c, ReceiverPlan.PARAM_VERSION, v)
            val version = if (n == 4) ByteBuffer.wrap(v).order(ByteOrder.nativeOrder()).int else -1
            if (version != ReceiverPlan.LIB_VERSION) {
                // Another build's library is loaded: this build's goes in place and the services start again.
                runCatching { c.release() }
                if (!stale) AgentLog.add("sound: receiver effect is version $version, this build has ${ReceiverPlan.LIB_VERSION}")
                stale = true
                false
            } else { control = c; stale = false; reach = ""; true }
        } catch (e: Throwable) {
            val why = "${e.javaClass.simpleName}: ${e.message}".take(100)
            if (why != reach) AgentLog.add("sound: receiver effect not reached: $why")
            reach = why
            false
        }
    }

    private fun push(plan: ByteArray, c: AudioEffect? = control) {
        c ?: return
        val r = set(c, ReceiverPlan.PARAM_PLAN, plan)
        if (r == 0) {
            if (pushed == null) AgentLog.add("sound: films and other apps play through the room's speakers (receiver on)")
            pushed = plan
        } else AgentLog.add("sound: the receiver did not take the room's setup ($r)")
    }

    // ---- In place and loaded (root) -----------------------------------------------------------------------

    private fun work(name: String, what: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        thread(name = name, isDaemon = true) {
            try { what() } catch (e: Exception) { state = "failed: ${e.javaClass.simpleName}: ${e.message}".take(120); prepared = true; pending = false }
            finally { busy.set(false) }
        }
    }

    private fun done(why: String) {
        prepared = true; pending = false
        if (state != why) AgentLog.add("sound: receiver $why")
        state = why
    }

    /** The library as this build has it: next to the app's other native code, or still inside the APK. */
    private fun library(): ByteArray? {
        val info = svc.applicationInfo
        File(info.nativeLibraryDir, ReceiverPlan.LIB_FILE).takeIf { it.length() > 0 }?.let { return it.readBytes() }
        return runCatching {
            ZipFile(info.sourceDir).use { z -> z.getEntry("lib/armeabi-v7a/${ReceiverPlan.LIB_FILE}")?.let { z.getInputStream(it).readBytes() } }
        }.getOrNull()
    }

    private fun prepare() {
        state = "preparing"
        val su = SU.firstOrNull { File(it).exists() } ?: return done("no root")
        // The library is 32-bit (as these projectors' audio service is).
        if (!File(LIBS).isDirectory || File("/vendor/lib64/soundfx").isDirectory) return done("not this projector: its audio service takes no 32-bit effect")
        val lib = library() ?: return done("failed: the effect is not in this build")
        val cur = read(su, XML)?.toString(Charsets.UTF_8) ?: return done("no root")
        val orig = ReceiverPlan.strip(cur)
        val want = if (ReceiverPlan.patched(cur)) cur else ReceiverPlan.patch(orig)
            ?: return done("not this projector: its effects list is not one this can be added to")
        val dir = File(svc.filesDir, "roomfx").apply { deleteRecursively(); mkdirs() }
        File(dir, "audio_effects.xml").writeText(want)
        File(dir, ReceiverPlan.LIB_FILE).writeBytes(lib)
        File(dir, "orig.md5").writeText(md5(orig.toByteArray(Charsets.UTF_8)) + "\n")
        File(dir, "mount.sh").writeText(MOUNT_SH)
        File(dir, "module.prop").writeText(
            "id=polyorama-roomfx\nname=Polyorama room receiver\nversion=${ReceiverPlan.LIB_VERSION}\nversionCode=${ReceiverPlan.LIB_VERSION}\nauthor=Polyorama\n" +
                "description=Films and other apps through the room's speakers (written by Polyorama). Leaves the audio effects alone if the vendor's list changes.\n")
        File(dir, "post-fs-data.sh").writeText("#!/system/bin/sh\n[ -f $STAGE/mount.sh ] && sh $STAGE/mount.sh >/dev/null 2>&1\ntrue\n")
        // A new file beside the old one, then moved over it: the audio service may still have the old one mapped.
        val script = "mkdir -p $STAGE/soundfx && cd $STAGE" +
            " && cp ${dir.path}/audio_effects.xml xml.new && cp ${dir.path}/${ReceiverPlan.LIB_FILE} lib.new && cp ${dir.path}/orig.md5 ${dir.path}/mount.sh ." +
            " && chmod 644 xml.new lib.new orig.md5 && chmod 755 mount.sh" +
            " && { cmp -s lib.new soundfx/${ReceiverPlan.LIB_FILE} && rm lib.new || mv lib.new soundfx/${ReceiverPlan.LIB_FILE}; }" +
            " && { cmp -s xml.new audio_effects.xml && rm xml.new || mv xml.new audio_effects.xml; }" +
            " && chcon u:object_r:vendor_configs_file:s0 audio_effects.xml; chcon u:object_r:vendor_file:s0 soundfx/${ReceiverPlan.LIB_FILE}\n" +
            "if [ -d /data/adb/modules ]; then mkdir -p $MODULE && cp ${dir.path}/module.prop ${dir.path}/post-fs-data.sh $MODULE/" +
            " && chown -R 0:0 $MODULE && chmod 644 $MODULE/module.prop && chmod 755 $MODULE/post-fs-data.sh || echo \"no module\"; fi\n" +
            "[ -f $STAGE/audio_effects.xml ] && [ -f $STAGE/soundfx/${ReceiverPlan.LIB_FILE} ] && echo staged"
        val (ok, out) = sh(su, MagiskQuiet.prefix() + script)
        if (!ok || "staged" !in out) return done("failed: ${out.lines().lastOrNull().orEmpty().take(80)}")
        if ("no module" in out) AgentLog.add("sound: receiver: no Magisk module written (it is put in place again at each start)")
        this.su = su
        prepared = true; pending = true
        state = "waiting for silence"
        AgentLog.add("sound: receiver effect staged (version ${ReceiverPlan.LIB_VERSION}); the audio services take it in the next silence")
    }

    /** The mounts, the audio services again, and a look whether sound is back. Only in silence. */
    private fun activate() {
        val su = su ?: return
        state = "restarting the sound"
        restarts++
        val (ok, out) = sh(su, "sh $STAGE/mount.sh || exit 9\n$RESTART", timeoutS = 45)
        afterRestart(ok && "back" in out, out, "in place")
    }

    private fun remove() {
        val su = SU.firstOrNull { File(it).exists() } ?: return done("no root")
        state = "restarting the sound"
        restarts++
        val script = "grep -q ${ReceiverPlan.NAME} $XML && umount -l $XML 2>/dev/null\n" +
            "[ -f $LIBS/${ReceiverPlan.LIB_FILE} ] && umount -l $LIBS 2>/dev/null\n" +
            "rm -rf $MODULE $STAGE\n" +
            "grep -q ${ReceiverPlan.NAME} $XML && { echo \"still in the effects list\"; exit 8; }\n" + RESTART
        val (ok, out) = sh(su, MagiskQuiet.prefix() + script, timeoutS = 45)
        prepared = false
        afterRestart(ok && "back" in out, out, "removed")
    }

    private fun afterRestart(ok: Boolean, out: String, what: String) {
        pending = false
        drop(); loaded = null; triedAt = 0; stale = false
        AudioPriority.audioRestarted()
        if (ok) {
            // The effect lists are read as the services come up: a moment before asking.
            Thread.sleep(1500)
            loaded = null
            AgentLog.add("sound: receiver effect $what, the audio services started again")
            state = if (what == "removed") "off" else "starting"
            if (what != "removed" && !isLoaded()) { pending = true; loaded = null }
        } else {
            state = "failed: ${out.lines().lastOrNull().orEmpty().take(80)}"
            AgentLog.add("sound: receiver effect NOT $what: ${out.takeLast(160)}${if ("come back" in out) " — no sound until this projector is restarted" else ""}")
        }
    }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    /** A file as the global mount namespace shows it (`su -mm`). */
    private fun read(su: String, path: String): ByteArray? = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", "cat $path").start()
        p.outputStream.close()
        val bytes = p.inputStream.readBytes()
        if (!p.waitFor(10, TimeUnit.SECONDS) || p.exitValue() != 0 || bytes.isEmpty()) null else bytes
    }.getOrNull()

    private fun sh(su: String, script: String, timeoutS: Long = 20): Pair<Boolean, String> = runCatching {
        val p = ProcessBuilder(su, "-mm", "-c", script).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroy(); false to "timed out" } else (p.exitValue() == 0) to out
    }.getOrElse { false to "${it.javaClass.simpleName}: ${it.message}" }

    // ---- A check that sounds like a film -------------------------------------------------------------------

    private val check = AtomicBoolean(false)
    /** The last film check as its own track saw it: how late the sound is heard after it is written, and gaps. */
    @Volatile private var lastCheck: Json.Obj? = null

    fun stopCheck() = check.set(false)

    /**
     * Sound made the way a film's player makes it: a plain track on Android's own output, in stereo or 5.1,
     * each channel saying its name in turn ([name]: a recorded name at [RoomAudio.RATE], or null). With the
     * receiver on, each name comes from its speaker; without it, from wherever the card's outputs are wired.
     */
    fun filmCheck(surround: Boolean, quiet: Boolean = false, name: (Ch) -> FloatArray?): Json.Obj {
        stopCheck()
        val rate = RoomAudio.RATE
        // Android's channel order for 5.1: front left, front right, centre, LFE, back left, back right.
        val order = if (surround) listOf(Ch.FL, Ch.FR, Ch.C, Ch.LFE, Ch.RL, Ch.RR) else listOf(Ch.FL, Ch.FR)
        val n = order.size
        val slot = rate * FILM_STEP_MS / 1000
        val parts = order.map { ch ->
            name(ch)?.takeIf { !ch.isLfe }?.let { it.copyOf(minOf(it.size, slot - rate / 5)) } ?: FloatArray(rate * 7 / 10) { i ->
                // No name yet (or the sub, which cannot say one): a soft low tone.
                val hz = if (ch.isLfe) 50.0 else 330.0
                (0.5 * kotlin.math.sin(2 * Math.PI * hz * i / rate) * minOf(1.0, i / 2400.0, (rate * 7 / 10 - i) / 2400.0)).toFloat()
            }
        }
        // Each channel has the same time, so the page can light the speaker that should be heard.
        val lead = rate * 3 / 10
        val frames = lead + slot * n
        val pcm = FloatArray(frames * n)
        parts.forEachIndexed { k, p -> for (i in p.indices) pcm[(lead + k * slot + i) * n + k] = p[i] * (if (quiet) 0.0005f else FILM_GAIN) }
        val flag = AtomicBoolean(true)
        thread(name = "room-film-check", isDaemon = true) {
            var track: AudioTrack? = null
            try {
                check.set(true)
                track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(if (surround) AudioFormat.CHANNEL_OUT_5POINT1 else AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(rate / 5 * n * 4)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()
                var w = 0
                val step = rate / 20 * n
                val ts = android.media.AudioTimestamp()
                var sum = 0.0; var count = 0; var worst = 0.0; var last = 0.0
                while (w < pcm.size && check.get() && flag.get()) {
                    val r = track.write(pcm, w, minOf(step, pcm.size - w), AudioTrack.WRITE_BLOCKING)
                    if (r <= 0) break
                    w += r
                    // Written and not yet heard, by the output's own clock: what a player holds the picture back by.
                    if (w > rate * n && track.getTimestamp(ts)) {
                        val late = (w / n - ts.framePosition) * 1000.0 / rate - (System.nanoTime() - ts.nanoTime) / 1e6
                        sum += late; count++; last = late; if (late > worst) worst = late
                    }
                }
                lastCheck = Json.obj("channels" to n, "latency_ms" to if (count > 0) Math.round(sum / count * 10) / 10.0 else null,
                    "latency_max_ms" to Math.round(worst * 10) / 10.0, "latency_end_ms" to Math.round(last * 10) / 10.0, "underruns" to track.underrunCount, "buffer_frames" to track.bufferSizeInFrames,
                    "receiver" to state)
                // What is still in the track plays out (unless stopped).
                var left = 400
                while (left > 0 && check.get() && flag.get()) { Thread.sleep(50); left -= 50 }
            } catch (e: Exception) {
                AgentLog.add("sound: film check failed: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                track?.runCatching { pause(); flush(); release() }
            }
        }
        return Json.obj("ok" to true, "in_ms" to 400, "step_ms" to FILM_STEP_MS, "channels" to n, "receiver" to state,
            "steps" to order.map { it.id })
    }

    companion object {
        private val TYPE: UUID = UUID.fromString(ReceiverPlan.TYPE_UUID)
        private val IMPL: UUID = UUID.fromString(ReceiverPlan.IMPL_UUID)
        private val SU = listOf("/system/bin/su", "/system/xbin/su", "/vendor/xbin/su", "/sbin/su", "/debug_ramdisk/su")
        private const val STAGE = "/data/adb/polyorama-roomfx"
        private const val MODULE = "/data/adb/modules/polyorama-roomfx"
        private const val XML = "/vendor/etc/audio_effects.xml"
        private const val LIBS = "/vendor/lib/soundfx"
        const val QUIET_MS = 4_000L
        const val HELD_AGAIN_MS = 15_000L
        /** A USB interface's name in sysfs, as `3-1.3.1:1.3`. */
        private val INTERFACE = Regex("[0-9]+-[0-9.]+:[0-9]+\\.[0-9]+")
        /** Android gives the effect's settings to the agent's next run (see [Calls]). */
        const val NEXT_START = "ready at Polyorama's next start"
        private const val SETTLE_MS = 180_000L
        private const val RETRY_MS = 20_000L
        private const val ASK_MS = 6_000L
        private const val MAX_RESTARTS = 2
        private const val FILM_GAIN = 0.5f
        private const val EXEMPT = "Landroid/media/audiofx/AudioEffect;"
        private const val FILM_STEP_MS = 1800

        /** As [LowLatencyAudio]'s: the HAL, then the mixer, then a wait until the mixer answers. */
        private const val RESTART = "setprop ctl.restart vendor.audio-hal; sleep 1; setprop ctl.restart audioserver\n" +
            "i=0; while [ \$i -lt 20 ]; do sleep 1; service check media.audio_flinger | grep -q ': found' && { echo back; exit 0; }; i=\$((i+1)); done; echo \"audio did not come back\"; exit 4"

        /**
         * Puts the staged files where the audio service looks, in the global mount namespace: the effects list
         * over the vendor's (only over the exact file it was made from), and a copy of the vendor's effects
         * directory with our library in it over that directory (a bind mount cannot add one file). Run by the
         * agent and, with Magisk, at every boot before audio starts. Safe to run twice.
         */
        private val MOUNT_SH = """#!/system/bin/sh
# Polyorama room receiver (written by Polyorama): films and other apps through the room's speakers.
# Nothing on /vendor is written. Undo: remove $MODULE and $STAGE, restart.
S=$STAGE
X=$XML
L=$LIBS
[ -f ${'$'}S/audio_effects.xml ] && [ -f ${'$'}S/soundfx/${ReceiverPlan.LIB_FILE} ] && [ -f ${'$'}S/orig.md5 ] || { echo "not prepared"; exit 1; }
sum() { md5sum < "${'$'}1" | cut -c1-32; }
if [ "${'$'}(sum ${'$'}X)" != "${'$'}(sum ${'$'}S/audio_effects.xml)" ]; then
    grep -q ${ReceiverPlan.NAME} ${'$'}X && umount ${'$'}X 2>/dev/null
    if [ "${'$'}(sum ${'$'}X)" != "${'$'}(sum ${'$'}S/audio_effects.xml)" ]; then
        [ "${'$'}(sum ${'$'}X)" = "${'$'}(cat ${'$'}S/orig.md5)" ] || { echo "another audio_effects.xml than the one prepared for"; exit 2; }
        mount -o bind ${'$'}S/audio_effects.xml ${'$'}X || { echo "audio_effects.xml not mounted"; exit 3; }
    fi
fi
if ! [ ${'$'}L -ef ${'$'}S/soundfx ]; then
    for f in ${'$'}L/*.so; do
        n=${'$'}{f##*/}
        [ "${'$'}n" = ${ReceiverPlan.LIB_FILE} ] && continue
        cmp -s "${'$'}f" "${'$'}S/soundfx/${'$'}n" || cp -pf "${'$'}f" "${'$'}S/soundfx/${'$'}n" || { echo "${'$'}n not copied"; exit 4; }
    done
    for f in ${'$'}S/soundfx/*.so; do
        n=${'$'}{f##*/}
        [ "${'$'}n" = ${ReceiverPlan.LIB_FILE} ] || [ -f "${'$'}L/${'$'}n" ] || rm -f "${'$'}f"
    done
    chown -R 0:2000 ${'$'}S/soundfx; chmod 755 ${'$'}S/soundfx; chmod 644 ${'$'}S/soundfx/*
    chcon -R u:object_r:vendor_file:s0 ${'$'}S/soundfx 2>/dev/null
    mount -o bind ${'$'}S/soundfx ${'$'}L || { echo "the effects directory not mounted"; exit 5; }
fi
echo mounted
"""
    }
}
