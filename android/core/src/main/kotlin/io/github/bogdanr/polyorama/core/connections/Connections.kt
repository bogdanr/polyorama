package io.github.bogdanr.polyorama.core.connections

/**
 * Connections: what the room is connected to (owner 2026-12-03: "I have to look for them in all the
 * projectors to see where they are added", "it's not clear if it's actually connected", "this needs
 * to be consistent across all config surfaces whether it's the phone app, the web or the walls").
 *
 * One rule for the three screens, pure and tested on the host: the room's Bluetooth devices as one
 * list (a device appears once, with the projector it is on), and each service (photos, cameras,
 * voice) with one state for the room. The agent fills it from every projector
 * (`GET /api/connections`); the web, the phone and the wall draw what it says.
 */
object Connections {

    // ---- Bluetooth devices ---------------------------------------------------------------------

    /** What one projector says about one device: a row of its `GET /api/bluetooth`. */
    data class Seen(
        val unit: String,
        val addr: String,
        val name: String,
        val kind: String,
        /** The projector's pairing state: waiting, bonding, connecting, paired, `failed: why`, or null. */
        val state: String?,
        val connected: Boolean,
        /** Paired or remembered on this projector (a room device is listed by all of them). */
        val here: Boolean,
        val roams: Boolean,
        /** A room device: the projector the room uses it on, or null (not decided). */
        val on: String?,
        val protected: Boolean = false,
    )

    enum class DeviceState(val id: String) {
        CONNECTED("connected"), WAITING("waiting"), PAIRING("pairing"), CONNECTING("connecting"),
        FAILED("failed"), OFF("off"), AWAY("away");

        /** The order of the list: what works first, what is on its way, what needs a look, the rest. */
        val rank: Int get() = when (this) {
            CONNECTED -> 0
            WAITING, PAIRING, CONNECTING -> 1
            FAILED -> 2
            OFF -> 3
            AWAY -> 4
        }
    }

    /** One device of the room. [unit] is the projector it is on; [also] the others it is paired with. */
    data class Device(
        val addr: String,
        val name: String,
        val kind: String,
        val state: DeviceState,
        /** Why it failed, in the projector's words; null otherwise. */
        val detail: String?,
        val unit: String,
        val also: List<String>,
        val roams: Boolean,
        val protected: Boolean,
    ) {
        val connected get() = state == DeviceState.CONNECTED
    }

    /** A projector's own words for a device, as one state. */
    fun stateOf(state: String?, connected: Boolean): DeviceState = when {
        state == "waiting" -> DeviceState.WAITING
        state == "bonding" -> DeviceState.PAIRING
        state == "connecting" -> DeviceState.CONNECTING
        state?.startsWith("failed") == true -> DeviceState.FAILED
        connected -> DeviceState.CONNECTED
        state == "paired" -> DeviceState.OFF
        else -> DeviceState.AWAY
    }

    /**
     * The room's devices from what every projector reported. A device is listed once: on the
     * projector the room uses it on, else the one it is connected to, else one that is busy with
     * it, else the first one that has it. A projector that only knows a room device by name (it
     * never paired it) doesn't count as having it. Connected first, then by name.
     */
    fun devices(seen: List<Seen>): List<Device> = seen.groupBy { it.addr }.mapNotNull { (addr, rows) ->
        val have = rows.filter { it.here }.sortedBy { it.unit }
        val on = rows.firstNotNullOfOrNull { it.on }
        val at = when {
            on != null -> rows.firstOrNull { it.unit == on }
            else -> have.firstOrNull { it.connected }
                ?: have.firstOrNull { stateOf(it.state, false).rank == 1 }
                ?: have.firstOrNull()
        }
        val unit = on ?: at?.unit ?: return@mapNotNull null
        val any = at ?: have.firstOrNull() ?: rows.first()
        // The projector it is on did not answer: nobody can say more than "away".
        val state = if (at == null) DeviceState.AWAY else stateOf(at.state, at.connected)
        Device(
            addr = addr,
            name = any.name,
            kind = any.kind,
            state = state,
            detail = at?.state?.takeIf { state == DeviceState.FAILED }?.substringAfter("failed", "")?.trimStart(':', ' ')?.ifEmpty { null },
            unit = unit,
            also = have.map { it.unit }.filter { it != unit },
            roams = rows.any { it.roams },
            protected = at?.protected ?: false,
        )
    }.sortedWith(compareBy({ it.state.rank }, { it.name.lowercase() }, { it.addr }))

