package io.github.bogdanr.polyorama.core.api

/**
 * What a phone token may do (phone-remote plan v2, S1.6; settings-ia plan v1, P1).
 *
 * A phone is a remote, not an administrator: it drives the walls (content, apps, media, the lamp,
 * the remote keys) and reads what it needs to draw its screens. A phone paired with
 * [Credentials.SCOPE_MANAGE] may also change settings and run the narrow group actions, but no
 * phone may change the room's membership, issue or revoke tokens, re-key the cluster or uninstall
 * the agent — a lost phone must never be able to take the room over.
 *
 * An allow-list, not a deny-list: a new endpoint is closed to phones until it is listed here.
 * The same list is used by the projector app (which enforces it) and by the phone app and the web
 * UI (which hide what they may not call), so the three cannot drift apart.
 */
object PhonePolicy {
    /** Reads a phone needs: the catalogue, the room rail, the launcher state, media, the lamp. */
    val READS: Set<String> = setOf(
        "/api/instrument", "/api/instrument/preview", "/api/instrument/preview/capabilities", "/api/instrument/tests", "/api/instrument/test.wav", "/api/status", "/api/telemetry", "/api/info", "/api/clock", "/api/events", "/api/audio", "/api/volume",
        "/api/launcher", "/api/apps", "/api/apps/icon", "/api/media", "/api/catalog",
        "/api/remote/room", "/api/room", "/api/room/sensor",
        "/api/scene", "/api/light", "/api/light/shape", "/api/lamp",
        "/api/music", "/api/music/thumb", "/api/games/pong", "/api/presets",
        // The 18+ lock (adult lock plan v3): its state, and unlock with the PIN / lock.
        "/api/adult",
        // The Library (phone-ui v5): room-wide favourites, art collections, the ambient clips.
        "/api/favourites", "/api/art", "/api/video", "/api/video/poster", "/api/video/strip",
        // "Play on this phone" (phone-ui v5 round 2): a mood's pack, a clip, a work, a visual's preset.
        "/api/moods/pack", "/api/video/file", "/api/music/file",
        // The entity (plan entity-v1): whether it is set up and here.
        "/api/entity",
        // Lessons (SMC-PAD plan PD8): the VMS-1 screen's "?" asks what there is.
        "/api/tutorial", "/api/tutorial/sheets",
        // VMS-1's songs (pad layout plan VP3): the list on the phone's VMS-1 screen, and a song's file to keep.
        "/api/vms/songs", "/api/vms/songs/file",
    )

    /**
     * Reads keyed in the path: a work's image (`/api/art/img/<key>`) and an art collection's file
     * (`/api/art/<id>`, one segment; not the web UI's search, which goes to the internet).
     */
    fun keyedRead(path: String): Boolean = path.startsWith("/api/art/img/") ||
        (path.startsWith("/api/art/") && path.removePrefix("/api/art/").let { it.isNotEmpty() && '/' !in it && it != "search" && it != "resolve" })

    /** Writes a phone may make: content, apps, media, the lamp, the remote. Never the room. */
    val WRITES: Set<String> = setOf(
        "/api/instrument", "/api/instrument/preview", "/api/instrument/tests", "/api/remote/key", "/api/remote/target",
        "/api/catalog/start", "/api/catalog/stop", "/api/catalog/step", "/api/vms/join", "/api/vms/songs", "/api/tutorial/start",
        "/api/apps/launch", "/api/apps/close", "/api/apps/move", "/api/media",
        "/api/scene", "/api/scene/trial", "/api/light", "/api/light/shape",
        "/api/power", "/api/identify", "/api/audio", "/api/volume",
        "/api/music/play", "/api/music/fav", "/api/games/pong", "/api/presets/run",
        "/api/adult",
        // Room-wide favourites (phone-ui v5).
        "/api/favourites",
        // The entity: a question typed on the phone, and sending it away (never its key).
        "/api/entity/talk", "/api/entity/stop",
    )

