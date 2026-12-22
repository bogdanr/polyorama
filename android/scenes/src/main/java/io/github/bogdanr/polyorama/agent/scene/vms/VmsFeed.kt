package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import io.github.bogdanr.polyorama.core.vms.VmsMoment

/**
 * What a wall's VMS-1 picture is drawn from (plan VMS-1 v1, 6.8): the device that runs the sound engine
 * answers. The drawer never touches the engine itself.
 */
interface VmsFeed {
    /** The instrument: its machines, what is on show, where the cursor is. */
    val vms: VmsInstrument
    /** Once a frame: keeps the engine awake, brings the picture's measurements up to date, and says what is happening. */
    fun frame(): VmsMoment
    /** This picture is wall [index] of [count] that show the instrument together, in the order the room is read. */
    fun place(index: Int, count: Int) {}
    /** This picture's part in a room dealt by importance (plan vms-room-layout v1); [born]: the room has a wall where the sound is born. */
    fun place(role: io.github.bogdanr.polyorama.core.vms.VmsRole, born: Boolean) {}
    /** True when the room deals its walls by importance ([io.github.bogdanr.polyorama.core.vms.VmsRoles]); false = in its reading order, as before. */
    fun byRole(): Boolean = true
    /** A part this wall is to play whatever the room says (a test frame); null = the room's. */
    fun forcedRole(): io.github.bogdanr.polyorama.core.vms.VmsRole? = null
    /** One of the picture's words in the viewer's language. */
    fun word(english: String): String = english
    /**
     * A controller's surface playing VMS-1 on this wall (SMC-PAD plan PD4), what its pads, knobs and buttons do now, for
     * the wall's pad HUD ([VmsPadHud]); null with none.
     */
    fun pad(): io.github.bogdanr.polyorama.core.midi.SurfaceView? = null
    /** A lesson, its offer, a tip or its last line on this wall now (SMC-PAD plan PD8, drawn by [VmsLessonCard]); null with none. */
    fun lesson(): io.github.bogdanr.polyorama.core.tutorial.TutorialState.View? = null
    /** A string key of the surface's ("pad_v_drums") or of a lesson's in the viewer's language. */
    fun string(key: String): String = key
    /** What the knobs of the pad that plays the instrument turn, for the rings beside the handles ([VmsPicture.hints]); null with no pad. */
    fun hints(): VmsPadHints? = null
    /** The loudspeakers the instrument is heard through, for the Mix's room from above ([VmsPicture.room]); null when a sound cannot be placed. */
    fun room(): VmsRoom? = null
    /** The songs' places, for the Songs picture ([VmsPicture.songs]); null on a device that keeps one session only. */
    fun songs(): VmsSongTiles? = null

    companion object {
        /** Set once by the app that has an engine (the wall's agent). */
        @Volatile var current: VmsFeed? = null
    }
}