    /** "3 devices, 2 connected", as numbers: the wall's and the phone's one-line summary. */
    fun count(devices: List<Device>): Pair<Int, Int> = devices.size to devices.count { it.connected }

    // ---- Services ------------------------------------------------------------------------------

    /**
     * Something on the network the room uses. [id] is what it gives (the screens name it so);
     * [product] what it is; [urlKey] the room setting with its addresses. The key is a file on
     * each projector, never a setting.
     */
    data class Service(val id: String, val product: String, val urlKey: String, val keyNeeded: Boolean)

    const val PHOTOS = "photos"
    const val CAMERAS = "cameras"
    const val VOICE = "voice"

    val SERVICES = listOf(
        Service(PHOTOS, "Immich", "immich_url", keyNeeded = true),
        // Frigate without sign-in takes no key.
        Service(CAMERAS, "Frigate", "frigate_url", keyNeeded = false),
        Service(VOICE, "fono", "fono_url", keyNeeded = true),
    )

    fun service(id: String?): Service? = SERVICES.firstOrNull { it.id == id }

    enum class ServiceState(val id: String) {
        /** No address. */
        NOT_SET("not_set"),
        /** An address, and no key on a projector that needs one. */
        NO_KEY("no_key"),
        /** It answers and turns the key down. */
        KEY_REFUSED("key_refused"),
        UNREACHABLE("unreachable"),
        /** Set up and not asked yet. */
        CHECKING("checking"),
        CONNECTED("connected"),
        /** Set up, and no projector has a use for it (no camera is on). */
        UNUSED("unused");

        companion object {
            fun of(id: String?) = entries.firstOrNull { it.id == id }
        }
    }

    /** What one projector knows about one service. [ok] null = it has not asked yet. */
    data class Fact(
        val address: Boolean,
        val keySet: Boolean,
        val used: Boolean = true,
        val ok: Boolean? = null,
        /** False: it answered and refused the key. */
        val keyOk: Boolean? = null,
        val error: String? = null,
    )

    fun state(s: Service, f: Fact): ServiceState = when {
        !f.address -> ServiceState.NOT_SET
        !f.used -> ServiceState.UNUSED
        s.keyNeeded && !f.keySet -> ServiceState.NO_KEY
        f.keyOk == false -> ServiceState.KEY_REFUSED
        f.ok == true -> ServiceState.CONNECTED
        f.ok == false -> ServiceState.UNREACHABLE
        else -> ServiceState.CHECKING
    }

    /** The room's state of a service: [state], and how many of the projectors that use it are in it. */
    data class Room(val state: ServiceState, val count: Int, val of: Int)

    /** What needs a hand comes first: one projector without the key outweighs two that are connected. */
    private val WORST = listOf(
        ServiceState.NOT_SET, ServiceState.KEY_REFUSED, ServiceState.NO_KEY, ServiceState.UNREACHABLE,
        ServiceState.CHECKING, ServiceState.CONNECTED,
    )

    /**
     * One state for the room from each projector's. Projectors with no use for the service are left
     * out; when none has a use for it, the room's state is [ServiceState.UNUSED].
     */
    fun room(states: Collection<ServiceState>): Room {
        val used = states.filter { it != ServiceState.UNUSED }
        if (used.isEmpty()) return Room(if (states.isEmpty()) ServiceState.CHECKING else ServiceState.UNUSED, 0, 0)
        val worst = WORST.first { it in used }
        return Room(worst, used.count { it == worst }, used.size)
    }
}
