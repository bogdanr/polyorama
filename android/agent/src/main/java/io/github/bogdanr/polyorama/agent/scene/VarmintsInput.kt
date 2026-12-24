package io.github.bogdanr.polyorama.agent.scene

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.gamepad.PadLink
import io.github.bogdanr.polyorama.core.gamepad.Ds4Report.Button
import io.github.bogdanr.polyorama.core.room.Kind
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.vms.VmsSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Hands on the Varmints (plan varmints v3) while they run on this wall: a pad's left stick (or its right one) takes the
 * nearest creature and leads it, L1 and R1 take the one to the left and to the right, R2 has it do its trick, L2 has it call
 * the others; the pad's other keys stay the remote's. The mouse: the nearest one follows it, a click takes the one it hits or
 * has the one that is led do its trick, held it calls the others, the wheel goes on to the next. Let go, it goes back to its
 * own life. Also the link by which the room's walls tell each other where such a creature is
 * ([io.github.bogdanr.polyorama.core.scene.varmints.VarmintsWorld.say]): UDP, signed with the cluster's secret.
 */
object VarmintsInput {
    const val PORT = 8404
    private const val SIG = 16
    @Volatile private var snap: SceneSnap? = null
    @Volatile private var running = false
    private var thread: Thread? = null
    /** Since when a pad read from Android's own events ([stick]) was last pushed. */
    @Volatile private var axisX = 0f
    @Volatile private var axisY = 0f
    @Volatile private var axisAt = 0L
    @Volatile private var peers: List<SocketAddress> = emptyList()

    /** Every frame's state from [SceneView.play]. */
    fun play(s: SceneSnap?) {
        snap = s
        val want = s?.def?.id == Scenes.VARMINTS.id && s.light == null && s.surface == Kind.WALL
        if (want && !running) start() else if (!want && running) stop()
    }

    fun stop() = synchronized(this) {
        if (!running) return
        running = false
        thread?.interrupt(); thread = null
        VarmintsIo.reset()
    }

    private fun start() = synchronized(this) {
        if (running) return
        running = true
        thread = Thread(::loop, "varmints-input").apply { isDaemon = true; start() }
    }

    /** The creatures are what is in front: no menu over them (one tried out on this wall has it only behind it). */
    private fun inFront(): Boolean {
        if (!running) return false
        val svc = AgentService.instance ?: return false
        if (ScenePreview.active(svc.showMs()) != null) return true
        val st = svc.cluster.view().state
        return !st.menu && !st.picker
    }

    /** The mouse on this wall's picture, 0..1; true = the creatures took it. */
    fun mouse(x: Float, y: Float): Boolean {
        if (!inFront()) return false
        VarmintsIo.mouseX = x; VarmintsIo.mouseY = y; VarmintsIo.mouseAt = System.nanoTime()
        return true
    }

    /** The left button on the creatures, at a place on this wall's picture; true = it was theirs. */
    fun press(x: Float, y: Float): Boolean {
        if (!mouse(x, y)) return false
        pressAt = SystemClock.elapsedRealtime(); pressX = x; pressY = y
        return true
    }
    /** Let go: a short press was a click. */
    fun release() {
        val at = pressAt; pressAt = 0L
        if (at != 0L && !VarmintsIo.mouseCall && running) { VarmintsIo.clickX = pressX; VarmintsIo.clickY = pressY; VarmintsIo.clicks++ }
        VarmintsIo.mouseCall = false
    }
    fun wheel(steps: Int): Boolean {
        if (!inFront()) return false
        if (steps != 0) VarmintsIo.next += if (steps > 0) 1 else -1
        return true
    }
    @Volatile private var pressAt = 0L
    @Volatile private var pressX = 0f
    @Volatile private var pressY = 0f