    /**
     * Extra reads for [Credentials.SCOPE_MANAGE]: the Settings screen and the diagnostics it links
     * to (network state, incidents, logs, crash reports, the action catalogue).
     */
    val MANAGE_READS: Set<String> = READS + setOf(
        "/api/settings", "/api/colour", "/api/net", "/api/net/incidents",
        "/api/log", "/api/crashes", "/api/actions",
        // Bluetooth devices plan v1: the Devices screen (a remote-only phone sees nothing).
        "/api/bluetooth",
        // Connections (owner 2026-12-03): the home's devices as one list and each service's state.
        "/api/connections",
        // Muse plan v1: the headband's readings and the live mirror.
        "/api/muse", "/api/muse/stream", "/api/muse/profiles", "/api/muse/sessions",
        // The calibrate card (keystone-off plan v1): tilt sensor, keystone, focus.
        "/api/projector",
        // A projector's own page (plan fit-picture v1): fit, focus, compare, earlier versions, the Kinect's alignment.
        "/api/align/auto", "/api/align/compare", "/api/focus/auto", "/api/room/history", "/api/kinect/calibrate",
    )

    /**
     * Extra writes for [Credentials.SCOPE_MANAGE]. Group actions are narrowed further by
     * [MANAGE_ACTIONS]: a phone may switch the walls on or off, identify them, open the menu or
     * start a scene — not run an arbitrary action from the catalogue.
     */
    val MANAGE_WRITES: Set<String> = WRITES + setOf(
        "/api/settings", "/api/colour", "/api/keystone/correct", "/api/keystone/off", "/api/focus", "/api/actions/run",
        "/api/bluetooth/scan", "/api/bluetooth/pair", "/api/bluetooth/forget",
        "/api/bluetooth/rename", "/api/bluetooth/test", "/api/bluetooth/use",
        // Asking a service again is a phone's business; its key is not (like the entity's and Immich's).
        "/api/connections/test",
        "/api/muse/record", "/api/muse/stop", "/api/muse/baseline", "/api/muse/open", "/api/muse/demo",
        // Muse plan v2: Unwind's profiles, managed and started from the phone.
        "/api/muse/profiles/add", "/api/muse/profiles/rename", "/api/muse/profiles/delete", "/api/muse/profiles/set",
        "/api/muse/relax",
        // Keystone by hand on the phone (owner 2026-11-27): the wall shows the alignment grid, a dragged
        // corner is previewed, then saved with `POST /api/room op=corner|tune|corners_reset`.
        "/api/room", "/api/room/setup", "/api/room/preview",
        // A projector's own page (plan fit-picture v1). Refused until 2026-12-28: "Calibrate" did nothing on the owner's
        // phone. `/api/rooms` is narrowed by [mayRooms].
        "/api/align/auto", "/api/align/compare", "/api/focus/auto", "/api/kinect/calibrate", "/api/rooms",
    )

    /** `POST /api/rooms`: a phone gives a projector its number (`op=wall`); which rooms there are and who is in them, never. */
    fun mayRooms(scope: String?, op: String): Boolean =
        if (scope == Credentials.SCOPE_REMOTE || scope == Credentials.SCOPE_MANAGE) scope == Credentials.SCOPE_MANAGE && op == "wall" else true

    /** The only action ids a phone may run through `POST /api/actions/run`. */
    val MANAGE_ACTIONS: Set<String> = setOf(
        "wake", "standby", "identify", "colour_test", "menu", "show_ambient", "stop",
    )

    /**
     * A call relayed to another wall (`/api/u/<unit>/api/...`) is judged by the call that wall gets:
     * a phone reaches every wall of its room through the one it talks to.
     */
    fun inner(path: String): String = if (path.startsWith("/api/u/"))
        "/" + path.removePrefix("/api/u/").substringAfter('/', "").substringBefore('?').trimEnd('/') else path

    /** The token's scope is [Credentials.SCOPE_REMOTE]: is this call one a phone may make? */
    fun may(method: String, path0: String): Boolean = inner(path0).let { path -> when (method) {
        "GET" -> path in READS || keyedRead(path)
        "POST" -> path in WRITES
        else -> false
    } }

    /** The same question for a token of any scope (only a phone token is limited). */
    fun may(scope: String?, method: String, path0: String): Boolean = inner(path0).let { path -> when (scope) {
        Credentials.SCOPE_REMOTE -> may(method, path)
        Credentials.SCOPE_MANAGE -> when (method) {
            "GET" -> path in MANAGE_READS || may("GET", path)
            "POST" -> path in MANAGE_WRITES
            else -> false
        }
        else -> true
    } }

    /** Is [action] one a [Credentials.SCOPE_MANAGE] phone may run? */
    fun mayRun(scope: String?, action: String): Boolean = when (scope) {
        Credentials.SCOPE_REMOTE -> false
        Credentials.SCOPE_MANAGE -> action in MANAGE_ACTIONS || action.startsWith("scene.")
        else -> true
    }
}
