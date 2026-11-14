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
    /** One of the picture's words in the viewer's language. */
    fun word(english: String): String = english

    companion object {
        /** Set once by the app that has an engine (the wall's agent). */
        @Volatile var current: VmsFeed? = null
    }
}
