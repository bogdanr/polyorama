package io.github.bogdanr.polyorama.core.midi

/**
 * Which [SurfaceTarget] a controller with a surface plays now (SMC-PAD plan, PD2): decided by what is in front of
 * the wall it is connected to ([Front]).
 *
 * - [Front.SYNTH] (the Experimental synth's screen) and [Front.VMS] (VMS-1 running here, its menu closed) are the
 *   musical fronts: each plays the target registered for it ([put]; PD4 adds VMS-1's, PD5 the synth's). With none
 *   registered the answer is null, so the hub's old paths still play them (VMS-1's chromatic drums, the synth's MIDI)
 *   and the pad never turns into a remote over an instrument.
 * - [Front.ROOM] (anything else: the menu, a scene, an app, a settings screen) plays the remote, one per device
 *   ([remoteFor], made the first time), unless the `midi_remote` setting is off (then null: today's paths).
 *
 * Thread-safe: the hub asks per message from the MIDI threads; [put] comes from wherever a target is made.
 */
class SurfaceTargets(private val remoteFor: (device: String) -> SurfaceTarget) {
    enum class Front { ROOM, VMS, SYNTH }

    private val musical = java.util.concurrent.ConcurrentHashMap<Front, SurfaceTarget>()
    private val makers = java.util.concurrent.ConcurrentHashMap<Front, (String) -> SurfaceTarget>()
    private val made = java.util.concurrent.ConcurrentHashMap<String, SurfaceTarget>()
    private val remotes = java.util.concurrent.ConcurrentHashMap<String, SurfaceTarget>()

    /** [t] plays when [front] is in front (null takes it away). [Front.ROOM] is the remote's and can't be given. */
    fun put(front: Front, t: SurfaceTarget?) {
        require(front != Front.ROOM) { "the room's front is the remote's" }
        makers.remove(front); made.keys.removeIf { it.startsWith("${front.name}|") }
        if (t == null) musical.remove(front) else musical[front] = t
    }

    /**
     * One target per device for [front], made by [make] the first time a device plays it (PD5: the synth's surface
     * keeps each pad's own held notes and octaves, and plays as that device, `midi:<addr>`).
     */
    fun perDevice(front: Front, make: (device: String) -> SurfaceTarget) {
        require(front != Front.ROOM) { "the room's front is the remote's" }
        musical.remove(front); made.keys.removeIf { it.startsWith("${front.name}|") }
        makers[front] = make
    }

    fun registered(front: Front): SurfaceTarget? = musical[front]

    /** The target for [device] with [front] in front; [remoteOn] = the `midi_remote` setting. */
    fun pick(device: String, front: Front, remoteOn: Boolean): SurfaceTarget? = when (front) {
        Front.ROOM -> if (remoteOn) remotes.getOrPut(device) { remoteFor(device) } else null
        else -> musical[front] ?: makers[front]?.let { mk -> made.getOrPut("${front.name}|$device") { mk(device) } }
    }

    companion object {
        /**
         * What is in front: the synth's screen first (it is opened over everything), then VMS-1 when it runs here
         * and the room's menu is closed (an open menu over VMS-1 is driven like any menu), else the room.
         */
        fun front(synthScreen: Boolean, vmsRunning: Boolean, menuOpen: Boolean): Front = when {
            synthScreen -> Front.SYNTH
            vmsRunning && !menuOpen -> Front.VMS
            else -> Front.ROOM
        }
    }
}
