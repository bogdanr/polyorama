package io.github.bogdanr.polyorama.core.connections

import io.github.bogdanr.polyorama.core.connections.Connections.DeviceState
import io.github.bogdanr.polyorama.core.connections.Connections.Fact
import io.github.bogdanr.polyorama.core.connections.Connections.Seen
import io.github.bogdanr.polyorama.core.connections.Connections.ServiceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConnectionsTest {
    private fun seen(
        unit: String, addr: String, name: String = addr, kind: String = "speaker", state: String? = null,
        connected: Boolean = false, here: Boolean = true, roams: Boolean = true, on: String? = null,
    ) = Seen(unit, addr, name, kind, state, connected, here, roams, on)

    /** Every projector lists a room device; the room shows it once, on the projector that uses it. */
    @Test
    fun aRoomDeviceIsListedOnceOnTheProjectorThatUsesIt() {
        val list = Connections.devices(listOf(
            seen("u1", "AA", "JBL", on = "u2", here = false),
            seen("u2", "AA", "JBL", on = "u2", connected = true),
            seen("u3", "AA", "JBL", on = "u2", state = "paired"),
        ))
        assertEquals(1, list.size)
        val d = list[0]
        assertEquals("u2", d.unit)
        assertEquals(DeviceState.CONNECTED, d.state)
        assertEquals(listOf("u3"), d.also, "u1 only knows its name: it doesn't have it")
    }

    @Test
    fun aDeviceOfOneProjectorStaysThere() {
        val list = Connections.devices(listOf(
            seen("u1", "BB", "Pad", kind = "gamepad", roams = false, state = "paired"),
            seen("u2", "BB", "Pad", kind = "gamepad", roams = false, connected = true),
        ))
        assertEquals("u2", list.single().unit, "where it is connected")
        assertEquals(listOf("u1"), list.single().also)
    }

    @Test
    fun theProjectorItIsOnIsOff() {
        val d = Connections.devices(listOf(seen("u1", "AA", "JBL", on = "u9", state = "paired"))).single()
        assertEquals("u9", d.unit)
        assertEquals(DeviceState.AWAY, d.state)
        assertEquals(listOf("u1"), d.also)
    }

    @Test
    fun aNameAloneIsNotADevice() {
        assertEquals(emptyList(), Connections.devices(listOf(seen("u1", "AA", here = false))))
    }

    @Test
    fun connectedFirstThenByName() {
        val list = Connections.devices(listOf(
            seen("u1", "A1", "Zed", state = "paired"),
            seen("u1", "A2", "beta"),
            seen("u1", "A3", "Alpha", state = "failed: not heard (hold its Bluetooth button until it blinks)"),
            seen("u1", "A4", "Mid", state = "connecting"),
            seen("u1", "A5", "Yak", connected = true),
            seen("u1", "A6", "able", connected = true),
        ))
        assertEquals(listOf("able", "Yak", "Mid", "Alpha", "Zed", "beta"), list.map { it.name })
        assertEquals("not heard (hold its Bluetooth button until it blinks)", list[3].detail)
        assertNull(list[0].detail)
        assertEquals(6 to 2, Connections.count(list))
    }

    /** A failure outlives the link: the web said "failed" for a speaker that still played. */
    @Test
    fun statesReadLikeTheProjectorMeansThem() {
        assertEquals(DeviceState.FAILED, Connections.stateOf("failed: x", true))
        assertEquals(DeviceState.PAIRING, Connections.stateOf("bonding", false))
        assertEquals(DeviceState.OFF, Connections.stateOf("paired", false))
        assertEquals(DeviceState.CONNECTED, Connections.stateOf("paired", true))
        assertEquals(DeviceState.AWAY, Connections.stateOf(null, false))
    }

    private val photos = Connections.service(Connections.PHOTOS)!!
    private val cameras = Connections.service(Connections.CAMERAS)!!

    @Test
    fun aServiceHasOneState() {
        assertEquals(ServiceState.NOT_SET, Connections.state(photos, Fact(address = false, keySet = true, ok = true)))
        assertEquals(ServiceState.NO_KEY, Connections.state(photos, Fact(address = true, keySet = false, ok = true)))
        assertEquals(ServiceState.KEY_REFUSED, Connections.state(photos, Fact(true, true, ok = true, keyOk = false)))
        assertEquals(ServiceState.CONNECTED, Connections.state(photos, Fact(true, true, ok = true, keyOk = true)))
        assertEquals(ServiceState.UNREACHABLE, Connections.state(photos, Fact(true, true, ok = false, error = "timeout")))
        assertEquals(ServiceState.CHECKING, Connections.state(photos, Fact(true, true)))
        // Frigate without sign-in takes no key; a projector without a camera has no use for it.
        assertEquals(ServiceState.CONNECTED, Connections.state(cameras, Fact(true, false, ok = true)))
        assertEquals(ServiceState.UNUSED, Connections.state(cameras, Fact(true, false, used = false)))
    }

    @Test
    fun theRoomSaysWhatNeedsAHand() {
        val c = ServiceState.CONNECTED
        assertEquals(Connections.Room(c, 3, 3), Connections.room(listOf(c, c, c)))
        assertEquals(Connections.Room(ServiceState.NO_KEY, 1, 3), Connections.room(listOf(c, ServiceState.NO_KEY, c)))
        assertEquals(Connections.Room(ServiceState.UNREACHABLE, 2, 3),
            Connections.room(listOf(ServiceState.UNREACHABLE, c, ServiceState.UNREACHABLE, ServiceState.UNUSED)))
        assertEquals(ServiceState.UNUSED, Connections.room(listOf(ServiceState.UNUSED, ServiceState.UNUSED)).state)
        assertEquals(ServiceState.CONNECTED, Connections.room(listOf(ServiceState.UNUSED, c)).state)
        assertEquals(ServiceState.CHECKING, Connections.room(emptyList()).state)
    }

    /** Owner 2026-12-05: "I can't see what IP address it's connected to". */
    @Test
    fun whereAServiceIsReachedIsItsHostAndPort() {
        assertEquals("192.168.0.20:10300", Connections.where("tcp://192.168.0.20:10300"))
        assertEquals("192.168.0.20:11434", Connections.where("http://192.168.0.20:11434/v1/models"))
        assertEquals("photos.example.org", Connections.where(" https://photos.example.org/ "))
        assertEquals("nvr:5000", Connections.where("http://user:secret@nvr:5000"), "never a password")
        assertEquals("192.168.0.10:2283", Connections.where("192.168.0.10:2283"))
        assertNull(Connections.where(""))
        assertNull(Connections.where(null))
        assertEquals(true, Connections.wyoming("tcp://192.168.0.20:10300"))
        assertEquals(false, Connections.wyoming("http://192.168.0.20:11434"))
        assertEquals(false, Connections.wyoming(null))
    }

    /** Owner 2026-12-05: "say audio works without the key and if the key works or not for other things". */
    @Test
    fun theKeyHasItsOwnWordApartFromTheState() {
        assertNull(Connections.keyState(keySet = false, verdict = false), "no key: nothing to say about it")
        assertEquals(Connections.KeyState.OK, Connections.keyState(true, true))
        assertEquals(Connections.KeyState.REFUSED, Connections.keyState(true, false))
        assertEquals(Connections.KeyState.UNKNOWN, Connections.keyState(true, null))
        // fono over Wyoming: speech is connected, and its API turned the key down.
        val voice = Connections.service(Connections.VOICE)!!
        assertEquals(ServiceState.CONNECTED, Connections.state(voice, Fact(address = true, keySet = true, ok = true, keyOk = null)))
        val ok = Connections.KeyState.OK
        assertEquals(Connections.KeyState.REFUSED, Connections.roomKey(listOf(ok, Connections.KeyState.REFUSED, null)))
        assertEquals(Connections.KeyState.UNKNOWN, Connections.roomKey(listOf(ok, Connections.KeyState.UNKNOWN)))
        assertEquals(ok, Connections.roomKey(listOf(ok, null, ok)))
        assertNull(Connections.roomKey(listOf(null, null)))
        for (k in Connections.KeyState.entries) assertEquals(k, Connections.KeyState.of(k.id))
    }

    @Test
    fun theRoomShowsTheAddressMostProjectorsUse() {
        assertEquals("a:1", Connections.common(listOf("a:1", "b:2", "a:1", null)))
        assertEquals("a:1", Connections.common(listOf("a:1", "b:2")), "a tie: the first")
        assertNull(Connections.common(listOf<String?>(null, null)))
        assertNull(Connections.common(emptyList<String?>()))
    }

    @Test
    fun everyServiceHasItsAddressSetting() {
        for (s in Connections.SERVICES) {
            val def = io.github.bogdanr.polyorama.core.cluster.SettingsRegistry.byKey(s.urlKey)
            assertEquals(io.github.bogdanr.polyorama.core.cluster.SettingDef.Type.URLS, def?.type, s.urlKey)
        }
    }
}
