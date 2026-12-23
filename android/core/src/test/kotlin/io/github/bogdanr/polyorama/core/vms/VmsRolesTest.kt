package io.github.bogdanr.polyorama.core.vms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The room's walls dealt by importance (plan vms-room-layout v1): what each wall is for, from where it is. */
class VmsRolesTest {
    private fun deal(vararg a: Float) = VmsRoles.deal(a).toList()

    @Test fun oneWallFollowsTheHands() {
        assertEquals(listOf(VmsRole.ALONE), deal(0f))
        assertEquals(emptyList(), deal())
    }

    @Test fun theFrontThenTheShapingThenTheMixer() {
        assertEquals(listOf(VmsRole.FRONT, VmsRole.SHAPED), deal(0f, 70f), "two walls: the second is where the sound is shaped, whichever side it is on")
        assertEquals(listOf(VmsRole.SHAPED, VmsRole.FRONT), deal(-70f, 5f))
        assertEquals(listOf(VmsRole.SHAPED, VmsRole.FRONT, VmsRole.MIXER), deal(-60f, 0f, 60f))
        assertEquals(listOf(VmsRole.FRONT, VmsRole.MIXER, VmsRole.SHAPED), deal(0f, 40f, 80f), "both on the right: the nearer is the mixer")
        assertEquals(listOf(VmsRole.MIXER, VmsRole.SHAPED, VmsRole.FRONT), deal(-80f, -40f, 0f), "both on the left: the nearer is the shaping")
        assertEquals(listOf(VmsRole.FRONT, VmsRole.HEARD), deal(0f, 180f), "front and back: the back is sand")
    }

    /** The owner's living room: two pictures left, one in front, two right, four behind (one of them under another). */
    @Test fun aRoomAllRound() {
        val roles = deal(-108f, -72f, 0f, 72f, 108f, 146f, 180f, -146f, 180f)
        assertEquals(listOf(VmsRole.BORN, VmsRole.SHAPED, VmsRole.FRONT, VmsRole.MIXER, VmsRole.HEARD), roles.take(5))
        assertEquals(VmsRole.HEARD_DRUMS, roles[5]); assertEquals(VmsRole.HEARD_BASS, roles[7])
        assertTrue(roles.drop(5).all { it.sand }, "all that is behind is sand")
        assertEquals(1, roles.count { it == VmsRole.FRONT })
    }

    /** What is on the back wall is behind, however far to a side; what is on a side wall is not. */
    @Test fun theBackWallIsBehind() {
        assertEquals(136f, VmsRoles.angle(Math.PI, -1.0, 1.0), "the back wall's right-hand picture, 135 degrees round")
        assertEquals(-136f, VmsRoles.angle(Math.PI, 1.0, 1.0))
        assertEquals(134f, VmsRoles.angle(Math.PI / 2, 3.0, 1.0), "a deep room's side wall, far back")
        assertEquals(72f, Math.round(VmsRoles.angle(Math.PI / 2, -0.5, 1.5)).toFloat())
        assertEquals(0f, VmsRoles.angle(0.0, 0.0, 1.0))
    }

    @Test fun aRowWithNoRoomKnown() {
        assertEquals(listOf(VmsRole.SHAPED, VmsRole.FRONT, VmsRole.MIXER), VmsRoles.deal(VmsRoles.row(3)).toList())
        val five = VmsRoles.deal(VmsRoles.row(5)).toList()
        assertEquals(listOf(VmsRole.BORN, VmsRole.SHAPED, VmsRole.FRONT, VmsRole.MIXER, VmsRole.HEARD), five)
        for (n in 1..10) assertEquals(if (n == 1) 0 else 1, VmsRoles.deal(VmsRoles.row(n)).count { it == VmsRole.FRONT }, "$n walls")
    }

    /** What a wall shows of the instrument by its part: the front keeps the pattern, the side walls the sound. */
    @Test fun whatAWallShows() {
        val v = VmsInstrument(object : SynthPort {
            override fun send(wire: String) = Unit
            override fun sendAt(atMs: Long, wire: String) = Unit
            override fun nowMs() = 1000L
            override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int = 0
            override fun tapsSelect(bus: Int) = Unit
            override val sampleRate = 48000
        })
        v.init()
        v.show(VmsView.FILTER)
        v.place(VmsRole.FRONT, true); assertEquals(VmsView.LINE, v.shown)
        v.place(VmsRole.SHAPED, true); assertEquals(VmsView.FILTER, v.shown)
        v.place(VmsRole.BORN, true); assertEquals(VmsView.SOURCE, v.shown)
        v.place(VmsRole.MIXER, true); assertEquals(VmsView.MIX, v.shown)
        v.show(VmsView.SOURCE)
        v.place(VmsRole.SHAPED, true); assertEquals(VmsView.FILTER, v.shown, "the Source has its own wall")
        v.place(VmsRole.SHAPED, false); assertEquals(VmsView.SOURCE, v.shown, "with no wall for it, the Source is shown where the sound is shaped")
        v.show(VmsView.MIX)
        v.place(VmsRole.FRONT, true); assertEquals(VmsView.MIX, v.shown); assertEquals(VmsMachine.BASS, v.hand, "under the Mix the machine in hand is the one that was")
        v.place(VmsRole.SHAPED, true); assertEquals(VmsView.FILTER, v.shown)
        v.show(VmsView.VOICE)
        v.place(VmsRole.FRONT, true); assertEquals(VmsView.PATTERN, v.shown)
        v.place(VmsRole.BORN, true); assertEquals(VmsView.VOICE, v.shown)
        v.place(1, 3); assertEquals(null, v.role, "dealt by its place in the row again")
    }

    /** A control surface in the hand stays on its page while others play elsewhere; the walls do not know of it. */
    @Test fun aPinnedDeviceStaysOnItsPage() {
        val v = VmsInstrument(object : SynthPort {
            override fun send(wire: String) = Unit
            override fun sendAt(atMs: Long, wire: String) = Unit
            override fun nowMs() = 1000L
            override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray): Int = 0
            override fun tapsSelect(bus: Int) = Unit
            override val sampleRate = 48000
        })
        v.init(); v.show(VmsView.PATTERN); v.pin(VmsView.MIX)
        assertEquals(VmsView.MIX, v.shown); assertEquals(VmsView.PATTERN, v.view)
        v.show(VmsView.LINE); assertEquals(VmsView.MIX, v.shown); assertEquals(VmsView.LINE, v.view)
        v.pin(null); assertEquals(VmsView.LINE, v.shown)
    }
}