    /** L1, R1, L2 and R2 while the creatures are in front: theirs. What they do is read from the pad itself where that works. */
    fun key(e: KeyEvent): Boolean {
        val b = when (e.keyCode) { KeyEvent.KEYCODE_BUTTON_L1 -> 0; KeyEvent.KEYCODE_BUTTON_R1 -> 1; KeyEvent.KEYCODE_BUTTON_L2 -> 2; KeyEvent.KEYCODE_BUTTON_R2 -> 3; else -> return false }
        val down = e.action == KeyEvent.ACTION_DOWN
        if (down && !inFront()) return false
        if (down && e.repeatCount == 0) when (b) { 0 -> keyNext--; 1 -> keyNext++ }
        if (b >= 2) keyHeld[b - 2] = down
        axisAt = SystemClock.elapsedRealtime()
        return running
    }
    @Volatile private var keyNext = 0
    private val keyHeld = BooleanArray(2)
    /** The triggers of a pad that is read through Android. */
    @Volatile private var axisL = 0f
    @Volatile private var axisR = 0f

    /**
     * A pad's sticks as Android tells them (any make). True while the creatures are in front: the sticks are theirs, and
     * Android does not make arrow keys of them.
     */
    fun stick(e: MotionEvent): Boolean {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.actionMasked != MotionEvent.ACTION_MOVE || !inFront()) return false
        // The cross of many pads comes this way too: that stays the remote's.
        if (e.getAxisValue(MotionEvent.AXIS_HAT_X) != 0f || e.getAxisValue(MotionEvent.AXIS_HAT_Y) != 0f) return false
        axisX = e.getAxisValue(MotionEvent.AXIS_X); axisY = -e.getAxisValue(MotionEvent.AXIS_Y)
        axisL = maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE))
        axisR = maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS))
        axisAt = SystemClock.elapsedRealtime()
        return true
    }

    private fun loop() {
        val svc = AgentService.instance ?: return
        val pad = PadLink.Snap()
        var sock: VmsSocket? = null
        var peersAt = 0L; var buzzAt = 0L; var callAt = 0L; var taken = VarmintsIo.taken
        var held = false; var touchedAt = 0L
        var called = VarmintsIo.called; var was = 0; var nextSeen = keyNext; keyHeld.fill(false); axisL = 0f; axisR = 0f; pressAt = 0L
        val rgb = svc.pads.lightRgb
        try {
            sock = link(svc)
            svc.pads.hold(); held = true
            while (running) {
                SystemClock.sleep(16)
                val now = SystemClock.elapsedRealtime()
                if (now - peersAt > 5000) {
                    peersAt = now
                    val room = svc.room.myRoom()
                    peers = svc.store.others().filter { it.room == room && svc.store.online(it.unitId) }.mapNotNull { m ->
                        val host = svc.store.addrOf(m.unitId)?.substringBefore(':')?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        try { InetSocketAddress(InetAddress.getByName(host), PORT) } catch (e: Exception) { null }
                    }
                }
                svc.pads.snapshot(pad)
                var x = 0f; var y = 0f; var here = false; var l2 = 0f; var r2 = 0f
                val onTop = inFront()
                if (pad.live && now - pad.atMs < 1500) {
                    val left = hypot(pad.r.lx, pad.r.ly) >= hypot(pad.r.rx, pad.r.ry)
                    x = if (left) pad.r.lx else pad.r.rx; y = -(if (left) pad.r.ly else pad.r.ry); here = true
                    l2 = pad.r.l2; r2 = pad.r.r2
                    // Only as it goes down, and not one that was down when the scene began.
                    val now2 = pad.r.buttons; val fresh = if (was == 0) 0 else now2 and was.inv(); was = now2 or SEEN
                    if (onTop && fresh and Button.R1.bit != 0) VarmintsIo.next++
                    if (onTop && fresh and Button.L1.bit != 0) VarmintsIo.next--
                    nextSeen = keyNext
                }
                // A pad whose raw reports cannot be read here still steers. Android says nothing while a stick is held still.
                val keys = keyHeld[0] || keyHeld[1] || axisL > TRIGGER || axisR > TRIGGER
                if (!here && axisAt != 0L && now - axisAt < (if (keys || abs(axisX) + abs(axisY) > DEAD) 8000 else 1000)) {
                    x = axisX; y = axisY; here = true
                    l2 = maxOf(axisL, if (keyHeld[0]) 1f else 0f); r2 = maxOf(axisR, if (keyHeld[1]) 1f else 0f)
                    if (keyNext != nextSeen) { VarmintsIo.next += keyNext - nextSeen; nextSeen = keyNext }
                }
                if (!onTop) { x = 0f; y = 0f; l2 = 0f; r2 = 0f }
                VarmintsIo.trick = if (r2 > TRIGGER) ((r2 - TRIGGER) / (1 - TRIGGER)).coerceIn(0.1f, 1f) else 0f
                VarmintsIo.call = l2 > CALL
                VarmintsIo.mouseCall = pressAt != 0L && now - pressAt > HOLD_MS
                if (VarmintsIo.mouseCall) VarmintsIo.mouseAt = System.nanoTime()
                val len = hypot(x, y)
                if (len < DEAD) { x = 0f; y = 0f } else { val k = ((len - DEAD) / (1 - DEAD)).coerceAtMost(1f) / len; x *= k; y *= k }
                VarmintsIo.stickX = x; VarmintsIo.stickY = y
                // Someone is here: the lamp's auto-off counts from now.
                val busy = len >= DEAD || l2 > CALL || r2 > TRIGGER
                if (busy && now - touchedAt > 5000) { touchedAt = now; svc.lamp.let { if (it.lit) it.touch("pad") } }
                VarmintsIo.stickAt = if (here) System.nanoTime() else 0L
                // It took one: a short buzz says so.
                if (VarmintsIo.taken != taken) { taken = VarmintsIo.taken; if (here) buzzAt = now }
                if (VarmintsIo.called != called) { called = VarmintsIo.called; if (here) callAt = now }
                val on = buzzAt != 0L && now - buzzAt < 110
                // The trick is felt as long as it lasts, a call as two short knocks.
                val knock = callAt != 0L && (now - callAt).let { it < 70 || it in 140..210 }
                svc.pads.weak = if (on || knock) 0.35f else if (r2 > TRIGGER) 0.12f + 0.13f * r2 else 0f
                if (pad.live) svc.pads.lightRgb = GREEN
            }
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            AgentLog.add("varmints: input: ${e.message}")
        } finally {
            try { sock?.close() } catch (e: Exception) { }
            VarmintsIo.send = null
            if (held) try { svc.pads.lightRgb = rgb; svc.pads.weak = 0f; svc.pads.strong = 0f; svc.pads.release() } catch (e: Exception) { }
        }
    }

    /** Without a cluster, or with the port taken, this wall's creatures are its own. */
    private fun link(svc: AgentService): VmsSocket? = try {
        val key = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(svc.store.identity.secret.toByteArray(), "HmacSHA256")) }.doFinal("polyorama varmints link v1".toByteArray())
        fun mac() = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        val hearing = mac(); val saying = mac()
        val s = VmsSocket(PORT) { _, data, n ->
            if (n > SIG) {
                hearing.update(data, 0, n - SIG)
                val sig = hearing.doFinal()
                var bad = 0
                for (i in 0 until SIG) bad = bad or (sig[i].toInt() xor data[n - SIG + i].toInt())
                if (bad == 0) VarmintsIo.arrived(data.copyOf(n - SIG))
            }
        }
        VarmintsIo.unit = svc.store.unitId.hashCode()
        VarmintsIo.send = { b ->
            val to = peers
            if (to.isNotEmpty()) { val p = b.copyOf(b.size + SIG); System.arraycopy(saying.doFinal(b), 0, p, b.size, SIG); for (a in to) s.send(a, p) }
        }
        s
    } catch (e: Exception) { AgentLog.add("varmints: no link, this wall is on its own: ${e.message}"); null }

    private const val DEAD = 0.14f
    /** A trigger counts from here; L2 calls from about half way. */
    private const val TRIGGER = 0.08f
    private const val CALL = 0.4f
    private const val HOLD_MS = 450L
    /** Marks that the pad's buttons have been read once. */
    private const val SEEN = 1 shl 30
    /** The pad's light while the creatures run. */
    private const val GREEN = 0x208010
}
