package io.github.bogdanr.polyorama.agent

import android.os.Build
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.launcher.Apps
import io.github.bogdanr.polyorama.agent.launcher.CatalogRunner
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.KeyLog
import io.github.bogdanr.polyorama.agent.launcher.Lang
import io.github.bogdanr.polyorama.agent.launcher.LauncherPrefs
import io.github.bogdanr.polyorama.agent.launcher.MusicLibrary
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.launcher.Tiles
import io.github.bogdanr.polyorama.agent.video.VideoLibrary
import io.github.bogdanr.polyorama.agent.video.VideoEdits
import io.github.bogdanr.polyorama.agent.video.VideoFetch
import io.github.bogdanr.polyorama.core.video.ClipEdit
import io.github.bogdanr.polyorama.core.video.Crop
import io.github.bogdanr.polyorama.core.video.LoopMode
import io.github.bogdanr.polyorama.core.video.Placement
import io.github.bogdanr.polyorama.core.video.VideoClip
import io.github.bogdanr.polyorama.core.video.VideoPresets
import io.github.bogdanr.polyorama.core.actions.Actions
import io.github.bogdanr.polyorama.core.adult.AdultGate
import io.github.bogdanr.polyorama.core.actions.Presets
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Mood
import io.github.bogdanr.polyorama.agent.scene.SceneAudio
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.agent.scene.SceneStats
import io.github.bogdanr.polyorama.synth.Synth
import io.github.bogdanr.polyorama.agent.scene.ShapeDraw
import io.github.bogdanr.polyorama.agent.scene.ShapePreview
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.light.MaskDef
import io.github.bogdanr.polyorama.core.light.Masks
import io.github.bogdanr.polyorama.core.light.ShapeLint
import io.github.bogdanr.polyorama.core.light.Transition
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.room.RoomPlan
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.scene.MusicSync
import io.github.bogdanr.polyorama.core.scene.Favourites
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.api.Credentials
import io.github.bogdanr.polyorama.core.api.Pairing
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * HTTP API, port [AgentService.PORT] (the probe keeps 8300). API version [API_VERSION].
 *
 * Arguments come as a query string, a form body or a JSON object body (`{"state":"wake"}`), see
 * [Request]. GETs are open; POSTs need a caller from [Security.caller] (open until a PIN is set).
 *
 *   GET  /api/info                            api_version, unit id, name, wall, model, version, auth state
 *   GET  /api/status                          version, power, guard, clock, boot timing ("/" too while no web UI)
 *   GET  /api/clock                           synced, mono_to_show_ns
 *   GET  /api/events                          Server-Sent Events: status first, then telemetry/power/alarm/
 *                                             guard/launcher/key/pairing (see [Events]); `?token=` accepted
 *   POST /api/power?state=standby|wake        this wall, through [io.github.bogdanr.polyorama.core.api.PowerPolicy]
 *   GET|POST /api/guard                       410 Gone (standby plan v3: the guard has no modes; state in /api/status)
 *   POST /api/admin/remove                    deactivate the device admin (before uninstalling)
 *   GET  /api/log  GET /api/keys              recent events / remote keys (text)
 *   POST /api/identify                        big wall number + name on this wall (6 s)
 *   GET  /api/colour                          the colour test showing here + this projector's colour match
 *   POST /api/colour?red=&green=&blue=        colour match, 40..100 % each (missing = as it is); the quick
 *                                             path for a slider being dragged (same values as the gain_* settings)
 *   GET  /api/launcher  POST /api/launcher?wall=&name=&peers=&display=&idle=&idle_min=&tz=&lang=&apps=
 *   GET  /api/apps                            this unit's Apps page: row (shared apps, then its own),
 *                                             pending (shared, not installed yet), apps (every launchable
 *                                             app here), suggested, open. Its own apps: POST /api/launcher
 *                                             app_add=<pkg> | app_remove=<pkg> (or apps=pkg,pkg for all)
 *   GET  /api/apps/sync                       the apps every projector has (app sync plan v1) and their state here
 *   POST /api/apps/wanted?package=&on=1|0[&rooms=a,b]   put an app on every projector (of those rooms), or stop
 *   POST /api/apps/sync[?now=1]               sync soon; now=1: don't wait for an idle projector (never while it plays)
 *   GET  /api/apps/icon?package=<pkg>         an app's real icon (PNG, brightness-capped like the wall)
 *
 * The phone remote (plan phone-remote v2, S1): quiet commands that change the room without opening
 * the menu on any wall, plus the models its four tabs read:
 *   GET  /api/catalog                         moods, items (label, icon, kind, placement, off, settings,
 *                                             running), this unit's app slots
 *   POST /api/catalog/start?id=[&<setting>=][&unit=]   start a catalogue item (`app:<pkg>` too)
 *   POST /api/catalog/stop                    back to the ambient field, no menu
 *   POST /api/catalog/step?dir=next|prev      the running carousel's next/previous item
 *   POST /api/apps/launch?package=[&unit=]    open an app on one projector, in front of its launcher
 *   POST /api/apps/close[?unit=]              bring that projector's launcher back
 *   POST /api/apps/move?to=<unit>[&unit=]     the app in front of one projector (`unit`, default this one) goes to
 *                                             another; YouTube resumes the same video at the same place
 *   GET  /api/media[?unit=]                   what plays on this projector (or on `unit`): package,
 *                                             app, title, artist, playing, position, next/prev
 *   POST /api/media?action=play|pause|toggle|next|prev|stop[&package=][&unit=]
 *                                             one transport button on that projector's session
 *   GET  /api/remote/room                     the projector rail: units, accent, online, lamp, target
 *   POST /api/remote/key?key=&repeat=&long=[&src=remote|ds4|pad|phone]   one remote key, as if the IR receiver heard it
 *   GET  /api/tutorial                        lessons (done, where put away), what shows now, tips on (SMC-PAD plan PD8)
 *   GET  /api/tutorial/sheets                 the SMC-PAD's cheat sheets, every mode of the remote, VMS-1 and the synth (PAD BANK's sheet too where it is another; each knob's name in both knob banks)
 *   POST /api/tutorial/start?id=&input=&open= starts a lesson on this wall (open=1: its instrument first); ?skip=1 (or /api/tutorial/skip) puts it away
 *   POST /api/tutorial/reset                  every lesson offered again (what was learnt stays)
 *   POST /api/remote/target?wall=             move the remote to a wall, no menu
 *
 *   GET  /api/telemetry                       latest sample, temperature alarm, lifetime counters
 *   GET  /api/history?minutes=1..1440         per-minute values from the first sample on (leading empty minutes
 *                                             left out), oldest first; null = no sample. temp_c, cpu_pct,
 *                                             mem_avail_mb, fan, wifi_dbm (averages), lamp 0/1, alarm 0-2 (max)
 *   POST /api/alarm?warn=80&crit=85           temperature alarm thresholds in °C
 *   GET  /api/scene                           running scene, settings, renderer stats (fps, ms per frame)
 *   POST /api/scene?id=ghosts[&seed=][&<setting>=<option|index>...]   start on every wall
 *   POST /api/scene?<setting>=<option|index>  change the running scene's settings (every wall)
 *   POST /api/scene?stop=1                    back to the menu on every wall
 *   GET  /api/windows[/frigate|/catalog|/still?source=]   Ferestre: cameras, windows, the NVR's and the catalog's (WindowsHttp)
 *   POST /api/windows/source|wall|frigate|catalog         change them
 *   POST /api/windows/show?source=|url=&name=&s=10&size=0.8&units=all|<unit,unit>   a camera over everything (Home Assistant)
 *   POST /api/windows/hide?units=                          takes it away
 *   POST /api/windows/place?id=  /places?json=|delete=|catalog=  /roles?front=&left=&...   where the whole room goes (WindowsHttp)
 *
 * The projector as a lamp (plan light-fixtures v3), replicated like a scene so every wall renders
 * the same light; Home Assistant, the web UI and the on-wall menu all write it through one surface:
 *   GET  /api/light                           on, brightness, rgb/temp, mask, fade, transition, content
 *                                             + the mask catalogue, transitions and light-capable scenes
 *   POST /api/light?on=&brightness=&rgb=&temp=&mask=&fade=&transition=&content=[&replay=1]   set the light (replay: entrance again)
 *   GET  /api/light/shape                     a shape on trial on this wall: compile result, frame cost
 *   POST /api/light/shape  (GLSL text/plain body | mask=<shape>)[&fps=&brightness=&rgb=&temp=&ttl=&name=&scale=]
 *                                             try a light shape on this wall only (plan light-shapes v2)
 *   POST /api/light/shape?stop=1              end the trial
 *
 * Actions, presets, cluster (plan web-ui v1 W3, v2 W5'.5). A group call (`target=all`) reaches every
 * wall and each unit runs it on itself; shared actions (scenes, overlays) run once:
 *   GET  /api/actions                         catalogue: id, label/icon keys, params, availability here
 *   POST /api/actions/run?id=&target=self|all[&<param>=]   run one action
 *   GET  /api/presets                         {rev, writer, presets:[{id,name,steps:[...]}]}
 *   POST /api/presets  {"presets":[...]}       replace the list (cluster-wide, last writer wins)
 *   POST /api/presets/run?id=[&target=all|self]  run a preset (all walls by default)
 *   GET  /api/presets/book  POST /api/presets/sync?book=   peer replication (text)
 *   GET  /api/cluster                         cluster id and every wall (name, wall, online, power)
 *   POST /api/cluster?action=wake|standby|identify|<action id>   = /api/actions/run?target=all
 *
 * Cluster (cluster plan v1 C2-C4). Any wall answers for all of them:
 *   GET  /api/settings                        schema + effective value + source of every setting of this wall
 *   POST /api/settings?<key>=<v>&override.<key>=<v>   cluster keys -> every wall, unit keys -> this wall
 *   POST /api/keystone/correct               auto keystone: correct now from the tilt sensor (OEM broadcast;
 *                                             never touches the sensor's zero point)
 *   GET/POST /api/projector/tilt[?undo=1]   HY450: the camera keystone's tilt reference; POST zeroes it to the pose now
 *   POST /api/keystone/off                   auto keystone off; HY450: corners flat too (calibrating by hand)
 *   GET  /api/projector                       tilt sensor + angles, keystone, focus (HY450) for the calibrate screens
 *   POST /api/focus?dir=up|down[&held=1][&coarse=1]  HY450: one focus motor step (held = the press-and-hold step, coarse = 10 of them); 409 while auto focus runs
 *   POST /api/focus/auto[?wait=1]              HY450 + camera: auto focus, in the background (wait=1: answers with the result)
 *   POST /api/focus/auto/stop                  ends a running auto focus where it is (GET /api/focus/auto: running, progress, last, moved, from_good)
 *   POST /api/dev/focus/sweep?pattern=&dir=&steps=[&cycle=][&exposure=]  dev: the lens swept while the camera streams, every frame's sharpness (focus-v2 FX8)
 *   GET  /api/room                            where every projector points (room plan v7), resolved
 *   POST /api/room?op=place|move|rotate|unpin|swap|width|reset|restore&unit=&rev=[&surface=&row=&col=&new_row=1|dir=|rotation=|other=|width_cm=|bottom_cm=|room=]
 *                                             one edit (409 + the current room if rev is stale)
 *        Advanced (room plan v8): op=feature_add&kind=&unit=[&x=&y=] | feature_place&id=&x=&y=[&w=&h=] |
 *        feature_remove&id= | face_role&id=&face=&role= | face_corner&id=&face=&index=&x=&y= |
 *        tune&unit=&on=1|0 | accept&unit= | point&unit=[&face=]&index=&x=&y= | grid&unit=[&face=]&cols=&rows= |
 *        pin_reset&unit=[&face=] | advanced_clear | history&id=
 *   GET  /api/room/history                    the last 20 rooms (id, time, label, summary)
 *   POST /api/room/setup?on=1|0[&unit=][&align=1]  every wall shows its tag (align: the alignment grid) while a
 *                                             setup screen is open (45 s, renew)
 *   POST /api/room/preview?unit=&index=&x=&y= | &c=<8 numbers>  a corner (or all four: TL, TR, BR, BL) being dragged: shown on that projector at once, unsaved
 *   GET  /api/room/sensor                     this unit's tilt sensor (read only)
 *   ANY  /api/u/<unit_id>/<api path>          the same call on another member (one hop, signed)
 *
 * Kinect lab (plan kinect-lab v1, D1): the probe owns the device; camera data only through here.
 *   GET  /api/kinect                          state, health, mount, settings, people count (no images)
 *   GET  /api/kinect/frame.jpg?kind=depth|ir|rgb&w=160..640&q=&overlay=1   one JPEG (needs a caller)
 *   GET  /api/camera                             the built-in camera: present, NVR switch (camera_nvr) and its RTSP stream (:8555/camera)
 *   GET  /api/camera/frame.jpg?q=                the built-in camera's live view, one JPEG (needs a caller; 409 while it measures)
 *   GET  /api/kinect/people                   E1/E3 people: positions, posture (needs a caller)
 *   GET  /api/kinect/room                     E2: people in room metres, wall distances (needs a caller)
 *   GET|POST /api/kinect/depth-record?secs=0..300[&every=1..4]|clear=1   raw depth recorder (dev; files/rec/NAME.kdr)
 *   POST /api/kinect/place?wall=&pos=&yaw=&mirror=&room_w=&room_d=&clear=1   where this Kinect is
 *   POST /api/kinect/learn | forget           learn / forget the empty room (E1 background)
 *   POST /api/kinect/floor                    measure the mount height from the floor
 *   POST /api/kinect/mount?h=                 set it by hand (m, 0 = forget)
 *   POST /api/kinect/release                  end a hand-driven probe session (kinect_test.sh)
 *   POST /api/kinect/frigate?key=&clear_key=1  Frigate API token for the event bridge (never returned)
 *   GET  /api/kinect/fx                       interactive effects: mode, presence, gestures, feed/draw lag
 *   POST /api/kinect/pong                     retired (old multi-wall pong); answers ok=false
 *   Tilt, on/off and experiments are UNIT settings: kinect_tilt, kinect_enabled, kinect_exp_*;
 *   effects: kinect_interactive (off|costumes|mirror), kinect_gestures, kinect_presence*
 *   GET  /api/games/pong                      Pong state (here, phase, score, sides, bands, boost, stats)
 *   POST /api/games/pong?action=open|close|new|sound  open on the Kinect's wall, leave, new game, sound check; settings pong_*
 *   POST /api/games/pong/board?action=open|close&from=&role=   peer only: show/close a scoreboard here
 *   GET  /api/games/fight[?trace=1]           Stick Fight state (phase, round, life, sides, stats); trace = last 30 s of figures + punches
 *   GET  /api/games/duck                      the sly duck's state (level, feathers, throws, hits, the last hits measured)
 *   POST /api/games/duck?action=open|close|new|throw[&x=&y=]  open on this (Kinect) wall (preview=1: any wall), leave, start again, a pretended throw (m); setting duck_level
 *   GET  /api/games/hoops                     the basketball coach: the training, the match and the team, what the Kinect sees of the ball, each player's progress (?seen=1: the last training's track)
 *   POST /api/games/hoops?action=open|close|new|next|prev  open on this (Kinect) wall (preview=1: any wall, nobody plays), leave, start again, another drill
 *   POST /api/games/fight?action=open|close|new|demo|sound  open on this (Kinect) wall, leave, new game, dummy vs dummy, sound check; settings fight_*
 *   GET  /api/games/paint                     light painting state (painters, strokes, hands)
 *   POST /api/games/paint?action=open|close|clear|save|demo[&quiet=1][&what=layers]  open on this (Kinect) wall, leave, a fresh black wall, save it, a ghost paints every brush (or colours over white)
 *   GET  /api/games/paint/art/<paint-….png>  a saved painting, or a deleted one still kept (the other walls' gallery of them: collection light-paintings)
 *   GET  /api/games/paint/paintings           the saved paintings (unit, file, title, image) + this wall's trash
 *   POST /api/games/paint/paintings/delete?file= | restore?file=   on the wall that keeps it (else /api/u/<unit>/...); 7 days in the trash
 *   POST /api/games/paint?action=trace[&s=20] | lead&ms= | splash&v=   record the brush hands to files/paint-trace.csv | hand prediction, ms (tuning) | Splash's sound 0 heavy, 1 wet, 2 wetter (plays a soft and a hard throw)
 *   GET  /api/cluster/members                 members (+ NSD candidates not in the cluster)
 *   GET  /api/cluster/state                   every member's status, telemetry, launcher, guard (cached live)
 *   GET  /api/events?scope=cluster            every member's events as {"unit_id","data"}
 *        &only=a,b | &skip=a,b                just these event types / all but these; `ready` ends the replay
 *   POST /api/cluster/join?addr=[&code=|pin=] add the unit at addr (no code/pin: it shows one on its wall)
 *   POST /api/cluster/remove?unit=            remove a member (then a new secret, if all others answer)
 *   POST /api/cluster/rekey                   new cluster secret on every member
 *   Peer-only: GET /api/cluster/digest, POST /api/cluster/sync[?full=1], GET /api/cluster/claim,
 *              POST /api/cluster/accept, /api/cluster/leave, /api/cluster/rekey/apply
 *
 * Photos (photo gallery plan v1 phase 1, v3): Immich addresses are the cluster setting `immich_url`;
 * the API key is a per-unit secret, never returned. Everything but the status needs a caller.
 *   GET  /api/immich                          configured, key_set, key_hint, url_in_use, server_version, last_error
 *   POST /api/immich/key?key=|clear=1[&target=self|all]   set/forget the key (all: every member, signed)
 *   POST /api/immich/test                     every address: reachable, ms, version, key accepted
 *   GET  /api/immich/people | person.jpg?id= | asset.jpg?id=   pickers for the web UI (through the agent)
 *   GET|POST /api/immich/collections          shared subject collections c1..c8 + exclusions
 *   GET  /api/immich/collection?slot=         photos in a collection now; POST /api/immich/selftest?slot=&n=
 *
 * Art collections (art gallery plan; details in [io.github.bogdanr.polyorama.agent.gallery.ArtHttp]):
 *   GET  /api/art | /api/art/<id>             collections + offline cache | one collection file (export)
 *   POST /api/art/check | install[?url=]      validate | save (every wall), from the body or a shared link
 *   POST /api/art/preview?seq= | preview/end?id=   the editor's unsaved collection, live on every wall | back to the saved one
 *   POST /api/art/<id>/delete | offline       remove everywhere | fetch every work for offline use
 *   GET  /api/art/img/<key> | search?source=met|commons&q= | resolve?url=
 *
 * Pairing and auth (plan web-ui v2 W12):
 *   POST /api/pair/start?name=                the wall shows a 4-digit code for 60 s
 *   POST /api/pair/finish?code=|pin=&name=[&scope=remote]   -> {"token":"pol_…"} (shown once; send as `Authorization: Bearer`)
 *                                             scope=remote: a phone (controls only, no cluster/settings/admin)
 *   POST /api/auth/login?pin=                 -> {"session":"ses_…"} for the web UI (12 h, memory only)
 *   GET  /api/auth                            pin_set + tokens (id, name, created, scope) — needs a caller
 *   POST /api/auth/pin?pin=                   set (4–8 digits) or clear (empty) the PIN; drops web sessions
 *   POST /api/auth/revoke?id=                 forget a token
 *
 * Any other GET outside /api/ is a static file from the APK's `assets/web/` (the web UI, W4).
 */
class ApiServer(private val svc: AgentService, private val port: Int) : Thread("agent-http") {
    companion object {
        /** 2: cluster (settings, proxy, members, signed peers). */
        const val API_VERSION = 2
        /** The names a wall answers to ([LocalName]): the home's and one per projector number. */
        private val LOCAL_NAME = Regex("polyorama(-\\d+)?\\.local")
        /**
         * Cross-origin POSTs a page served by another wall may make straight to this one: the clip
         * upload, and a hand-alignment drag (each relayed step crossed the Wi-Fi twice, 0.1-0.65 s on
         * p11 against 20-30 ms direct, owner 2026-11-28: "the latency is too big").
         */
        private val CORS_PATHS = setOf("/api/video/upload", "/api/room/preview")
        /** Answer to `/api/guard` and the old `guard` setting (standby plan v3 1.2). */
        const val GUARD_GONE = "the guard is always on: the launcher (agent) alone owns the lamp; its state is in GET /api/status"
        private const val PING_S = 15L
        private const val PROXY_PREFIX = "/api/u/"
        /** Seconds an idle kept-alive connection waits for the next request (the browser is told so). */
        private const val KEEP_ALIVE_S = 4
        private const val KEEP_ALIVE_MAX = 5_000
        /** JSON answers this big or more go gzip-compressed to clients that accept it. */
        private const val GZIP_MIN = 2048
        /** How long the room clip list waits for a member before leaving it out. */
        private const val ROOM_WAIT_MS = 2500
    }

    @Volatile private var server: ServerSocket? = null
    private val moodHttp by lazy { io.github.bogdanr.polyorama.agent.mood.MoodHttp(svc) }
    private val artHttp by lazy { io.github.bogdanr.polyorama.agent.gallery.ArtHttp(svc) }
    private val windowsHttp by lazy { io.github.bogdanr.polyorama.agent.windows.WindowsHttp(svc) }
    private val mcp by lazy { io.github.bogdanr.polyorama.agent.mood.McpServer(svc) }

    private class Reply(
        val status: String,
        val body: ByteArray,
        val type: String = "application/json",
        val stream: (OutputStream.() -> Unit)? = null,
        /** Extra headers; a Cache-Control here replaces the default `no-store`. */
        val headers: List<Pair<String, String>> = emptyList(),
    ) {
        constructor(status: String, body: String, type: String = "application/json") : this(status, body.toByteArray(), type)
    }

    override fun run() {
        val ss = try {
            ServerSocket(port)
        } catch (e: IOException) {
            AgentLog.add("http: cannot bind :$port: ${e.message}")
            return
        }
        server = ss
        AgentLog.add("http: listening on :$port (api v$API_VERSION)")
        while (!ss.isClosed) {
            val client = try { ss.accept() } catch (e: IOException) { break }
            thread(name = "agent-req", isDaemon = true) { handle(client) }
        }
    }

    fun close() { server?.close() }

    /**
     * One connection: requests one after the other while the client keeps it open (HTTP/1.1
     * keep-alive). Every request used to open a new TCP connection, a round trip each over a slow
     * Wi-Fi link before a byte of the answer (owner: 'more than 10 s to show me Clips in this room').
     * A streamed answer (events, a clip, a camera) ends the connection, as does any error.
     */
    private fun handle(client: Socket): Unit = client.use { c ->
        try {
            c.tcpNoDelay = true
            val input = java.io.BufferedInputStream(c.getInputStream())
            val out = java.io.BufferedOutputStream(c.getOutputStream(), 64 * 1024)
            var n = 0
            while (serveOne(c, input, out, n == 0) && ++n < KEEP_ALIVE_MAX) { /* next request */ }
        } catch (e: Exception) {
            if (e !is java.net.SocketException) AgentLog.add("http: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Answers one request on [c]; true when the connection stays open for the next one. */
    private fun serveOne(c: Socket, input: java.io.InputStream, out: java.io.OutputStream, first: Boolean): Boolean {
        // The first request comes at once; between two of them the browser may wait (keep-alive).
        c.soTimeout = if (first) 5000 else KEEP_ALIVE_S * 1000 + 1000
        val remote = c.inetAddress?.hostAddress ?: ""
        var keep = true
        var gzipOk = false
        val reply = try {
            // A clip upload streams to disk instead of into memory (Http.Request.Sink).
            val r = try {
                Request.read(input, remote, Request.Sink { path, _, headers, args ->
                    // A clip over Wi-Fi can pause for seconds (a phone's radio, a busy link): the
                    // 5 s that ends an idle connection would cut it off half-way.
                    uploadTarget(remote, path, headers, args)?.also { c.soTimeout = 60_000 }
                })
            } catch (e: IOException) {
                // No (whole) request came within the timeout: close without a word. A browser opens
                // spare connections ahead of need; the 500 "Read timed out" this used to write into
                // an idle one sat there until the browser sent its next request down it and took that
                // for the answer: the page itself came up as that JSON error (owner, 2026-11-16).
                return false
            } ?: return false
            if (r.header("connection")?.contains("close", ignoreCase = true) == true) keep = false
            gzipOk = r.header("accept-encoding")?.contains("gzip", ignoreCase = true) == true
            val t0 = System.nanoTime()
            (if (r.method == "OPTIONS") preflight(r) else withCors(r, route(r))).also {
                if (!r.path.startsWith("/api/perf")) Perf.add("http", "${r.method} ${r.path}", (System.nanoTime() - t0) / 1e6,
                    mapOf("status" to it.status.substringBefore(' ')))
            }
        } catch (e: Request.Bad) {
            keep = false // the body may still be on the wire
            Reply(e.status, Json.of("error" to e.message))
        } catch (e: Throwable) {
            keep = false
            Reply("500 Internal Server Error", Json.of("error" to "${e.javaClass.simpleName}: ${e.message}"))
        }
        if (reply.stream != null) keep = false
        // A JSON answer of some size goes compressed to a client that takes gzip (web load plan WL1:
        // settings 64 KB, actions 45 KB, cluster state 67 KB went as plain text over a 2.4 GHz link).
        val body = if (gzipOk && reply.stream == null && reply.body.size >= GZIP_MIN && reply.headers.none { it.first == "Content-Encoding" } &&
            (reply.type.startsWith("application/json") || reply.type.startsWith("text/plain"))) gzip(reply.body) else null
        val binary = reply.type.startsWith("image/") || reply.type.startsWith("application/octet-stream") || reply.type.startsWith("application/zip") ||
            reply.type.startsWith("multipart/") || reply.type.startsWith("audio/") || reply.type.startsWith("video/") || reply.type.contains("charset")
        val head = StringBuilder("HTTP/1.1 ${reply.status}\r\nContent-Type: ${reply.type}${if (binary) "" else "; charset=utf-8"}\r\n")
        if (reply.stream == null) head.append("Content-Length: ${(body ?: reply.body).size}\r\n")
        if (body != null) head.append("Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n")
        for ((k, v) in reply.headers) head.append(k).append(": ").append(v).append("\r\n")
        if (reply.headers.none { it.first == "Cache-Control" }) head.append("Cache-Control: no-store\r\n")
        // The browser drops an idle connection before this side does, so it never sends into a closed one.
        head.append(if (keep) "Connection: keep-alive\r\nKeep-Alive: timeout=$KEEP_ALIVE_S\r\n\r\n" else "Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray())
        if (reply.stream != null) {
            out.flush()
            c.soTimeout = 0
            // Unbuffered, as before: a stream writes as it goes (events, camera frames) and may not flush.
            reply.stream.invoke(c.getOutputStream())
        } else {
            out.write(body ?: reply.body)
        }
        out.flush()
        return keep
    }

    /**
     * The web page uploads a clip straight to the projector it is for, not through the wall that
     * served the page (that relay crossed the Wi-Fi twice, one leg after the other: owner 'upload is
     * suspiciously slow'). That is a cross-origin POST, allowed for [CORS_PATHS] only and only
     * from a page served by a member of this home. Null: no CORS for this request.
     */
    private fun corsOrigin(r: Request): String? {
        if (r.path !in CORS_PATHS) return null
        val origin = r.header("origin") ?: return null
        val host = try { java.net.URI(origin).host } catch (e: Exception) { null } ?: return null
        val st = svc.store
        val ours = st.members().map { if (it.unitId == st.unitId) svc.ipv4() ?: it.addr else st.addrOf(it.unitId) ?: it.addr }
            .map { it.substringBefore(':') }
        // A page opened by name (http://polyorama.local/, [LocalName]) is served by a wall as well.
        return origin.takeIf { host in ours || LOCAL_NAME.matches(host.lowercase()) }
    }

    private fun preflight(r: Request): Reply {
        val origin = corsOrigin(r) ?: return err("403 Forbidden", "no cross-origin calls here")
        return Reply("204 No Content", ByteArray(0), "text/plain", headers = listOf(
            "Access-Control-Allow-Origin" to origin, "Access-Control-Allow-Methods" to "POST",
            "Access-Control-Allow-Headers" to "Authorization, Content-Type", "Access-Control-Max-Age" to "600", "Vary" to "Origin"))
    }

    private fun withCors(r: Request, reply: Reply): Reply {
        val origin = corsOrigin(r) ?: return reply
        return Reply(reply.status, reply.body, reply.type, reply.stream, reply.headers + listOf("Access-Control-Allow-Origin" to origin, "Vary" to "Origin"))
    }

    private fun gzip(b: ByteArray): ByteArray {
        val bo = java.io.ByteArrayOutputStream(b.size / 4 + 64)
        object : java.util.zip.GZIPOutputStream(bo, 8192) { init { def.setLevel(5) } }.use { it.write(b) }
        return bo.toByteArray()
    }

    /** A GET answer with an ETag: the same answer again is a 304 without a body. */
    private fun tagged(r: Request, body: String): Reply {
        val bytes = body.toByteArray()
        val d = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val tag = "\"" + d.take(8).joinToString("") { "%02x".format(it) } + "\""
        val headers = listOf("ETag" to tag, "Cache-Control" to "no-cache")
        if (r.header("if-none-match")?.split(',')?.any { it.trim() == tag } == true) return Reply("304 Not Modified", ByteArray(0), headers = headers)
        return Reply("200 OK", bytes, headers = headers)
    }

    private fun ok(body: String) = Reply("200 OK", body)
    private fun ok(vararg pairs: Pair<String, Any?>) = Reply("200 OK", Json.of(*pairs))
    private fun bad(msg: String) = Reply("400 Bad Request", Json.of("error" to msg))
    private fun err(status: String, msg: String) = Reply(status, Json.of("error" to msg))

    /**
     * Where a streamed request body should go, decided before a single byte is read: only the clip
     * upload takes one, and only from a caller who could POST at all (a token, a session, local or
     * an open unit). Returning null leaves the body to the normal 16 KB in-memory path, which then
     * answers 401/413 as usual.
     */
    private fun uploadTarget(remote: String, path: String, headers: Map<String, String>,
                             args: Map<String, String>): java.io.File? {
        if (SetupHotspot.guest(remote)) return null
        if (path == "/api/dev/restore") {
            // The one-time data restore after the move to the release key (plan updates-v1).
            if (!io.github.bogdanr.polyorama.agent.update.Restore.allowed(svc)) return null
            val who = try { svc.security.caller(Request("POST", path, headers, args, remote)) } catch (e: Exception) { null }
            return if (who == null) null else io.github.bogdanr.polyorama.agent.update.Restore.target(svc)
        }
        // The web page sends every member call through the relay (`/api/u/<unit>/…`), this wall included.
        val self = path == "/api/video/upload" || path == "$PROXY_PREFIX${svc.store.unitId}/api/video/upload"
        val relayed = !self && path.startsWith(PROXY_PREFIX) && path.endsWith("/api/video/upload") &&
            svc.store.isMember(path.removePrefix(PROXY_PREFIX).substringBefore('/'))
        if (!self && !relayed) return null
        val caller = try {
            svc.security.caller(Request("POST", path, headers, args, remote))
        } catch (e: Exception) {
            null
        }
        if (caller == null) return null
        // Cached copies of other projectors' clips give way to an upload (room video library).
        val len = headers.entries.firstOrNull { it.key.equals("content-length", true) }?.value?.toLongOrNull() ?: 0L
        // A relayed one only waits here until the member has pulled it ([relayUpload]).
        if (len > 0) io.github.bogdanr.polyorama.agent.video.VideoCache.reclaim(svc, len, playlistToo = self)
        return VideoLibrary.newUpload(svc)
    }

    private val openPosts = setOf("/api/pair/start", "/api/pair/finish", "/api/auth/login")

    /** Only signed members may call these (and the legacy claim: an old `peers` IP). */
    private val peerOnly = setOf("/api/instrument/live", "/api/instrument/sync", "/api/cluster/sync", "/api/cluster/leave", "/api/cluster/rekey/apply", "/api/cluster/digest", "/api/journey/sync", "/api/games/pong/board", "/api/audio/play")

    /**
     * What a phone token may read and change (phone-remote plan v2, S1.6; settings-ia plan v1, P1).
     * The lists live in the shared core ([io.github.bogdanr.polyorama.core.api.PhonePolicy]) so the
     * phone app and the web UI hide exactly what this refuses.
     */
    private fun phoneMay(scope: String?, method: String, path: String) =
        io.github.bogdanr.polyorama.core.api.PhonePolicy.may(scope, method, path)

    private fun route(r: Request): Reply {
        // A phone on the projector's own setup hotspot: the Wi-Fi page and nothing else.
        if (SetupHotspot.guest(r.remote)) return SetupHotspot.answer(r.method, r.path, r.args, r.header("host").orEmpty()) {
            svc.assets.open("setup/index.html").bufferedReader().use { it.readText() }
        }.let { a -> Reply(a.status, a.body.toByteArray(), a.type, headers = if (a.to != null) listOf("Location" to a.to) else emptyList()) }
        // A change to any projector's clips (here or relayed) makes the room list ask again.
        if (r.method == "POST" && "/api/video" in r.path) roomVideo = null
        val caller0 = svc.security.caller(r)
        if (r.method == "POST" && r.path !in openPosts && caller0 == null) {
            return err("401 Unauthorized", "pair (POST /api/pair/start) or log in with the PIN first")
        }
        // A phone token drives the walls; it may not change the room, the cluster or the admin
        // surface (S1.6). A `manage` phone also changes settings and runs the narrow group actions
        // (settings-ia plan v1, P1) — still never the cluster, tokens, pairing or the admin surface.
        val scope = svc.security.tokenScope(r)
        // The developer's calls (a root shell among them) are open on a development build only. On a released one they
        // take a full token, which needs the code on the wall; a home without a PIN trusts its network, not this far.
        if (!Sys.devBuild(svc) && io.github.bogdanr.polyorama.core.api.PhonePolicy.inner(r.path).startsWith("/api/dev/") &&
            !svc.security.isLocal(r) && scope != io.github.bogdanr.polyorama.core.api.Credentials.SCOPE_FULL) {
            return err("403 Forbidden", "developer calls need a full token on a released build (POST /api/pair/start, then finish with the code on the wall)")
        }
        if (!phoneMay(scope, r.method, r.path)) {
            return err("403 Forbidden", "this token is a phone remote; ${r.path} is not a phone control")
        }
        // The group actions are narrowed further: a phone may switch the walls on or off, identify
        // them, open the menu or start a scene — not run an arbitrary action from the catalogue.
        if (io.github.bogdanr.polyorama.core.api.PhonePolicy.inner(r.path) == "/api/actions/run" && // relayed too
            !io.github.bogdanr.polyorama.core.api.PhonePolicy.mayRun(scope, r.args["id"].orEmpty())
        ) {
            return err("403 Forbidden", "this phone may not run '${r.args["id"].orEmpty()}'; " +
                "allowed: ${io.github.bogdanr.polyorama.core.api.PhonePolicy.MANAGE_ACTIONS.sorted().joinToString(", ")}")
        }
        if (r.method == "POST" && io.github.bogdanr.polyorama.core.api.PhonePolicy.inner(r.path) == "/api/rooms" && // relayed too
            !io.github.bogdanr.polyorama.core.api.PhonePolicy.mayRooms(scope, r.args["op"].orEmpty())
        ) return err("403 Forbidden", "a phone may only give a projector its number (op=wall)")
        // A call another wall relays for a user: log it as that user.
        val hop = r.header(Security.HOP)
        val caller = if (hop != null && caller0?.startsWith("peer:") == true) "$hop via ${caller0.removePrefix("peer:")}" else caller0
        val p = r.path
        if(p.startsWith("/api/instrument") && caller0==null)return err("401 Unauthorized","pair or log in first")
        if (p.startsWith(PROXY_PREFIX)) return proxy(r, caller0)
        if (p in peerOnly && caller0?.startsWith("peer:") != true) return err("403 Forbidden", "cluster members only")
        val q = r.args
        val m = r.method
        // A command from a person or HA (not a member's sync) holds the lamp's auto-off (lamp plan 2026-10-18).
        // Repeats an open web screen sends by itself (`X-Polyorama-Background: 1`) don't: a forgotten
        // tab must not keep the lamp on (lamp failsafes v1).
        // Nor does another home's projector asking by itself to be joined: it asked every 24 s and the lamp never went off (2026-12-24).
        val byItself = r.header("X-Polyorama-Background") == "1" || (p == "/api/pair/finish" && q["auto"] == "1")
        if (m == "POST" && caller0?.startsWith("peer:") != true && !byItself) svc.lamp.touch("api $p")
        return when {
            m == "GET" && p == "/api/info" -> ok(info())
            m == "GET" && p == "/api/hardening" -> ok(*Hardening.json(svc).pairs.toTypedArray())
            m == "POST" && p == "/api/hardening" -> {
                q["keep"]?.let { k -> Hardening.setKeep(svc, k.split(',').map { it.trim() }.filter { it.isNotEmpty() }) }
                Thread({ Hardening.run(svc) }, "hardening-api").start()
                ok("keep" to Hardening.keep(svc).toList(), "applying" to true)
            }
            m == "GET" && p == "/api/brand" -> ok("boot_anim" to io.github.bogdanr.polyorama.agent.brand.BootAnim.state,
                "power_on_logo" to io.github.bogdanr.polyorama.agent.brand.BootLogo.state)
            m == "GET" && p == "/api/audio" -> ok("route" to AudioRoute.current(), "forced_speaker" to AudioRoute.forcedSpeaker,
                "synth" to synthJson(), "low_latency" to io.github.bogdanr.polyorama.agent.audio.LowLatencyAudio.json(),
                "priority" to io.github.bogdanr.polyorama.agent.audio.AudioPriority.json())
            p == "/api/instrument/tests" && m == "GET" -> Reply("200 OK", svc.instrumentPreviews.json())
            p == "/api/instrument/tests" && m == "POST" -> {
                try {
                    val hub=svc.instrument; val session=hub.session
                    val selected=session.patterns[hub.timeline.pattern]
                    svc.instrumentPreviews.render(session.copy(patterns=session.patterns.toMutableList().also { it[0]=selected }).encode())
                    ok("ok" to true)
                }
                catch (e: Exception) { bad(e.message ?: "could not render previews") }
            }
            p == "/api/instrument/test.wav" && m == "GET" -> {
                val file = svc.instrumentPreviews.file(q["id"].orEmpty())
                if (file == null) err("404 Not Found", "no such preview")
                else Reply("200 OK", file.readBytes(), "audio/wav")
            }
            p == "/api/instrument/preview/capabilities" && m == "GET" -> ok("preview_version" to 2)
            p == "/api/instrument/preview" -> svc.instrument.handlePreview(m,q).let { Reply("${it.code} ${reason(it.code)}",it.body) }
            p == "/api/instrument" && q["action"] !in listOf("sync","live") -> svc.instrument.handlePreview(m,q).let { Reply("${it.code} ${reason(it.code)}",it.body) }
            p == "/api/instrument" || p == "/api/instrument/sync" || p == "/api/instrument/live" -> svc.instrument.handle(m,
                if (p.endsWith("/sync")) q + ("action" to "sync") else if(p.endsWith("/live")) q + ("action" to "live") else q,
                caller0?.takeIf { it.startsWith("peer:") }?.removePrefix("peer:")).let { Reply("${it.code} ${reason(it.code)}", it.body) }
            // The room speakers (room sound plan): setup, speaker tests, effects.
            p.startsWith("/api/audio/") -> svc.roomAudio.handle(m, p, q, caller ?: "anon").let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body + if (o.body.endsWith("\n")) "" else "\n")
            }
            // The Muse S headband (Muse plan v1): readings, raw recordings, a live stream for the web.
            p == "/api/muse" || p.startsWith("/api/muse/") -> muse(m, p, q, caller)
            // A game controller, live (Controller Live plan, CL1): buttons, sticks, motion, battery.
            p == "/api/gamepad" || p.startsWith("/api/gamepad/") ->
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else svc.pads.handle(m, p).let { o -> Reply("${o.code} ${reason(o.code)}", o.body) }
            // The projector's volume (volume plan v1): 0-100, read live (the remote's keys move it too).
            p == "/api/volume" -> io.github.bogdanr.polyorama.agent.audio.Volume.handle(svc, m, q, caller ?: "anon").let { (code, body) ->
                Reply("$code ${reason(code)}", body)
            }
            // MIDI devices (SMC-PAD plan PD0): state, log, profiles; inject only from a dev build ([Sys.devBuild]) or a member.
            p == "/api/tutorial" || p.startsWith("/api/tutorial/") -> svc.tutorial.handle(m, p, q).let { o -> Reply("${o.code} ${reason(o.code)}", o.body) }
            p.startsWith("/api/midi/") -> svc.midi.handle(m, p, q, r.body,
                Sys.devBuild(svc) || caller0?.startsWith("peer:") == true).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            // Bluetooth devices (Bluetooth devices plan v1): scan, pair, test, forget.
            p == "/api/bluetooth" || p.startsWith("/api/bluetooth/") -> svc.bluetooth.handle(m, p, q, caller ?: "anon").let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            m == "POST" && p == "/api/audio" -> {
                val now = AudioRoute.route(q["route"].orEmpty())
                if (now == null) bad("route must be speaker or headphone")
                else ok("route" to now)
            }
            m == "GET" && (p == "/api/status" || (p == "/" && !Assets.has(svc, "index.html"))) -> ok(status())
            // Connections (owner 2026-12-03): every projector's devices as one list, each service's state.
            p == "/api/connections" || p.startsWith("/api/connections/") -> svc.connections.handle(m, p, q, caller).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            // Connecting the home's OpenRouter account: the pages a browser passes through ([assistant.AiConnect]).
            m == "GET" && p.startsWith(io.github.bogdanr.polyorama.core.assistant.AiLogin.PATH) -> svc.aiConnect.page(p, q).let { o ->
                Reply(if (o.code == 302) "302 Found" else "${o.code} ${reason(o.code)}", o.html.toByteArray(), "text/html; charset=utf-8",
                    headers = listOf("Referrer-Policy" to "no-referrer") + listOfNotNull(o.to?.let { "Location" to it }))
            }
            // The room's assistant (plan studio-inputs v1, A): a chat goes out with the room's key.
            p == "/api/assistant" || p.startsWith("/api/assistant/") -> svc.assistant.handle(m, p, q, r.body, caller).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type, o.stream, o.headers)
            }
            m == "GET" && p == "/api/clock" -> {
                val mono = System.nanoTime()
                val show = svc.clock.showNs(mono)
                ok("synced" to svc.clock.status(mono).synced, "mono_to_show_ns" to (show?.minus(mono) ?: 0L), "has_time" to (show != null))
            }
            m == "GET" && p == "/api/events" -> events(q["scope"] == "cluster", Events.typesOf(q["skip"]).orEmpty(), Events.typesOf(q["only"]))
            m == "GET" && p == "/api/settings" -> tagged(r, Json.write(svc.settings.json()) + "\n")
            m == "POST" && p == "/api/settings" -> {
                q["wall"]?.toIntOrNull()?.let { svc.room.setWall(svc.store.unitId, it) }
                val o = svc.settings.set(q.filterKeys { it != "wall" }, caller!!)
                when {
                    o.error == null -> ok(Json.write(svc.settings.json()) + "\n")
                    o.gone -> Reply("410 Gone", Json.of("error" to o.error, "changed" to o.changed))
                    o.conflict -> Reply("409 Conflict", Json.of("error" to o.error, "changed" to o.changed))
                    else -> Reply("400 Bad Request", Json.of("error" to o.error, "changed" to o.changed))
                }
            }
            m == "POST" && p == "/api/keystone/correct" -> {
                val why = svc.settings.correctKeystone(caller!!)
                if (why == null) ok(Json.write(svc.settings.json()) + "\n") else err("409 Conflict", why)
            }
            m == "POST" && p == "/api/keystone/off" -> {
                val why = svc.settings.keystoneOff(caller!!)
                if (why == null) ok(Json.write(svc.settings.projector()) + "\n") else err("409 Conflict", why)
            }
            m == "GET" && p == "/api/projector" -> ok(Json.write(svc.settings.projector()) + "\n")
            // HY450: the camera keystone's tilt reference (GET shows it; POST zeroes it to the pose now, undo=1 puts the old one back).
            m == "GET" && p == "/api/projector/tilt" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.FactoryKeystone.tiltJson(svc)) + "\n")
            m == "POST" && p == "/api/projector/tilt" -> {
                val why = io.github.bogdanr.polyorama.agent.camkey.FactoryKeystone.zeroTilt(svc, q["undo"] == "1")
                if (why == null) ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.FactoryKeystone.tiltJson(svc)) + "\n") else err("409 Conflict", why)
            }
            m == "POST" && p == "/api/focus" -> {
                val dir = q["dir"]
                if (dir != "up" && dir != "down") return bad("dir=up|down")
                // Auto focus moves the lens itself: a press meanwhile would only confuse its readings.
                if (io.github.bogdanr.polyorama.agent.camkey.FocusRun.running) return err("409 Conflict", "auto focus is running")
                val why = svc.settings.focus(dir == "up", q["held"] == "1", q["coarse"] == "1")
                when (why) {
                    null -> ok("position" to FocusMotor.position())
                    FocusMotor.END -> ok("position" to FocusMotor.position(), "end" to true)
                    else -> err("409 Conflict", why)
                }
            }
            m == "GET" && p == "/api/room" -> ok(Json.write(svc.room.json()) + "\n")
            m == "GET" && p == "/api/room/sensor" -> ok(Json.write(svc.room.sensorJson()) + "\n")
            m == "GET" && p == "/api/room/measured" -> ok(Json.write(svc.room.measuredJson()) + "\n")
            m == "POST" && p == "/api/room/measure" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.measureForPlan(svc, caller ?: "web")) + "\n")
            m == "GET" && p == "/api/room/history" -> ok(Json.write(svc.room.historyJson()) + "\n")
            // A dragged corner, shown on its projector only, unsaved (POST /api/room op=corner saves it).
            m == "POST" && p == "/api/room/preview" -> {
                val unit = q["unit"].orEmpty()
                if (unit.isNotEmpty() && unit != svc.store.unitId) return postToUnit(unit, "/api/room/preview", q)
                q["c"]?.let { c ->
                    // All four corners (TL, TR, BR, BL), as op=corners takes them; index = the one in hand.
                    val v = c.split(',').mapNotNull { it.trim().toDoubleOrNull() }
                    if (v.size != 8 || v.any { !it.isFinite() }) return bad("c: 8 numbers (TL, TR, BR, BL)")
                    val why = svc.room.preview((0 until 4).map { io.github.bogdanr.polyorama.core.room.Pt(v[2 * it], v[2 * it + 1]) }, q["index"]?.toIntOrNull()?.takeIf { it in 0..3 } ?: -1)
                    return if (why == null) ok("{}\n") else bad(why)
                }
                val at = io.github.bogdanr.polyorama.core.room.Pt(q["x"]?.toDoubleOrNull() ?: return bad("x, y"), q["y"]?.toDoubleOrNull() ?: return bad("x, y"))
                val why = svc.room.preview(q["index"]?.toIntOrNull() ?: -1, at)
                if (why == null) ok("{}\n") else bad(why)
            }
            m == "POST" && p == "/api/room" -> {
                val rid = q["room_id"] ?: q["room"]?.takeIf { it in svc.room.rooms() } ?: svc.room.myRoom()
                val lead = svc.room.units(rid).sorted().firstOrNull()
                if (lead != null && lead != svc.store.unitId) return postToUnit(lead, "/api/room", q)
                val e = svc.room.edit(q["op"].orEmpty(), q, q["rev"]?.toLongOrNull(), caller!!, q["room_id"] ?: q["room"]?.takeIf { it in svc.room.rooms() } ?: svc.room.myRoom())
                when {
                    e.error == null -> ok(Json.write(svc.room.json()) + "\n")
                    e.conflict -> Reply("409 Conflict", Json.write(Json.obj("error" to e.error, "code" to e.code) + svc.room.json()) + "\n")
                    else -> Reply("400 Bad Request", Json.write(Json.obj("error" to e.error, "code" to e.code)))
                }
            }
            // The 3D plan (one-app plan P2): the Planner's document, shared by every editor.
            m == "GET" && p == "/api/room/plan" -> {
                val room = q["room"] ?: svc.room.myRoom()
                val plan = svc.room.plan(room)
                if (plan == null) err("404 Not Found", "no plan for this room yet")
                else ok(Json.write(svc.room.planJson(plan, room)) + "\n")
            }
            // Saves it (rev = the plan revision the editor started from, absent = overwrite) and,
            // stage=1 saves linked detailed work without changing projection. Legacy apply=1
            // retains its original explicit-apply behavior for older API clients.
            m == "POST" && p == "/api/room/plan" -> {
                val room = q["room"] ?: svc.room.myRoom()
                when (val r = svc.room.savePlan(q["doc"], q["rev"]?.toLongOrNull(), caller!!, room)) {
                    is RoomPlan.Save.Bad -> bad(r.error)
                    is RoomPlan.Save.Conflict -> Reply("409 Conflict", Json.write(Json.obj("error" to "the plan changed meanwhile (rev ${r.current.rev})") + svc.room.planJson(r.current, room)) + "\n")
                    is RoomPlan.Save.Ok -> {
                        val applied = if (q["apply"] == "1" || q["apply"] == "true") {
                            val e = svc.room.edit("planner", q, q["room_rev"]?.toLongOrNull(), caller, room)
                            if (e.error != null) return Reply(if (e.conflict) "409 Conflict" else "400 Bad Request",
                                Json.write(Json.obj("error" to e.error, "saved" to true, "rev" to r.next.rev)) + "\n")
                            true
                        } else false
                        ok(Json.write(Json.obj("ok" to true, "rev" to r.next.rev, "applied" to applied, "room" to svc.room.json())) + "\n")
                    }
                }
            }
            m == "POST" && p == "/api/room/setup" -> {
                svc.room.setup(q["on"] != "0", q["unit"], align = q["align"] == "1", room = q["room"] ?: svc.room.myRoom())
                ok("setup" to svc.room.setupFocus(q["room"] ?: svc.room.myRoom()))
            }
            p == "/api/rooms" -> rooms(m, q, caller)
            p.startsWith("/api/kinect") -> kinect(r, m, p, q, caller)
            p == "/api/adult" || p.startsWith("/api/adult/") -> adult(r, m, p, q, caller0)
            p == "/api/music" || p.startsWith("/api/music/") -> music(m, p, q, caller, r)
            p == "/api/favourites" -> favourites(m, q, caller)
            p == "/api/video" || p.startsWith("/api/video/") -> video(r, m, p, q, caller)
            p == "/api/games/pong" -> pong(m, q)
            p == "/api/games/pong/board" -> pongBoard(m, q)
            p == "/api/games/fight" -> fight(m, q)
            p == "/api/games/duck" -> duck(m, q)
            p == "/api/games/hoops" -> hoops(m, q)
            p == "/api/games/paint" -> paint(m, q)
            // A saved painting, for the other walls' gallery (PaintGallery) and the web UI.
            p.startsWith("/api/games/paint/paintings") -> paintings(m, p, q)
            m == "GET" && p.startsWith("/api/games/paint/art/") ->
                svc.paint.gallery.picture(p.removePrefix("/api/games/paint/art/"))?.let { Reply("200 OK", it.readBytes(), "image/png") }
                    ?: err("404 Not Found", "no such painting")
            // The entity (plan entity-v1): status open; key, talk and stop need a caller (like Immich).
            m == "GET" && p == "/api/entity" -> ok(Json.write(svc.entity.statusJson()) + "\n")
            m == "GET" && p == "/api/entity/models" -> io.github.bogdanr.polyorama.agent.entity.EntityModels.handle(m, p).let { (c, b) -> Reply("$c ${reason(c)}", b) }
            p.startsWith("/api/entity/") && caller == null -> err("401 Unauthorized", "log in with the PIN first")
            p.startsWith("/api/entity/models/") -> io.github.bogdanr.polyorama.agent.entity.EntityModels.handle(m, p).let { (c, b) -> Reply("$c ${reason(c)}", b) }
            m == "POST" && p == "/api/entity/key" -> {
                val e = svc.entity
                when {
                    q["clear"] == "1" -> { e.key.clear(); io.github.bogdanr.polyorama.agent.AgentLog.add("entity: fono key cleared by $caller"); ok("ok" to true, "key_set" to false) }
                    e.key.set(q["key"].orEmpty()) -> { io.github.bogdanr.polyorama.agent.AgentLog.add("entity: fono key set (${e.key.hint}) by $caller"); ok("ok" to true, "key_set" to true, "key_hint" to e.key.hint) }
                    else -> err("400 Bad Request", "key=<the fono key> or clear=1")
                }
            }
            m == "POST" && p == "/api/entity/talk" -> ok("started" to svc.entity.start(q["text"]?.takeIf { it.isNotBlank() }, caller ?: "api",
                q["avatar"]?.let { io.github.bogdanr.polyorama.core.entity.EntityAvatar.of(it) }))
            m == "POST" && p == "/api/entity/stop" -> { svc.entity.stop(); ok("ok" to true) }
            p == "/api/immich" || p.startsWith("/api/immich/") -> svc.immich.handle(m, p, q, caller)!!.let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type)
            }
            p == "/api/journey" || p.startsWith("/api/journey/") -> svc.journey.handle(m, p, q, caller, r.body)!!.let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type)
            }
            // Învățăm (plan learn-v1): the children's profiles and progress, the wall's sessions.
            p == "/api/learn" || p.startsWith("/api/learn/") -> svc.learn.handle(m, p, q, caller)!!.let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type)
            }
            // Sport (plan sport-v1): who trains, what they did, the wall's session.
            p == "/api/sport/preview" -> {
                if (!Sys.devBuild(svc)) return err("404 Not Found", "dev builds only")
                Reply("200 OK", io.github.bogdanr.polyorama.agent.sport.SportView.preview(io.github.bogdanr.polyorama.agent.launcher.L10n.wrap(svc), q["screen"] ?: "today"), "image/png")
            }
            p == "/api/sport" || p.startsWith("/api/sport/") -> svc.sport.handle(m, p, q, caller)!!.let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type)
            }
            // Automatic updates (plan updates-v1).
            p == "/api/update" || p.startsWith("/api/update/") -> svc.updater.handle(m, p).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            // Usage statistics: what is told, and forgetting it.
            p == "/api/stats" || p.startsWith("/api/stats/") -> svc.stats.handle(m, p).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            // Archaeology packs (plan archeology v1).
            p == "/api/archeology" || p.startsWith("/api/archeology/") -> svc.arch.handle(m, p, q).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            // The Jungle's plant packs (plan flora-jungle v4, J13).
            p == "/api/flora" || p.startsWith("/api/flora/") -> svc.flora.handle(m, p).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            // A cue for every wall (plan snow-globe v1, SG8): what the pad and the Kinect do, from a script or the lab.
            // kind = shake | sleigh | star | firework | sparkle; value = strength or azimuth (thousandths of a turn).
            m == "POST" && p == "/api/snowglobe/cue" -> {
                val cue = io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.Cue.of(q["kind"].orEmpty())
                if (cue == null) Reply("400 Bad Request", Json.of("error" to "kind: shake, sleigh, star, firework or sparkle"))
                else if (svc.cluster.view().state.scene != "snowglobe") Reply("409 Conflict", Json.of("error" to "the snow globe is not running"))
                else Reply("200 OK", Json.of("ok" to io.github.bogdanr.polyorama.agent.scene.SnowGlobeInput.cue(cue, q["value"]?.toIntOrNull()?.coerceIn(0, 1000) ?: 0)))
            }
            // The time machine (plan time-machine v2). do = heard (as if the children had spoken) | light (the prowler runs).
            m == "POST" && p == "/api/timemachine/cue" -> {
                val cue = io.github.bogdanr.polyorama.core.timemachine.TimeMachine.Cue.entries.firstOrNull { it.name.lowercase() == q["do"] }
                if (cue == null) Reply("400 Bad Request", Json.of("error" to "do: heard or light"))
                else Reply("200 OK", Json.of("ok" to io.github.bogdanr.polyorama.agent.scene.TimeMachineInput.cue(cue)))
            }
            m == "GET" && p == "/api/timemachine" -> Reply("200 OK", io.github.bogdanr.polyorama.agent.scene.TimeMachineInput.json())
            // The Snow Globe's pictures (plan snow-globe v1, SG4).
            p == "/api/snowglobe" || p.startsWith("/api/snowglobe/") -> svc.snowglobe.handle(m, p).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body)
            }
            // Ferestre (plan camera-windows v1): cameras, windows, Home Assistant's camera over everything.
            p == "/api/windows" || p.startsWith("/api/windows/") -> windowsHttp.handle(m, p, q, caller).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type)
            }
            // Art collections (art gallery plan).
            p == "/api/art" || p.startsWith("/api/art/") -> artHttp.handle(m, p, q, r.body).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type)
            }
            // Mood packs, the Studio and agents (content packs v5).
            p == "/api/moods" || p.startsWith("/api/moods/") -> moodHttp.handle(m, p, q, r.body, r.header("content-type")).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type, o.stream)
            }
            p == "/mcp" -> mcp.handle(m, r.body, r.header("accept")).let { o ->
                Reply("${o.code} ${reason(o.code)}", o.body, o.type, o.stream)
            }
            m == "GET" && p == "/api/cluster/members" -> ok(Json.write(membersObj()) + "\n")
            m == "GET" && p == "/api/cluster/state" -> ok(Json.write(clusterState()) + "\n")
            m == "GET" && p == "/api/cluster/digest" -> ok("cluster_id" to svc.store.identity.clusterId, "digest" to svc.store.doc.digest())
            m == "POST" && p == "/api/cluster/sync" -> {
                val entries = io.github.bogdanr.polyorama.core.cluster.ConfigDoc.decodeEntries(String(r.body, Charsets.UTF_8))
                svc.store.merge(entries, caller0!!.removePrefix("peer:"))
                if (q["full"] == "1") Reply("200 OK", svc.store.doc.encode(), "text/plain") else ok("ok" to true, "digest" to svc.store.doc.digest())
            }
            m == "GET" && p == "/api/cluster/claim" -> {
                // Pre-cluster peers converging (C2.5): only to an IP this unit itself still lists.
                if (!svc.store.legacyTrusted(r.remote) && caller0?.startsWith("peer:") != true) err("403 Forbidden", "not a listed peer")
                else Reply("200 OK", svc.store.bundle(), "text/plain")
            }
            m == "POST" && p == "/api/cluster/accept" -> {
                if (caller0 == "open" && svc.security.creds.pinSet) return err("401 Unauthorized", "pair first")
                val (e, res) = svc.store.accept(String(r.body, Charsets.UTF_8), caller!!)
                if (e != null) Reply("409 Conflict", Json.of("ok" to false, "error" to e))
                else ok("ok" to true, "member" to svc.store.member(svc.store.unitId)?.encode(), "overwritten" to res!!.overwritten)
            }
            m == "POST" && p == "/api/cluster/join" -> joinUnit(q)
            m == "POST" && p == "/api/cluster/remove" -> {
                val u = q["unit"].orEmpty()
                val o = svc.store.remove(u)
                Reply(if (o["ok"] == true) "200 OK" else "404 Not Found", Json.write(o))
            }
            m == "POST" && p == "/api/cluster/leave" -> { svc.store.leave("asked by $caller", block = true); ok("ok" to true, "cluster_id" to svc.store.identity.clusterId) }
            m == "POST" && p == "/api/cluster/rekey" -> ok("result" to svc.store.rekey())
            m == "POST" && p == "/api/cluster/rekey/apply" -> {
                val s = String(r.body, Charsets.UTF_8).trim().removePrefix("secret ").trim()
                if (svc.store.applyRekey(s, caller0!!)) ok("ok" to true) else bad("secret <64 hex>")
            }
            m == "POST" && p == "/api/power" -> power(r, q["state"])
            m == "GET" && p == "/api/lamp" -> ok(Json.write(svc.lamp.json()))
            // Every lamp on/off with its reason, kept across reboots (JSON lines, newest last).
            m == "GET" && p == "/api/lamp/log" -> Reply("200 OK", LampLog.dump(svc, q["last"]?.toIntOrNull() ?: 200), "text/plain")
            // A video plays on another wall of the room (VideoRoom): dark | hold | wake, cluster members only.
            m == "POST" && p == "/api/lamp/video" -> {
                if (!svc.security.isPeer(r)) return err("403 Forbidden", "cluster members only")
                val what = io.github.bogdanr.polyorama.core.lamp.VideoDark.Step.of(q["do"]) ?: return bad("do=dark|hold|wake")
                // for=lesson: a child's lesson on that wall (learn/LessonRoom), the same dark as a video's
                ok("ok" to true, "result" to svc.lamp.videoDark(what, q["from"]?.toIntOrNull() ?: -1, if (q["for"] == "lesson") "lesson" else "video"))
            }
            // Power or a waking key on another wall of the room (Lamp.tellRoom): off | on | wake, cluster members only.
            m == "POST" && p == "/api/lamp/room" -> {
                if (!svc.security.isPeer(r)) return err("403 Forbidden", "cluster members only")
                val w = io.github.bogdanr.polyorama.core.lamp.RoomPower.Word.of(q["do"]) ?: return bad("do=off|on|wake")
                ok("ok" to true, "result" to svc.lamp.roomWord(w, q["from"]?.toIntOrNull() ?: -1))
            }
            // Standby plan v3 1.2: no guard modes. The guard always runs while the agent runs.
            p == "/api/guard" -> err("410 Gone", GUARD_GONE)
            m == "POST" && p == "/api/admin/remove" -> ok("result" to svc.power.removeAdmin())
            m == "GET" && p == "/api/crashes" -> ok(Json.write(CrashLog.json(svc)) + "\n")
            m == "GET" && p == "/api/log" -> Reply("200 OK", AgentLog.dump(), "text/plain")
            m == "GET" && p == "/api/keys" -> Reply("200 OK", KeyLog.dump(), "text/plain")
            // Snappy plan v1: timed events for the host bench (hy300-perf).
            m == "GET" && p == "/api/perf" -> ok(Perf.json(q["since"]?.toLongOrNull() ?: 0L) { svc.cluster.perfJson(this) })
            m == "POST" && p == "/api/perf" && q["action"] == "clear" -> { Perf.clear(); ok("ok" to true) }
            m == "POST" && p == "/api/perf" && q["action"] == "gpu" -> {
                io.github.bogdanr.polyorama.agent.scene.GpuTimer.on = q["on"] != "0"
                io.github.bogdanr.polyorama.agent.scene.GpuTimer.reset()
                ok("gpu" to io.github.bogdanr.polyorama.agent.scene.GpuTimer.on)
            }
            m == "POST" && p == "/api/perf" && q["action"] == "scale" -> {
                io.github.bogdanr.polyorama.agent.scene.SceneView.forceScale = q["k"]?.toDoubleOrNull()?.coerceIn(0.25, 1.5)
                ok("scale" to io.github.bogdanr.polyorama.agent.scene.SceneView.forceScale)
            }
            m == "POST" && p == "/api/perf" && q["action"] == "skip" -> {
                io.github.bogdanr.polyorama.agent.scene.GpuTimer.skip = q["p"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                q["fps"]?.toIntOrNull()?.let { io.github.bogdanr.polyorama.agent.scene.GpuTimer.forceFps = it.coerceIn(0, 60) }
                ok("skip" to io.github.bogdanr.polyorama.agent.scene.GpuTimer.skip.toList(), "fps" to io.github.bogdanr.polyorama.agent.scene.GpuTimer.forceFps)
            }
            m == "POST" && p == "/api/perf" && q["action"] == "awake" -> {
                io.github.bogdanr.polyorama.agent.scene.SceneView.benchAwake = q["on"] == "1"
                ok("awake" to io.github.bogdanr.polyorama.agent.scene.SceneView.benchAwake)
            }
            m == "POST" && p == "/api/perf" && q["action"] == "sample" ->
                Reply("200 OK", Perf.sample(q["thread"] ?: "GLThread", q["ms"]?.toLongOrNull() ?: 3000, q["every"]?.toLongOrNull() ?: 5, q["depth"]?.toIntOrNull() ?: 6, q["top"]?.toIntOrNull() ?: 25))
            m == "GET" && p == "/api/perf/gpu" -> ok(Json.write(Json.obj("on" to io.github.bogdanr.polyorama.agent.scene.GpuTimer.on,
                "sections" to io.github.bogdanr.polyorama.agent.scene.GpuTimer.json())) + "\n")
            m == "POST" && p == "/api/dev/perf/busy" -> {
                // Hold the main thread [ms] (the bench's "busy wall": does a late press double?).
                val ms = (q["ms"]?.toLongOrNull() ?: 200L).coerceIn(1L, 3000L)
                android.os.Handler(android.os.Looper.getMainLooper()).post { val end = android.os.SystemClock.uptimeMillis() + ms; while (android.os.SystemClock.uptimeMillis() < end) {} }
                ok("ok" to true, "ms" to ms)
            }
            m == "GET" && p == "/api/colour" -> ok("test" to ColourTestOverlay.showing?.id, "gain" to ColourMatch.json(svc))
            m == "POST" && p == "/api/colour" -> {
                val why = ColourMatch.set(svc, q["red"], q["green"], q["blue"])
                if (why != null) Reply(if (why.startsWith("colour:")) "400 Bad Request" else "409 Conflict", Json.of("error" to why, "gain" to ColourMatch.json(svc)))
                else ok("test" to ColourTestOverlay.showing?.id, "gain" to ColourMatch.json(svc))
            }
            m == "POST" && p == "/api/identify" -> {
                // The accent frame + number show over any app (own overlay); the launcher tag is only
                // the fallback where we may not draw over apps.
                ok("result" to if (svc.identifyHere()) "ok" else "launcher not in front")
            }
            m == "GET" && p == "/api/actions" -> ok(Json.write(svc.actions.catalogue()) + "\n")
            m == "POST" && p == "/api/actions/run" -> runAction(r, q["id"].orEmpty(), q["target"] ?: "self", caller!!)
            // Bring-up helpers for a wall with no adb (HY450, 2026-10-19). See Dev.kt.
            m == "GET" && p == "/api/dev/props" -> ok(Dev.props(q["keys"].orEmpty()))
            m == "POST" && p == "/api/dev/launch" -> ok(Dev.launch(svc, q["component"], q["action"], q["data"]))
            p == "/api/dev/synth-mute" && Sys.devBuild(svc) -> {
                if(m=="POST")Synth.muteOutputForDiagnostics(q["on"]=="1")
                ok("muted" to Synth.outputMutedForDiagnostics)
            }
            m == "POST" && p == "/api/dev/shell" -> ok(Dev.shell(q["cmd"].orEmpty(), q["timeout_s"]?.toLongOrNull() ?: 10))
            m == "POST" && p == "/api/dev/dark" -> ok("result" to svc.lamp.trialDark(q["level"]?.toIntOrNull() ?: 1))
            // A pretend phone on the network instead of one in a Wi-Fi Direct group (plan smartview-v1, fakephone.py).
            m == "POST" && p == "/api/dev/mirror" && Sys.devBuild(svc) -> { svc.mirror?.pretend(q["addr"].orEmpty(), q["port"]?.toIntOrNull() ?: 7236); ok("mirror" to svc.mirror?.json()) }
            m == "GET" && p == "/api/dev/grants" -> ok(Dev.grants(svc))
            m == "POST" && p == "/api/dev/grant" -> ok(Dev.grant(svc, q["what"].orEmpty()))
            // Adult lock plan v3: a forgotten 18+ PIN (owner; the next unlock sets a new one).
            m == "POST" && p == "/api/dev/adult/pin-reset" -> { svc.adult.resetPin(caller ?: "?"); ok("ok" to true) }
            m == "POST" && p == "/api/dev/home" -> ok("result" to HomeRole.repairNow(svc), "home" to HomeRole.resolved(svc))
            m == "POST" && p == "/api/dev/restore" -> io.github.bogdanr.polyorama.agent.update.Restore.apply(svc, r.upload).let { (code, body) ->
                Reply("$code ${reason(code)}", body)
            }
            m == "POST" && p == "/api/dev/install" -> ok(Dev.install(svc, q["url"].orEmpty(), q["timeout_s"]?.toLongOrNull() ?: 60))
            // Camera keystone / autofocus bring-up (HY450 camera, plan camera-keystone-focus CK6). See camkey/CamDev.kt.
            m == "GET" && p == "/api/dev/camera/info" -> Reply("200 OK", io.github.bogdanr.polyorama.agent.camkey.CamDev.info(), "text/plain")
            m == "POST" && p == "/api/dev/camera/run" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.CamDev.run(svc,
                q["patterns"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                (q["skip"]?.toIntOrNull() ?: 4).coerceIn(0, 60), (q["n"]?.toIntOrNull() ?: 2).coerceIn(1, 60),
                q["exposure"]?.toIntOrNull(), q["keep"] == "1")) + "\n")
            m == "POST" && p == "/api/dev/camera/measure" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.CamDev.measure(svc,
                (q["skip"]?.toIntOrNull() ?: 0).coerceIn(0, 30), (q["n"]?.toIntOrNull() ?: 1).coerceIn(1, 30), q["exposure"]?.toIntOrNull(), q["keep"] == "1")) + "\n")
            m == "POST" && p == "/api/dev/focus/sweep" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.FocusSweep.run(svc,
                q["pattern"] ?: "combined", q["dir"] == "up", (q["steps"]?.toIntOrNull() ?: 200).coerceIn(1, 3000),
                q["cycle"]?.toIntOrNull()?.coerceIn(1, 4), (q["exposure"]?.toIntOrNull() ?: 150).coerceIn(1, 2000), q["fast"]?.toIntOrNull()?.coerceIn(1, 4))) + "\n")
            m == "POST" && p == "/api/dev/room-light/camera" -> ok(Json.write(svc.roomLight.probeCamera()) + "\n")
            m == "POST" && p == "/api/dev/camera/kinect" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.KinectRun.run(svc, q["exposure"]?.toIntOrNull())) + "\n")
            // Auto align (web, phone app, projector menu): measure, level by the room's lines, largest level picture.
            m == "GET" && p == "/api/align/auto" -> ok(Json.write(Json.obj("available" to (io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.unavailable(svc) == null),
                "why_not" to io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.unavailable(svc), "running" to io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.running,
                "last" to io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.result(svc),
                "measures" to io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.measures(svc))) + "\n")
            m == "GET" && p == "/api/align/compare" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.compareJson(svc)) + "\n")
            m == "POST" && p == "/api/align/compare" -> ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.compare(svc, q["show"].orEmpty(), caller ?: "web")) + "\n")
            // Auto focus (HY450): sharpness measured by the projector camera after every motor step.
            m == "GET" && p == "/api/focus/auto" -> ok(Json.write(Json.obj("available" to (io.github.bogdanr.polyorama.agent.camkey.FocusRun.unavailable() == null),
                "why_not" to io.github.bogdanr.polyorama.agent.camkey.FocusRun.unavailable(), "running" to io.github.bogdanr.polyorama.agent.camkey.FocusRun.running,
                "progress" to io.github.bogdanr.polyorama.agent.camkey.FocusRun.progress,
                "last" to io.github.bogdanr.polyorama.agent.camkey.FocusRun.result(svc),
                // Lens moves nobody asked Polyorama for, and the steps since the last good focus (FocusGuard, focus-v2 FX7).
                "moved" to FocusGuard.moved(), "from_good" to FocusGuard.fromGood)) + "\n")
            m == "POST" && p == "/api/focus/auto" -> if (q["wait"] == "1") ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.FocusRun.run(svc, caller ?: "web")) + "\n")
                else io.github.bogdanr.polyorama.agent.camkey.FocusRun.start(svc, caller ?: "web")?.let { err("409 Conflict", it) } ?: ok("started" to true)
            m == "POST" && p == "/api/focus/auto/stop" -> ok("stopped" to io.github.bogdanr.polyorama.agent.camkey.FocusRun.stop())
            m == "POST" && p == "/api/align/auto" -> { svc.lamp.atWork(); ok(Json.write(io.github.bogdanr.polyorama.agent.camkey.AutoAlignRun.run(svc, q["apply"] != "0", caller ?: "web")) + "\n") }
            m == "GET" && p == "/api/dev/camera/frame" -> io.github.bogdanr.polyorama.agent.camkey.CamDev.frame(svc, q["name"].orEmpty())
                ?.let { Reply("200 OK", it, "image/x-portable-graymap") } ?: err("404 Not Found", "no such frame")
            // The built-in camera's live view (camera-aware CH6): colour, upright, automatic exposure; paused (409)
            // while auto align or focus measures. Like the Kinect's pictures: a logged-in caller, never during an adult scene.
            // The built-in camera: there or not, its NVR switch and stream (camera-aware CH6; Home Assistant reads it).
            m == "GET" && p == "/api/camera" -> ok(Json.write(Json.obj("present" to io.github.bogdanr.polyorama.agent.camkey.ProjectorCamera.present(),
                "nvr" to io.github.bogdanr.polyorama.agent.camkey.BuiltInNvr.json(svc), "measuring" to io.github.bogdanr.polyorama.agent.camkey.ProjectorCamera.measuring())) + "\n")
            m == "GET" && p == "/api/camera/frame.jpg" -> when {
                caller == null -> err("401 Unauthorized", "log in with the PIN first")
                svc.adultOrNull?.active() != null -> err("403 Forbidden", "adult_scene_running: camera endpoints are off while an adult scene runs")
                !io.github.bogdanr.polyorama.agent.camkey.ProjectorCamera.present() -> err("404 Not Found", "no projector camera")
                else -> {
                    val f = io.github.bogdanr.polyorama.agent.camkey.ProjectorCamera.liveJpeg(q["q"]?.toIntOrNull() ?: 70,
                        svc.room.pose?.upsideDown ?: (svc.settings.effective("mirror")?.contains("ceiling") == true))
                    val why = f.exceptionOrNull()?.message ?: "camera"
                    f.getOrNull()?.let { Reply("200 OK", it, "image/jpeg") }
                        ?: err(if (why.startsWith("busy")) "409 Conflict" else "503 Service Unavailable", why)
                }
            }
            m == "POST" && p == "/api/dev/camera/fps" -> { io.github.bogdanr.polyorama.agent.camkey.BuiltInStream.devFps = (q["n"]?.toIntOrNull() ?: 0).coerceIn(0, 30); ok("fps" to io.github.bogdanr.polyorama.agent.camkey.BuiltInStream.devFps) }
            m == "POST" && p == "/api/dev/camera/hide" -> { io.github.bogdanr.polyorama.agent.camkey.PatternOverlay.hide(); ok("ok" to true) }
            // What each cast told this wall and whether that means music or a video ([io.github.bogdanr.polyorama.agent.cast.SenseLog]).
            m == "GET" && p == "/api/dev/cast" && Sys.devBuild(svc) -> Reply("200 OK", svc.dial?.sense?.dump().orEmpty(), "text/plain")
            // The Universal Brain encoder's cost on this wall (plan muse-lab-v1 UB3, UB5b), dev builds only.
            m == "GET" && p == "/api/dev/brain/bench" && Sys.devBuild(svc) -> io.github.bogdanr.polyorama.agent.brain.BrainBench.run(svc,
                q["size"] ?: "tiny", q["prec"] ?: "int8", q["runs"]?.toIntOrNull() ?: 10, q["threads"]?.toIntOrNull() ?: 2)
                .let { (code, body) -> Reply("$code ${reason(code)}", body) }
            p == "/api/dev/brain/loop" && Sys.devBuild(svc) -> io.github.bogdanr.polyorama.agent.brain.BrainLoop.handle(svc, m, q)
                .let { (code, body) -> Reply("$code ${reason(code)}", body) }
            // The entity's stage (plan entity-v1, E1): a scripted demo, or drive it by hand.
            m == "GET" && p == "/api/dev/entity" -> ok(*io.github.bogdanr.polyorama.agent.entity.EntityStage.status().toList().toTypedArray())
            m == "POST" && p == "/api/dev/entity/demo" -> ok("started" to io.github.bogdanr.polyorama.agent.entity.EntityDemo.start(svc,
                    q["avatar"]?.let { io.github.bogdanr.polyorama.core.entity.EntityAvatar.of(it) } ?: svc.entity.avatar()),
                "overlay" to io.github.bogdanr.polyorama.agent.entity.EntityStage.can(svc))
            m == "POST" && p == "/api/dev/entity/state" -> {
                val st = io.github.bogdanr.polyorama.agent.entity.EntityStage
                when (q["s"]) {
                    "summon" -> st.summon(svc, q["avatar"]?.let { io.github.bogdanr.polyorama.core.entity.EntityAvatar.of(it) } ?: svc.entity.avatar()); "listen" -> st.listen(); "think" -> st.think(); "speak" -> st.speak()
                    "dismiss" -> io.github.bogdanr.polyorama.agent.entity.EntityDemo.stop()
                    else -> return err("400 Bad Request", "s=summon|listen|think|speak|dismiss")
                }
                q["heard"]?.let { st.heard(it) }; q["says"]?.let { st.says(it) }; q["tool"]?.let { st.tool(it) }
                ok("ok" to true)
            }
            m == "GET" && p == "/api/presets" -> ok(Json.write(svc.presets.json()) + "\n")
            m == "GET" && p == "/api/presets/book" -> Reply("200 OK", Presets.encode(svc.presets.book), "text/plain")
            m == "POST" && p == "/api/presets" -> setPresets(q["presets"])
            m == "POST" && p == "/api/presets/sync" -> {
                if (!svc.security.isPeer(r)) return err("403 Forbidden", "cluster members only")
                val b = Presets.decode(q["book"].orEmpty()) ?: return bad("book=<presets text>")
                ok("adopted" to svc.presets.offer(b, r.remote), "rev" to svc.presets.book.rev)
            }
            m == "POST" && p == "/api/presets/run" -> runPreset(r, q, caller!!)
            m == "GET" && p == "/api/cluster" -> ok(Json.write(cluster()) + "\n")
            m == "POST" && p == "/api/cluster" -> runAction(r, q["action"].orEmpty(), "all", caller!!)
            m == "GET" && p == "/api/launcher" -> ok(launcher())
            m == "POST" && p == "/api/launcher" -> setLauncher(q, caller!!)
            // App sync (plan app-sync v1): the wanted list, its state here, and our copies for the peers.
            m == "GET" && p == "/api/apps/sync" -> ok(Json.write(svc.appSync.json()) + "\n")
            m == "POST" && p == "/api/apps/sync" -> { svc.appSync.soon(q["now"] == "1"); ok("started" to true) }
            m == "POST" && p == "/api/apps/wanted" -> {
                val pkg = q["package"].orEmpty()
                if (!io.github.bogdanr.polyorama.core.apps.AppSync.packageOk(pkg)) return bad("package=<android package name>")
                val on = q["on"] != "0"
                val rooms = q["rooms"].orEmpty().split(',').filter { it.isNotBlank() && it != "*" }
                svc.appSync.setWanted(pkg, on, rooms, caller ?: "api")
                ok(Json.write(svc.appSync.json()) + "\n")
            }
            m == "GET" && p == "/api/apps/have" -> {
                if (!svc.security.isPeer(r)) return err("403 Forbidden", "cluster members only")
                val o = svc.appSync.have(q["package"].orEmpty()) ?: return err("404 Not Found", "not installed here")
                ok(Json.write(o) + "\n")
            }
            m == "GET" && p == "/api/apps/part" -> {
                if (!svc.security.isPeer(r)) return err("403 Forbidden", "cluster members only")
                val f = svc.appSync.parts(q["package"].orEmpty())[q["part"].orEmpty()] ?: return err("404 Not Found", "no such part")
                apkFile(f)
            }
            m == "GET" && p == "/api/apps" -> ok(Json.write(appsJson()) + "\n")
            m == "GET" && p == "/api/apps/icon" -> appIcon(q["package"].orEmpty())
            m == "POST" && p == "/api/apps/launch" -> appsLaunch(q, caller ?: "api")
            m == "POST" && p == "/api/apps/close" -> appsClose(q, caller ?: "api")
            m == "POST" && p == "/api/apps/move" -> appsMove(q, caller ?: "api")
            m == "GET" && p == "/api/media" -> mediaJson(q)
            m == "POST" && p == "/api/media" -> mediaAction(q, caller ?: "api")
            m == "GET" && p == "/api/catalog" -> ok(Json.write(catalogJson(q["lang"])) + "\n")
            m == "POST" && p == "/api/catalog/start" -> catalogStart(q, caller ?: "api")
            m == "POST" && p == "/api/catalog/stop" -> {
                svc.catalog.stop(caller ?: "api")
                ok("ok" to true, "running" to Catalog.AMBIENT)
            }
            m == "POST" && p == "/api/catalog/step" -> catalogStep(q, caller ?: "api")
            m == "GET" && p == "/api/remote/room" -> ok(Json.write(roomJson()) + "\n")
            m == "POST" && p == "/api/remote/key" -> remoteKey(q)
            // VMS-1: a phone asks to play the walls' instrument (VmsHost.join says what it gets).
            // A wall that does not run it (its lamp is off) asks the room's other walls, with `here=1`: they answer for themselves only.
            m == "POST" && p == "/api/vms/join" -> ok(*io.github.bogdanr.polyorama.agent.vms.VmsHost.join(ask = q["here"] != "1"))
            // VMS-1's songs (pad layout plan VP3): the list, a song's file, and what is done to them (VmsSongsHost).
            p == "/api/vms/songs" || p == "/api/vms/songs/file" ->
                io.github.bogdanr.polyorama.agent.vms.VmsSongsHost.handle(svc, m, p, q, r.body)!!.let { o -> Reply("${o.code} ${reason(o.code)}", o.body, o.type, headers = o.headers) }
            // The sampler's pads (plan sampler v1): what is on them, a take's file, and what is done to them (SamplerHost).
            p == "/api/sampler" || p == "/api/sampler/take" || p == "/api/sampler/kit" ->
                io.github.bogdanr.polyorama.agent.vms.SamplerHost.handle(svc, m, p, q, r.body).let { o -> Reply("${o.code} ${reason(o.code)}", o.body, o.type, headers = o.headers) }
            m == "POST" && p == "/api/remote/target" -> remoteTarget(q)
            m == "GET" && p == "/api/scene" -> ok(scene())
            m == "POST" && p == "/api/scene" -> setScene(q)
            m == "GET" && p == "/api/scene/frame" -> sceneFrame(q)
            // where each picture of this room looks (its Cabin.View), for drawing scenes that fit the room
            m == "GET" && p == "/api/scene/cabins" -> {
                val rs = svc.roomOrNull
                val rows = rs?.units()?.mapNotNull { u -> rs.placement(u, withMesh = false)?.cabin?.let { c ->
                    Json.obj("unit" to u, "yaw_deg" to Math.toDegrees(c.yaw), "dist" to c.dist, "across" to c.across, "rise" to c.rise, "pitch" to c.pitch,
                        "span" to rs.placement(u, withMesh = false)?.span) } }.orEmpty()
                ok(Json.write(Json.obj("cabins" to rows)) + "\n")
            }
            m == "GET" && p == "/api/scene/trial" -> ok(sceneTrial())
            m == "POST" && p == "/api/scene/trial" -> setSceneTrial(q)
            m == "GET" && p == "/api/light" -> ok(light())
            m == "POST" && p == "/api/light" -> setLight(q)
            m == "GET" && p == "/api/light/shape" -> ok(shapeTrial())
            m == "POST" && p == "/api/light/shape" -> setShapeTrial(r, q)
            m == "GET" && p == "/api/telemetry" -> {
                val s = svc.telemetry.snapshot ?: return err("503 Service Unavailable", "no sample yet")
                ok(Json.write(Telemetry.json(s)) + "\n")
            }
            m == "GET" && p == "/api/history" -> history(q["minutes"]?.toIntOrNull() ?: 1440)
            // Connection diagnostics (plan connection-diagnostics v1, 1.8, 3.6). Never fanned out.
            m == "GET" && p == "/api/net" -> ok(Json.write(svc.net.json()) + "\n")
            m == "GET" && p == "/api/net/incidents" -> ok(Json.write(svc.net.incidentsJson(q["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 50)) + "\n")
            m == "POST" && p == "/api/net/simulate" -> {
                val kind = q["kind"].orEmpty()
                val why = svc.net.simulate(kind, q["wall"]?.toIntOrNull(), q["seconds"]?.toIntOrNull() ?: 30)
                if (why != null) bad(why) else {
                    AgentLog.add("net: simulation $kind by $caller")
                    ok("ok" to true, "kind" to kind)
                }
            }
            // Hide the full card until the next incident (OK on the remote does this too); `local=1`
            // = this wall only, else every wall.
            m == "POST" && p == "/api/net/dismiss" -> {
                svc.net.dismiss(fanout = q["local"] != "1")
                ok("ok" to true)
            }
            m == "POST" && p == "/api/alarm" -> {
                val w = q["warn"]?.toIntOrNull()
                val c = q["crit"]?.toIntOrNull()
                if (w == null || c == null) return bad("warn=50..110&crit=50..110, warn < crit")
                // Cluster-wide now (plan C3.2); a per-wall value is `override.alarm_*` in /api/settings.
                val o = svc.settings.set(mapOf("alarm_warn_c" to w.toString(), "alarm_crit_c" to c.toString()), caller!!)
                if (o.error != null) bad(o.error) else ok("warn_c" to w, "crit_c" to c)
            }
            m == "POST" && p == "/api/pair/start" -> pairStart(q["name"].orEmpty())
            m == "POST" && p == "/api/pair/finish" -> pairFinish(q)
            m == "POST" && p == "/api/auth/login" -> login(q["pin"].orEmpty())
            m == "GET" && p == "/api/auth" -> {
                if (caller == null) err("401 Unauthorized", "log in first") else ok(authState(caller))
            }
            m == "POST" && p == "/api/auth/pin" -> {
                val pin = q["pin"].orEmpty()
                if (!svc.security.creds.setPin(pin)) bad("pin = 4..8 digits, or empty to remove it")
                else {
                    svc.security.save(pinChanged = true)
                    AgentLog.add("auth: PIN ${if (pin.isEmpty()) "removed" else "set"} by $caller")
                    ok("pin_set" to svc.security.creds.pinSet)
                }
            }
            // A token for the camera export (plan kinect-nvr-camera v4 1.4): an NVR can't always send
            // a bearer header, so it uses this as the HTTP Basic password or `?token=`. Revoking it
            // leaves Home Assistant's token alone. The secret is returned once, like pairing.
            m == "POST" && p == "/api/auth/token" -> {
                val name = q["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: "camera"
                val (secret, t) = svc.security.creds.issue(name, System.currentTimeMillis())
                svc.security.save()
                AgentLog.add("auth: token ${t.id} issued to '${t.name}' by $caller")
                ok("token" to secret, "id" to t.id, "name" to t.name)
            }
            m == "POST" && p == "/api/auth/revoke" -> {
                val id = q["id"].orEmpty()
                if (!svc.security.creds.revoke(id)) err("404 Not Found", "no token $id")
                else { svc.security.save(); AgentLog.add("auth: token $id revoked by $caller"); ok("revoked" to id) }
            }
            // The light shapes' GLSL (APK `assets/shapes/`), for the Studio's library: each opens as a mood.
            m == "GET" && p.startsWith("/shapes/") && p.endsWith(".glsl") -> {
                val id = p.removePrefix("/shapes/").removeSuffix(".glsl")
                val def = Masks.byId(id)?.takeIf { it.kind == MaskDef.Kind.SHADER } ?: return err("404 Not Found", "no light shape $id")
                try { Reply("200 OK", svc.assets.open(def.asset).use { it.readBytes() }, "text/plain; charset=utf-8", headers = listOf("Cache-Control" to "no-cache")) }
                catch (e: IOException) { err("404 Not Found", "no light shape $id") }
            }
            // The lamp's image masks, for the Light page's preview (the same file the wall draws).
            m == "GET" && p.startsWith("/masks/") && p.endsWith(".png") -> {
                val id = p.removePrefix("/masks/").removeSuffix(".png")
                val def = Masks.byId(id)?.takeIf { it.kind == MaskDef.Kind.IMAGE } ?: return err("404 Not Found", "no image mask $id")
                try { Reply("200 OK", svc.assets.open(def.asset).use { it.readBytes() }, "image/png", headers = listOf("Cache-Control" to "max-age=3600")) }
                catch (e: IOException) { err("404 Not Found", "no image mask $id") }
            }
            // The Planner and the Studio are pages of the web UI (one-app plan): old links land there.
            m == "GET" && (p == "/studio" || p == "/planner") ->
                Reply("302 Found", ByteArray(0), "text/plain", headers = listOf("Location" to if (p == "/planner") "/#/room/plan" else "/#/library/moods"))
            m == "GET" && p == "/instrument" -> Reply("302 Found", ByteArray(0), "text/plain", headers=listOf("Location" to "/instrument/index.html" + r.target.substringAfter('?', "").let { if(it.isEmpty()) "" else "?$it" }))
            m == "GET" && !p.startsWith("/api/") -> asset(r, if (p.endsWith("/")) p.removePrefix("/") + "index.html" else p.removePrefix("/"))
            else -> err("404 Not Found", "unknown: $m $p")
        }
    }

    /**
     * Rooms of the home (home + rooms v3): `GET /api/rooms` (id, name, projectors, online),
     * `POST /api/rooms?op=create|rename|delete|assign&name=&id=&unit=&room=`.
     */
    private fun rooms(m: String, q: Map<String, String>, caller: String?): Reply {
        if (m == "GET") {
            return ok("rooms" to svc.room.rooms().map { id ->
                val units = svc.room.units(id)
                Json.obj("id" to id, "name" to svc.room.roomName(id), "projectors" to units.size,
                    "online" to units.count { svc.store.online(it) }, "units" to units)
            }, "self_room" to svc.room.myRoom())
        }
        if (m != "POST") return err("405 Method Not Allowed", "GET or POST")
        val op = q["op"].orEmpty()
        val error = when (op) {
            "create" -> {
                val id = svc.room.createRoom(q["name"].orEmpty(), q["id"])
                if (id == null) "name: a room name" else {
                    AgentLog.add("rooms: created by $caller")
                    return ok("id" to id, "name" to svc.room.roomName(id))
                }
            }
            "rename" -> svc.room.renameRoom(q["id"].orEmpty(), q["name"].orEmpty())
            "delete" -> svc.room.deleteRoom(q["id"].orEmpty())
            "assign" -> svc.room.assign(q["unit"].orEmpty(), q["room"].orEmpty())
            "wall" -> {
                // setWall returns null on success; keep that as "no error". Only a non-numeric
                // wall is bad input (don't let a successful null collapse into the error via ?:).
                val n = q["wall"]?.toIntOrNull()
                if (n == null) "wall: a number 0..${io.github.bogdanr.polyorama.core.cluster.Walls.MAX}"
                else svc.room.setWall(q["unit"].orEmpty().ifEmpty { caller ?: svc.store.unitId }, n)
            }
            else -> "op: create|rename|delete|assign|wall"
        }
        return if (error == null) ok(Json.write(svc.room.json()) + "\n") else bad(error)
    }

    /**
     * Music visuals picker (plan kinect-instruments-v5 M1.3), shared with the wall's picker:
     * `GET /api/music` (visuals, moods, favourites, what plays), `GET /api/music/thumb?file=`,
     * `POST /api/music/play?file=&group=&change=` (every wall), `POST /api/music/fav?file=&on=0|1`.
     */
    private fun music(m: String, p: String, q: Map<String, String>, caller: String?, r: Request): Reply {
        val lib = MusicLibrary.load(svc)
        val favs = MusicLibrary.favs(svc)
        return when {
            m == "GET" && p == "/api/music" -> {
                val st = svc.cluster.view().state
                val running = st.overlay == Overlay.SCENE && Scenes.byId(st.scene) == Scenes.MUSIC
                val params = if (running) Scenes.MUSIC.normalize(st.params) else ScenePrefs(svc).params(Scenes.MUSIC)
                ok(
                    "running" to running,
                    "current" to lib.current(st, favs, svc.showMs()),
                    "group" to Scenes.MUSIC.option(params, "group"),
                    "change" to Scenes.MUSIC.option(params, "change"),
                    "groups" to MusicSync.GROUPS,
                    "changes" to Scenes.MUSIC.settings[Scenes.MUSIC.index("change")].options,
                    "visuals" to lib.visuals.map { v ->
                        Json.obj("file" to v.file, "title" to v.title, "mood" to v.mood, "fav" to (v.file in favs), "thumb" to (lib.thumb(v.file) != null))
                    },
                )
            }
            m == "GET" && p == "/api/music/thumb" -> {
                val f = lib.thumb(q["file"].orEmpty()) ?: return err("404 Not Found", "no thumbnail")
                Reply("200 OK", f.readBytes(), "image/jpeg", headers = listOf("Cache-Control" to "max-age=3600"))
            }
            // The preset folder as files (presets, catalog.tsv, thumbs/): `poly music-pull` / `music-push`
            // copy a pack between a computer and every wall; the same set must be on each one.
            m == "GET" && p == "/api/music/files" -> ok("files" to MusicLibrary.files(lib.dir).map { (rel, f) ->
                Json.obj("path" to rel, "size" to f.length(), "sha256" to java.security.MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }) })
            m == "GET" && p == "/api/music/file" -> {
                val f = MusicLibrary.fileAt(lib.dir, q["path"])?.takeIf { it.isFile } ?: return err("404 Not Found", "no such file")
                Reply("200 OK", f.readBytes(), if (f.name.endsWith(".jpg")) "image/jpeg" else "text/plain; charset=utf-8")
            }
            m == "POST" && p == "/api/music/file" -> {
                val f = MusicLibrary.fileAt(lib.dir, q["path"]) ?: return bad("path: <name>.milk, catalog.tsv or thumbs/<name>.jpg")
                if (q["delete"] == "1") { f.delete(); MusicLibrary.invalidate(); AgentLog.add("music: ${q["path"]} removed by $caller"); return ok("ok" to true) }
                if (r.body.isEmpty()) return bad("send the file as the body (application/octet-stream)")
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, ".${f.name}.part")
                tmp.writeBytes(r.body)
                if (!tmp.renameTo(f)) { tmp.delete(); return err("500 Internal Server Error", "could not write ${q["path"]}") }
                MusicLibrary.invalidate()
                AgentLog.add("music: ${q["path"]} (${r.body.size} B) by $caller")
                ok("ok" to true, "size" to r.body.size)
            }
            // A visual's mood (its group): this unit's catalogue, and every wall's with all=1.
            m == "POST" && p == "/api/music/mood" -> {
                val r2 = MusicLibrary.setMood(svc, q["file"].orEmpty(), q["mood"].orEmpty(), everywhere = q["all"] == "1")
                if (r2.error != null) bad(r2.error)
                else ok("ok" to true, "file" to q["file"], "mood" to q["mood"], "walls" to r2.walls)
            }
            m == "POST" && p == "/api/music/play" -> {
                val st = svc.cluster.view().state
                val group = q["group"] ?: MusicSync.ALL
                val file = q["file"] ?: lib.current(st, favs, svc.showMs()) ?: lib.groupFiles(group, favs).firstOrNull()
                    ?: return bad("no visuals on this unit")
                val e = MusicLibrary.play(svc, lib, file, group, q["change"])
                AgentLog.add("music: play $file ($group) by $caller${e?.let { ": $it" } ?: ""}")
                if (e == null) ok("ok" to true, "file" to file) else bad(e)
            }
            // The phone's Music tab: previous/next visual, on every wall, without the menu (S1.12).
            m == "POST" && p == "/api/music/step" -> {
                val d = when (q["dir"]) {
                    "next" -> 1
                    "prev", "previous" -> -1
                    else -> return bad("dir=next|prev")
                }
                val e = MusicLibrary.step(svc, lib, d)
                AgentLog.add("music: step $d by $caller${e?.let { ": $it" } ?: ""}")
                if (e == null) ok("ok" to true, "current" to lib.current(svc.cluster.view().state, favs, svc.showMs()))
                else bad(e)
            }
            m == "POST" && p == "/api/music/fav" -> {
                val file = q["file"].orEmpty()
                if (lib.visual(file) == null) return bad("no such visual: $file")
                val e = MusicLibrary.setFav(svc, file, q["on"] != "0", caller ?: "api")
                if (e == null) ok("ok" to true, "favs" to MusicLibrary.favs(svc).toList()) else bad(e)
            }
            else -> err("404 Not Found", "no such music endpoint: $m $p")
        }
    }

    // ---- Ambient video player (plan curtain-shadows v1, Part B0) --------------------------------

    /**
     * The `video` scene's library and playlist (the same player serves curtain shadows and any
     * ambient clip). `GET /api/video` (files, playlist, what plays, copies in flight), `GET /api/video/poster?name=&at=`
     * (a JPEG poster frame), `POST /api/video?action=trim&file=` (the file cut down to the part that plays; the other
     * projectors then `action=replace&file=&from=`), `GET /api/video/strip?name=` (the editor's filmstrip; 202 while it is made),
     * `POST /api/video?action=play|stop|select|add|solo|remove|move|edit|delete|rename|fetch|dismiss`,
     * `POST /api/video/edit?file=&crop/start/end/loop/look...` (the clip's edit, for every projector),
     * `POST /api/video/clip?index=|file=&scale=&px=&py=` (its place on this projector's wall),
     * `POST /api/video/upload?name=<file>.mp4` (the body is the clip, streamed to disk; through the relay
     * for another member it waits on the relaying wall, which that member pulls: `/api/video/pull`, `/api/video/staged`).
     */
    private fun video(r: Request, m: String, p: String, q: Map<String, String>, caller: String?): Reply {
        return when {
            m == "GET" && p == "/api/video" -> ok(videoJson())
            m == "GET" && p == "/api/video/room" -> videoRoom()
            m == "GET" && p == "/api/video/poster" -> {
                val name = q["name"].orEmpty()
                if (AdultLabels.videoHidden(name)) return err("404 Not Found", "no poster for $name")
                val at = q["at"]?.toDoubleOrNull() ?: 0.0
                if (VideoLibrary.file(svc, name) == null) {
                    // A clip that streams from another projector: that projector's poster.
                    val meta = io.github.bogdanr.polyorama.agent.video.VideoRemote.meta(svc, name) ?: return err("404 Not Found", "no poster for $name")
                    val addr = svc.store.addrOf(meta.unit) ?: return err("404 Not Found", "no poster for $name")
                    val res = io.github.bogdanr.polyorama.agent.launcher.Peers.request(addr, "GET",
                        "/api/video/poster?name=" + java.net.URLEncoder.encode(name, "UTF-8") + "&at=$at", 5000)
                    return if (res.ok) Reply("200 OK", res.body, "image/jpeg", headers = listOf("Cache-Control" to "max-age=3600"))
                    else err("404 Not Found", "no poster for $name")
                }
                val f = VideoLibrary.thumb(svc, name, at) ?: return err("404 Not Found", "no poster for $name")
                Reply("200 OK", f.readBytes(), "image/jpeg", headers = listOf("Cache-Control" to "max-age=3600"))
            }
            m == "GET" && p == "/api/video/strip" -> videoStrip(q["name"].orEmpty())
            m == "GET" && p == "/api/video/file" -> videoFile(r, q["name"].orEmpty())
            m == "POST" && p == "/api/video/upload" -> {
                val tmp = r.upload ?: return bad("send the clip as the request body (Content-Length required)")
                acceptClip(tmp, q, caller)
            }
            m == "GET" && p == "/api/video/staged" -> {
                if (!svc.security.isPeer(r)) return err("403 Forbidden", "cluster members only")
                val f = staged[q["id"].orEmpty()]?.takeIf { it.isFile } ?: return err("404 Not Found", "no such upload")
                sendFile(r, f)
            }
            m == "POST" && p == "/api/video/pull" -> {
                if (!svc.security.isPeer(r)) return err("403 Forbidden", "cluster members only")
                videoPull(q, caller)
            }
            m == "POST" && p == "/api/video" -> videoPost(q, caller)
            m == "POST" && p == "/api/video/clip" -> videoClip(q, caller)
            m == "POST" && p == "/api/video/edit" -> videoEdit(q, caller)
            else -> err("404 Not Found", "no such video endpoint: $m $p")
        }
    }

    /**
     * `GET /api/video/strip?name=`: the clip's filmstrip ([VideoLibrary.strip]), a JPEG; `202
     * {making, done, of}` while this projector (or the one the clip streams from) is making it.
     */
    private fun videoStrip(name: String): Reply {
        val none = err("404 Not Found", "no filmstrip for $name")
        if (AdultLabels.videoHidden(name)) return none
        if (VideoLibrary.file(svc, name) == null) {
            // A clip that streams from another projector: that projector's strip.
            val meta = io.github.bogdanr.polyorama.agent.video.VideoRemote.meta(svc, name) ?: return none
            val addr = svc.store.addrOf(meta.unit) ?: return none
            val res = Peers.request(addr, "GET", "/api/video/strip?name=" + java.net.URLEncoder.encode(name, "UTF-8"), 5000)
            return when {
                res.code == 202 -> Reply("202 Accepted", res.body, "application/json")
                res.ok -> Reply("200 OK", res.body, "image/jpeg", headers = listOf("Cache-Control" to "max-age=3600"))
                else -> none
            }
        }
        VideoLibrary.strip(svc, name)?.let { return Reply("200 OK", it.readBytes(), "image/jpeg", headers = listOf("Cache-Control" to "max-age=3600")) }
        val done = VideoLibrary.stripProgress(name) ?: return none
        return Reply("202 Accepted", Json.of("making" to true, "done" to done, "of" to VideoLibrary.STRIP_TILES))
    }

    /** A finished upload becomes a clip (an upload here, or one pulled from the wall it was sent through). */
    private fun acceptClip(tmp: java.io.File, q: Map<String, String>, caller: String?): Reply {
        val why = VideoLibrary.acceptUpload(svc, tmp, q["name"].orEmpty())
        // Adult lock plan v3: labelled 18+ as it arrives (only while unlocked).
        if (why == null && q["r18"] == "1") svc.adult.setLabel(AdultLabels.video(q["name"].orEmpty().trim()), true, caller ?: "?")
        // Its filmstrip is ready by the time someone opens it in the editor.
        if (why == null) VideoLibrary.strip(svc, q["name"].orEmpty().trim())
        return if (why != null) bad(why) else ok(videoJson())
    }

    /**
     * `POST /api/video/pull?from=<unit>&staged=<id>&name=&r18=` (members only): a clip uploaded through
     * member `from` for this wall ([relayUpload]); read from there, then taken like an upload.
     */
    private fun videoPull(q: Map<String, String>, caller: String?): Reply {
        VideoLibrary.nameProblem(q["name"].orEmpty().trim())?.let { return bad(it) }
        val from = q["from"].orEmpty()
        val addr = svc.store.addrOf(from) ?: return err("503 Service Unavailable", "no address for $from")
        val tmp = VideoLibrary.newUpload(svc)
        var whole = false
        try {
            val c = Peers.openStream(addr, "/api/video/staged?id=" + java.net.URLEncoder.encode(q["staged"].orEmpty(), "UTF-8"), 3000, 30_000)
                ?: return err("502 Bad Gateway", "the upload could not be read from $from")
            try {
                val total = c.contentLengthLong
                if (total > 0 && !io.github.bogdanr.polyorama.agent.video.VideoCache.reclaim(svc, total, playlistToo = true))
                    return err("507 Insufficient Storage", "not enough free space for ${total / 1048576} MB")
                c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 64 * 1024) } }
                if (total > 0 && tmp.length() != total) return err("502 Bad Gateway", "the upload stopped at ${tmp.length() / 1048576} of ${total / 1048576} MB")
                whole = true
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            return err("502 Bad Gateway", "the upload could not be read from $from: ${e.message}")
        } finally {
            if (!whole) tmp.delete()
        }
        return acceptClip(tmp, q, caller)
    }

    /**
     * One clip's bytes for the phone's "Play on this phone" (plan phone-ui v5 round 2): streamed from
     * disk, with `Range` (one `bytes=a-b` span) so the player can seek. An 18+ clip doesn't exist
     * while locked, like its poster.
     */
    private fun videoFile(r: Request, name: String): Reply {
        if (name.isEmpty() || '/' in name || '\\' in name || name.startsWith(".")) return bad("name: a clip's file name")
        if (AdultLabels.videoHidden(name)) return err("404 Not Found", "no clip $name")
        val f = VideoLibrary.file(svc, name)?.takeIf { it.isFile } ?: return err("404 Not Found", "no clip $name")
        return sendFile(r, f)
    }

    /** [f] as `video/mp4`, honouring one `Range` span. */
    /** An installed app's APK file for a peer (app sync): whole file, streamed. */
    private fun apkFile(f: java.io.File): Reply {
        val len = f.length()
        return Reply("200 OK", ByteArray(0), "application/octet-stream", headers = listOf("Content-Length" to len.toString()), stream = {
            f.inputStream().use { it.copyTo(this, 1 shl 16) }
            flush()
        })
    }

    private fun sendFile(r: Request, f: java.io.File): Reply {
        val size = f.length()
        val range = r.header("range")?.let { Regex("""bytes=(\d*)-(\d*)""").matchEntire(it.trim()) }
        var a = 0L; var b = size - 1
        if (range != null) {
            val (x, y) = range.destructured
            if (x.isEmpty() && y.isNotEmpty()) { a = maxOf(0L, size - y.toLong()) } // the last y bytes
            else { a = x.toLongOrNull() ?: 0L; b = y.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1) }
            if (a >= size || a > b) return Reply("416 Range Not Satisfiable", ByteArray(0), "video/mp4", headers = listOf("Content-Range" to "bytes */$size"))
        }
        val len = b - a + 1
        val headers = listOf("Content-Length" to len.toString(), "Accept-Ranges" to "bytes", "Cache-Control" to "max-age=3600") +
            (if (range != null) listOf("Content-Range" to "bytes $a-$b/$size") else emptyList())
        return Reply(if (range != null) "206 Partial Content" else "200 OK", ByteArray(0), "video/mp4", headers = headers, stream = {
            java.io.RandomAccessFile(f, "r").use { raf ->
                raf.seek(a)
                val buf = ByteArray(64 * 1024)
                var left = len
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n <= 0) break
                    write(buf, 0, n)
                    left -= n
                }
                if (left > 0) throw IOException("${f.name} ended $left bytes short")
            }
        })
    }

    /**
     * Real playlist indices of the clips this caller may see (adult lock plan v3): every clip while
     * unlocked, the non-18+ ones while locked. The web UI's indices (select, move, edit) are
     * positions in this list.
     */
    private fun videoVisible(book: io.github.bogdanr.polyorama.core.video.VideoBook): List<Int> =
        book.clips.indices.filter { !AdultLabels.videoHidden(book.clips[it].file) }

    /** The room's clip lists: when they were asked, and the walls part of the answer. */
    @Volatile private var roomVideo: Pair<Long, Json.Obj>? = null
    /** [VideoEdits.rev] the kept answer was built at: an edit to any clip since makes it stale. */
    @Volatile private var roomVideoRev = -1L
    private fun roomVideoKept() = roomVideo?.takeIf { roomVideoRev == VideoEdits.rev }
    private val roomVideoLock = Any()
    private val roomVideoRefreshing = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * `GET /api/video/room`: every projector's `GET /api/video` and storage in one answer
     * (`walls: {unit_id: {data, storage} | {error, storage}}`), asked of the members at once, here.
     * The page asked each projector twice through the relay, two Wi-Fi crossings per answer from
     * the browser (owner: 'more than 10 s to show me Clips in this room'). Storage comes from the
     * telemetry the member links already keep.
     *
     * An answer under 1.5 s old is given again; one under 30 s old is given at once with
     * `stale: true` while a fresh one is asked for (the page asks again a moment later). Any change
     * to clips drops it. A member that doesn't answer within [ROOM_WAIT_MS] is left out, so the page
     * asks that one by itself instead of every projector waiting for it.
     */
    private fun videoRoom(): Reply {
        roomVideoKept()?.let { (at, walls) ->
            val age = System.currentTimeMillis() - at
            if (age < 1500) return ok(Json.of("walls" to walls, "edits" to videoEditsJson(), "scene" to videoSceneJson()))
            if (age < 30_000) {
                if (roomVideoRefreshing.compareAndSet(false, true))
                    thread(name = "video-room", isDaemon = true) { try { askRoomVideo() } finally { roomVideoRefreshing.set(false) } }
                return ok(Json.of("walls" to walls, "edits" to videoEditsJson(), "scene" to videoSceneJson(), "stale" to true))
            }
        }
        return ok(Json.of("walls" to askRoomVideo(), "edits" to videoEditsJson(), "scene" to videoSceneJson()))
    }

    private fun askRoomVideo(): Json.Obj = synchronized(roomVideoLock) {
        roomVideoKept()?.let { (at, walls) -> if (System.currentTimeMillis() - at < 1500) return walls }
        val rev = VideoEdits.rev
        val st = svc.store
        val others = st.others().filter { st.online(it.unitId) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(maxOf(1, others.size))
        try {
            val asked = others.mapNotNull { mb ->
                val addr = st.addrOf(mb.unitId) ?: return@mapNotNull null
                mb.unitId to pool.submit<Peers.Resp> { Peers.request(addr, "GET", "/api/video", ROOM_WAIT_MS) }
            }
            fun storageOf(unit: String): Any? = svc.memberView.state(unit)["telemetry"]?.let {
                runCatching { org.json.JSONObject(it).optJSONObject("storage")?.toString()?.let { s -> Json.Raw(s) } }.getOrNull()
            }
            val walls = mutableListOf<Pair<String, Any?>>(
                st.unitId to Json.obj("data" to Json.Raw(videoJson()), "storage" to svc.telemetry.snapshot?.let { Telemetry.json(it)["storage"] }))
            val deadline = System.currentTimeMillis() + ROOM_WAIT_MS
            for ((unit, f) in asked) {
                val res = try { f.get(maxOf(1L, deadline - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: Exception) { null }
                // Not answering in time: left out, the page asks it by itself.
                if (res == null || res.code < 0) continue
                walls += unit to Json.obj(
                    (if (res.ok) listOf("data" to Json.Raw(res.text)) else listOf("error" to "HTTP ${res.code}")) + ("storage" to storageOf(unit)))
            }
            val obj = Json.obj(walls)
            roomVideoRev = rev
            roomVideo = System.currentTimeMillis() to obj
            obj
        } finally {
            pool.shutdownNow()
        }
    }

    private fun videoJson(): String {
        val st = svc.cluster.view().state
        val running = st.overlay == Overlay.SCENE && Scenes.byId(st.scene) == Scenes.VIDEO
        // As it plays: each clip's shared edit on this projector's placement.
        val book = VideoEdits.apply(VideoLibrary.readBook(svc))
        val durs = VideoLibrary.durations(svc)
        val vis = videoVisible(book)
        val now = book.playable { !AdultLabels.videoHidden(it.file) }
        val cur = now?.current()
        return Json.of(
            "running" to running,
            "index" to (now?.let { vis.indexOf(Math.floorMod(it.index, maxOf(1, book.size))) }?.takeIf { it >= 0 } ?: 0),
            "shuffle" to book.shuffle,
            "gap" to book.gapS,
            // This build shows each clip's shared edit (an older one keeps its own crop and look).
            "edits_v" to 1,
            "gl" to Json.obj(
                "frames" to VideoLibrary.glFrames,
                "decoded" to VideoLibrary.glDecoded,
                "new" to VideoLibrary.glNew,
                "error" to VideoLibrary.glError,
            ),
            "current" to (cur?.let { videoClipJson(it, durs[it.file] ?: VideoLibrary.duration(svc, it.file)) }),
            "clips" to vis.map { book.clips[it] }.map { videoClipJson(it, durs[it.file] ?: VideoLibrary.duration(svc, it.file)) },
            "copies" to VideoFetch.list().filter { !AdultLabels.videoHidden(it.file) }.map { j ->
                Json.obj("file" to j.file, "from" to j.from, "done" to j.done, "total" to j.total, "error" to j.error, "keep" to j.keep)
            },
            "files" to VideoLibrary.files(svc).filter { !AdultLabels.videoHidden(it) }.map { f ->
                val d = VideoLibrary.describe(svc, f)
                Json.obj(
                    "file" to f,
                    "r18" to AdultLabels.labelled(AdultLabels.video(f)),
                    "duration" to (d["duration"] as? Double ?: 0.0),
                    "width" to (d["width"] as? Int ?: 0),
                    "height" to (d["height"] as? Int ?: 0),
                    "bytes" to (d["bytes"] as? Long ?: 0L),
                    "thumb" to (d["thumb"] as? Boolean ?: false),
                    "cached" to (d["cached"] as? Boolean ?: false),
                )
            },
        )
    }

    /**
     * Every clip's shared edit, read from this projector's document at each call (never the kept
     * room answer: the editor reads back what it just saved). A list: any file name is a clip.
     */
    private fun videoEditsJson(): List<Json.Obj> = VideoEdits.all().entries
        .filter { !AdultLabels.videoHidden(it.key) }.sortedBy { it.key }
        .map { (file, s) -> Json.obj(listOf("file" to file, "ver" to s.ver) + editFields(s.edit)) }

    private fun editFields(e: ClipEdit): List<Pair<String, Any?>> = listOf(
        "start" to e.startS,
        "end" to e.endS,
        "loop" to e.loop.name.lowercase(),
        "audio" to e.audio,
        "title" to e.title,
        "crop" to Json.obj("x0" to e.crop.x0, "y0" to e.crop.y0, "x1" to e.crop.x1, "y1" to e.crop.y1),
        "look" to Json.obj(
            "desaturate" to e.look.desaturate, "contrast" to e.look.contrast,
            "brightness" to e.look.brightness, "gamma" to e.look.gamma,
            "tint" to e.look.tint, "threshold" to e.look.threshold,
            "invert" to e.look.invert, "vignette" to e.look.vignette, "fade" to e.look.fadeS,
        ),
    )

    /** What the Video scene adds to every clip on the walls (the editor's preview shows it too). */
    private fun videoSceneJson(): Json.Obj {
        val st = svc.cluster.view().state
        val running = st.overlay == Overlay.SCENE && Scenes.byId(st.scene) == Scenes.VIDEO
        val params = if (running) Scenes.VIDEO.normalize(st.params) else ScenePrefs(svc).params(Scenes.VIDEO)
        return Json.obj(listOf("look", "brightness", "vignette", "fade", "sound").map { it to Scenes.VIDEO.option(params, it) })
    }

    /**
     * `POST /api/video/edit?file=`: changes [ClipEdit] fields of a clip for every projector (the
     * room's document; any projector takes it, whether it has the file or not). `dur` is the
     * clip's length for a projector that doesn't know it.
     */
    private fun videoEdit(q: Map<String, String>, caller: String?): Reply {
        val file = q["file"].orEmpty()
        VideoLibrary.nameProblem(file)?.let { return bad(it) }
        if (AdultLabels.videoHidden(file)) return bad("no such clip: $file")
        val old = VideoEdits.of(file)?.edit
            ?: VideoLibrary.readBook(svc).clips.firstOrNull { it.file == file }?.edit()
            ?: ClipEdit.NONE
        val dur = VideoLibrary.duration(svc, file).takeIf { it > 0.0 } ?: q["dur"]?.toDoubleOrNull() ?: 0.0
        val e = (editFrom(q, old) ?: return bad("crop (x0 y0 x1 y1), start, end, loop, audio, title, preset or a look value")).clamped(dur)
        VideoEdits.put(file, e, caller)
        return ok(Json.of("ok" to true, "file" to file, "ver" to VideoEdits.of(file)?.ver, "edit" to Json.obj(editFields(e))))
    }

    private fun videoClipJson(c: VideoClip, durS: Double): Json.Obj {
        val (w, h) = VideoLibrary.size(svc, c.file)
        val local = VideoLibrary.file(svc, c.file) != null
        val remote = io.github.bogdanr.polyorama.agent.video.VideoRemote.meta(svc, c.file)
        return Json.obj(
            "file" to c.file,
            // Room video library: read from this projector's own file, its cache, or over Wi-Fi.
            "where" to (if (!local) "stream" else if (VideoLibrary.isCached(svc, c.file)) "cached" else "here"),
            "from" to (if (!local) remote?.unit else null),
            "no_room" to (!local && VideoFetch.noRoom(c.file)),
            "r18" to AdultLabels.labelled(AdultLabels.video(c.file)),
            "title" to c.title,
            "name" to c.name,
            "duration" to durS,
            "width" to w,
            "height" to h,
            "start" to c.startS,
            "end" to c.endS,
            "loop" to c.loop.name.lowercase(),
            "audio" to c.audio,
            "thumb" to (VideoLibrary.thumb(svc, c.file, c.startS) != null),
            "crop" to Json.obj("x0" to c.crop.x0, "y0" to c.crop.y0, "x1" to c.crop.x1, "y1" to c.crop.y1),
            "placement" to Json.obj(
                "scale" to c.placement.scale, "x" to c.placement.x,
                "y" to c.placement.y, "mirror" to c.placement.mirror,
            ),
            "look" to Json.obj(
                "desaturate" to c.look.desaturate, "contrast" to c.look.contrast,
                "brightness" to c.look.brightness, "gamma" to c.look.gamma,
                "tint" to c.look.tint, "threshold" to c.look.threshold,
                "invert" to c.look.invert, "vignette" to c.look.vignette, "fade" to c.look.fadeS,
            ),
        )
    }

    /**
     * Room video library: [file] isn't here but member `from` has it, so it plays from there over
     * Wi-Fi (and is cached here in the background while there is room). Null when it can play.
     */
    private fun streamable(file: String, q: Map<String, String>): Reply? {
        if (VideoLibrary.file(svc, file) != null) return null
        val from = q["from"] ?: return bad("no such clip: $file")
        VideoLibrary.nameProblem(file)?.let { return bad(it) }
        if (!svc.store.isMember(from) || from == svc.store.unitId) return bad("from: another projector of the home")
        val meta = io.github.bogdanr.polyorama.agent.video.VideoRemote.ask(from, file)
            ?: return err("409 Conflict", "$file is not on that projector (or it can't be reached)")
        io.github.bogdanr.polyorama.agent.video.VideoRemote.put(svc, meta)
        return null
    }

    private fun videoPost(q: Map<String, String>, caller: String?): Reply {
        val book0 = VideoLibrary.readBook(svc)
        val vis = videoVisible(book0)
        // A hidden clip doesn't exist for this caller (adult lock plan v3).
        q["file"]?.let { if (AdultLabels.videoHidden(it)) return bad("no such clip: $it") }
        val action = q["action"] ?: when {
            q["index"] != null -> "select"
            q["shuffle"] != null || q["gap"] != null -> "edit"
            else -> ""
        }
        return when (action) {
            "play", "start" -> {
                val params = ScenePrefs(svc).params(Scenes.VIDEO)
                val seed = q["seed"]?.toLongOrNull() ?: (java.util.Random().nextLong() and 0xFFFF_FFFFL)
                if (book0.clips.isNotEmpty() && vis.isEmpty()) return err("409 Conflict", "no_playable_clip")
                if (!svc.cluster.startScene(Scenes.VIDEO, params, seed)) return err("403 Forbidden", AdultGate.LOCKED)
                io.github.bogdanr.polyorama.agent.scene.ScenePreview.stop()
                AgentLog.add("video: play by $caller")
                ok(videoJson())
            }
            "stop" -> { svc.cluster.stopScene(); ok(videoJson()) }
            "select" -> {
                val i = q["index"]?.toIntOrNull() ?: return bad("index=number")
                if (vis.isEmpty()) return bad("no clips in the playlist")
                VideoLibrary.writeBook(svc, book0.select(vis[Math.floorMod(i, vis.size)]))
                ok(videoJson())
            }
            "add" -> {
                val file = q["file"].orEmpty()
                streamable(file, q)?.let { return it }
                val clip = VideoClip(file = file, title = q["title"].orEmpty()).clamped(VideoLibrary.duration(svc, file))
                VideoLibrary.writeBook(svc, book0.with(clip))
                if (VideoLibrary.file(svc, file) == null) VideoFetch.fill(svc, file)
                ok(videoJson())
            }
            "solo" -> {
                // Room video library: this projector plays this clip and nothing else, from now (owner:
                // 'stop the previous videos and start this new one immediately'). The clip keeps its
                // look and window if it was in the playlist; the wall switches on its next frame.
                val file = q["file"].orEmpty()
                streamable(file, q)?.let { return it }
                val clip = book0.clips.firstOrNull { it.file == file }
                    ?: VideoClip(file = file, title = q["title"].orEmpty()).clamped(VideoLibrary.duration(svc, file))
                VideoLibrary.writeBook(svc, book0.copy(clips = listOf(clip), index = 0))
                // Streamed clips that left the playlist are nothing to this projector any more.
                for (c in book0.clips) if (c.file != file && VideoLibrary.file(svc, c.file) == null && !VideoFetch.running(c.file))
                    io.github.bogdanr.polyorama.agent.video.VideoRemote.forget(svc, c.file)
                if (VideoLibrary.file(svc, file) == null) VideoFetch.fill(svc, file)
                AgentLog.add("video: plays only $file now (by $caller)")
                ok(videoJson())
            }
            "remove" -> {
                val file = q["file"].orEmpty()
                VideoLibrary.writeBook(svc, book0.without(file))
                // A streamed clip out of the playlist is nothing to this projector any more.
                if (VideoLibrary.file(svc, file) == null && !VideoFetch.running(file)) io.github.bogdanr.polyorama.agent.video.VideoRemote.forget(svc, file)
                ok(videoJson())
            }
            "delete" -> {
                // Off the unit, not just out of the playlist: the file, its posters and its entry.
                val why = VideoLibrary.delete(svc, q["file"].orEmpty())
                if (why == null) io.github.bogdanr.polyorama.agent.video.VideoRemote.forget(svc, q["file"].orEmpty())
                // The 18+ label is the room's: it stays while another projector still has the clip.
                if (why == null && q["everywhere"] == "1") {
                    svc.adult.forget(AdultLabels.video(q["file"].orEmpty()))
                    VideoEdits.forget(q["file"].orEmpty())
                }
                if (why != null) bad(why) else ok(videoJson())
            }
            "rename" -> {
                // Room video library: the same clip keeps the same name on every projector, so the
                // web UI renames it on each one that has it. The 18+ label follows the name.
                val file = q["file"].orEmpty()
                val to = q["to"].orEmpty().trim()
                // A cache fill carries on under the new name (refusing it left the clip under its
                // old name on that projector once the fill landed, p3 2026-11-17); a kept copy waits.
                if (to.isNotEmpty() && to != file) VideoFetch.renamed(file, to)
                if (VideoFetch.list().any { it.file == file && !it.finished }) return err("409 Conflict", "$file is still being copied")
                VideoLibrary.rename(svc, file, to)?.let { return bad(it) }
                // So does the clip's edit (the first projector renamed moves it for all).
                VideoEdits.moved(file, to)
                if (to != file && AdultLabels.labelled(AdultLabels.video(file))) {
                    svc.adult.setLabel(AdultLabels.video(to), true, caller ?: "?")
                    svc.adult.forget(AdultLabels.video(file))
                }
                ok(videoJson())
            }
            "trim" -> {
                // The file is cut down to the part that plays, here; the clip's in and out points
                // move with it, for every projector. The others then take the cut file from here
                // (action=replace). `start` / `end`: the part to keep (default: the clip's own).
                val file = q["file"].orEmpty()
                if (VideoFetch.list().any { it.file == file && !it.finished }) return err("409 Conflict", "$file is still being copied")
                val cur = VideoEdits.of(file)?.edit ?: book0.clips.firstOrNull { it.file == file }?.edit() ?: ClipEdit.NONE
                val keep = cur.copy(startS = q["start"]?.toDoubleOrNull() ?: cur.startS, endS = q["end"]?.toDoubleOrNull() ?: cur.endS)
                val (res, why) = io.github.bogdanr.polyorama.agent.video.VideoTrim.cut(svc, file, keep.startS, keep.endS)
                if (res == null) return bad(why ?: "the clip could not be cut")
                val edit = keep.afterCut(res.cutFromS, res.durationS)
                VideoEdits.put(file, edit, caller)
                // The playlist line too: a build without shared edits plays from it.
                VideoLibrary.readBook(svc).let { b -> if (b.clips.any { it.file == file }) VideoLibrary.writeBook(svc, b.copy(clips = b.clips.map { if (it.file == file) it.with(edit) else it })) }
                AgentLog.add("video: $file cut to its kept part by $caller (${res.freed / 1048576} MB freed)")
                ok(Json.of("ok" to true, "file" to file, "cut_from" to res.cutFromS, "duration" to res.durationS, "bytes" to res.bytes,
                    "freed" to res.freed, "ver" to VideoEdits.of(file)?.ver, "edit" to Json.obj(editFields(edit))))
            }
            "replace" -> {
                // The clip's file was cut on member `from`: this projector's copy is of the old
                // file. It goes; a copy of its own is fetched again, a cached one fills again while
                // the clip streams. The playlist is untouched.
                val file = q["file"].orEmpty()
                val from = q["from"].orEmpty()
                VideoLibrary.nameProblem(file)?.let { return bad(it) }
                if (!svc.store.isMember(from) || from == svc.store.unitId) return bad("from: another projector of the home")
                if (VideoFetch.running(file) || io.github.bogdanr.polyorama.agent.video.VideoTrim.running(file)) return err("409 Conflict", "$file is still being copied")
                val own = file in VideoLibrary.originals(svc)
                if (own && VideoFetch.list().count { !it.finished } >= 2) return err("409 Conflict", "two copies are already running on this projector")
                val meta = io.github.bogdanr.polyorama.agent.video.VideoRemote.ask(from, file)
                    ?: return err("409 Conflict", "$file is not on that projector (or it can't be reached)")
                val inBook = book0.clips.any { it.file == file }
                VideoLibrary.dropFile(svc, file)
                if (own || inBook) io.github.bogdanr.polyorama.agent.video.VideoRemote.put(svc, meta)
                else io.github.bogdanr.polyorama.agent.video.VideoRemote.forget(svc, file)
                if (own) VideoFetch.keep(svc, from, file, add = false)?.let { return bad(it) }
                else if (inBook) VideoFetch.fill(svc, file)
                VideoLibrary.touch()
                AgentLog.add("video: $file is read from $from again (it was cut there)")
                ok(videoJson())
            }
            "fetch", "keep" -> {
                // Keep a clip on this projector for good (copied from member `from`, or moved out of
                // the cache); add=1 also puts it in the playlist. Kept clips never give way.
                VideoFetch.keep(svc, q["from"].orEmpty(), q["file"].orEmpty(), q["add"] == "1")?.let { return bad(it) }
                ok(videoJson())
            }
            "dismiss" -> { VideoFetch.dismiss(q["file"].orEmpty()); ok(videoJson()) }
            "move" -> {
                val from = q["from"]?.toIntOrNull() ?: return bad("from=number")
                val to = q["to"]?.toIntOrNull() ?: return bad("to=number")
                if (vis.isEmpty()) return bad("no clips in the playlist")
                VideoLibrary.writeBook(svc, book0.moved(vis[Math.floorMod(from, vis.size)], vis[to.coerceIn(0, vis.size - 1)]))
                ok(videoJson())
            }
            "edit" -> {
                var b = book0
                q["shuffle"]?.let { b = b.copy(shuffle = it == "1" || it == "true") }
                q["gap"]?.toDoubleOrNull()?.let { b = b.copy(gapS = it.coerceIn(0.0, 30.0)) }
                VideoLibrary.writeBook(svc, b)
                ok(videoJson())
            }
            else -> bad("action=play|stop|select|add|solo|remove|delete|move|edit|rename|keep|dismiss|trim|replace")
        }
    }

    /**
     * `POST /api/video/clip?index=|file=`: where the clip sits on this projector's wall
     * (`scale`, `px`, `py`). The clip's own settings (crop, in/out, loop, look, sound) are the
     * room's ([VideoEdits], `POST /api/video/edit`): a page of an older build still sends them
     * here, and they are saved for every projector. `quiet=1` answers `{ok}` (a drag in progress).
     */
    private fun videoClip(q: Map<String, String>, caller: String?): Reply {
        val book = VideoLibrary.readBook(svc)
        val vis = videoVisible(book)
        if (vis.isEmpty()) return bad("no clips in the playlist")
        val idx = q["index"]?.toIntOrNull()
        val file = q["file"]
        val i = when {
            idx != null -> vis[Math.floorMod(idx, vis.size)]
            file != null -> book.clips.indexOfFirst { it.file == file }.takeIf { it in vis } ?: -1
            else -> book.index
        }
        if (i !in vis) return bad("no such clip")
        val old = book.clips[i]
        val shown = VideoEdits.apply(old).edit()
        val edit = editFrom(q, shown)?.clamped(VideoLibrary.duration(svc, old.file))
        val place = placementFrom(q, old.placement)
        if (edit != null && edit != shown) VideoEdits.put(old.file, edit, caller)
        // The line keeps the edit too: a build without shared edits plays from it.
        val c = old.with(edit ?: shown).copy(placement = place ?: old.placement)
        if (c != old) {
            val clips = book.clips.toMutableList()
            clips[i] = c
            VideoLibrary.writeBook(svc, book.copy(clips = clips))
        }
        if (q["quiet"] == "1") return ok(Json.of("ok" to true))
        AgentLog.add("video: clip ${c.file} ${if (edit != null) "edited" else "placed"} by $caller")
        return ok(videoJson())
    }

    /** The placement in [q] over [old]; null when [q] has none. */
    private fun placementFrom(q: Map<String, String>, old: Placement): Placement? {
        if (listOf("scale", "px", "py", "mirror").none { q[it] != null }) return null
        return Placement(
            q["scale"]?.toDoubleOrNull() ?: old.scale,
            q["px"]?.toDoubleOrNull() ?: old.x,
            q["py"]?.toDoubleOrNull() ?: old.y,
            q["mirror"]?.let { it == "1" || it == "true" } ?: old.mirror,
        ).clamped()
    }

    private val editKeys = listOf("reset_crop", "x0", "y0", "x1", "y1", "start", "end", "loop", "audio", "title", "preset",
        "desaturate", "contrast", "brightness", "gamma", "tint", "threshold", "invert", "vignette", "fade")

    /** The clip settings in [q] over [old] (not clamped); null when [q] has none. */
    private fun editFrom(q: Map<String, String>, old: ClipEdit): ClipEdit? {
        if (editKeys.none { q[it] != null }) return null
        var e = old
        // Crop (source-normalised). reset_crop returns to the full frame.
        if (q["reset_crop"] == "1") {
            e = e.copy(crop = Crop.FULL)
        } else if (listOf("x0", "y0", "x1", "y1").any { q[it] != null }) {
            e = e.copy(crop = Crop(
                q["x0"]?.toDoubleOrNull() ?: old.crop.x0,
                q["y0"]?.toDoubleOrNull() ?: old.crop.y0,
                q["x1"]?.toDoubleOrNull() ?: old.crop.x1,
                q["y1"]?.toDoubleOrNull() ?: old.crop.y1,
            ))
        }
        // In/out, loop, sound.
        q["start"]?.toDoubleOrNull()?.let { e = e.copy(startS = it) }
        q["end"]?.toDoubleOrNull()?.let { e = e.copy(endS = it) }
        q["loop"]?.let { v -> LoopMode.values().firstOrNull { it.name.equals(v, true) }?.let { e = e.copy(loop = it) } }
        q["audio"]?.let { e = e.copy(audio = it == "1" || it == "true") }
        q["title"]?.let { e = e.copy(title = it) }
        // Look: a named preset first, then individual uniforms override it.
        q["preset"]?.let { name -> VideoPresets.byName(name)?.let { e = e.copy(look = it) } }
        val l = e.look
        e = e.copy(look = l.copy(
            desaturate = q["desaturate"]?.toDoubleOrNull() ?: l.desaturate,
            contrast = q["contrast"]?.toDoubleOrNull() ?: l.contrast,
            brightness = q["brightness"]?.toDoubleOrNull() ?: l.brightness,
            gamma = q["gamma"]?.toDoubleOrNull() ?: l.gamma,
            tint = q["tint"]?.toDoubleOrNull() ?: l.tint,
            threshold = q["threshold"]?.toDoubleOrNull() ?: l.threshold,
            invert = q["invert"]?.let { it == "1" || it == "true" } ?: l.invert,
            vignette = q["vignette"]?.toDoubleOrNull() ?: l.vignette,
            fadeS = q["fade"]?.toDoubleOrNull() ?: l.fadeS,
        ))
        return e
    }

    // ---- Kinect lab ----------------------------------------------------------------------------

    private fun kinect(r0: Request, m: String, p: String, q: Map<String, String>, caller: String?): Reply {
        val k = svc.kinect
        fun pass(r: KinectBridge.Resp): Reply = if (r.code < 0) err("503 Service Unavailable", r.text)
            else Reply("${r.code} ${reason(r.code)}", r.body, r.type.substringBefore(';').trim())
        // The camera export (plan kinect-nvr-camera v4 1.3/1.4): one switch, and its own token so an
        // NVR can connect without Home Assistant's (HTTP Basic password, or ?token=).
        val camRoute = p == "/api/kinect/stream.mjpeg" || p == "/api/kinect/snapshot.jpg" || p == "/api/kinect/audio.pcm"
        if (camRoute && !k.cameraOn) return err("403 Forbidden", "camera export is off (setting kinect_camera)")
        val who = caller ?: if (camRoute) svc.security.cameraCaller(r0) else null
        // Room images and people positions: an authorized caller only (open = no PIN set).
        val camera = camRoute || p == "/api/kinect/frame.jpg" || p == "/api/kinect/people" || p == "/api/kinect/room" ||
            p.startsWith("/api/kinect/audio")
        if (camera && who == null) return err("401 Unauthorized", "log in with the PIN first")
        // Adult plan v2 (partner protection, not a setting): while an adult scene runs on this wall,
        // nothing that shows or records the room leaves the agent: camera images, people/body
        // readings, the room snapshot and the microphones. The scenes read the feed in-process.
        val sensing = camera || p.startsWith("/api/kinect/body") || p.contains("record") || p == "/api/kinect/grid"
        if (sensing && svc.adultOrNull?.active() != null) return err("403 Forbidden", "adult_scene_running: camera, body and audio endpoints are off while an adult scene runs")
        return when {
            m == "GET" && p == "/api/kinect" -> ok(Json.write(k.summary()) + "\n")
            m == "GET" && p == "/api/kinect/stream.mjpeg" -> cameraStream(q, who!!)
            m == "GET" && p == "/api/kinect/snapshot.jpg" -> {
                val r = k.frame(q["kind"] ?: "rgb", q["w"]?.toIntOrNull() ?: 640, q["q"]?.toIntOrNull() ?: 70, q["overlay"] == "1")
                if (r.ok && r.type.startsWith("image/")) Reply("200 OK", r.body, "image/jpeg")
                else err(if (r.code == 409) "409 Conflict" else "503 Service Unavailable", r.text.trim())
            }
            m == "GET" && p == "/api/kinect/audio.pcm" -> cameraAudio(who!!)
            m == "GET" && p == "/api/kinect/frame.jpg" -> {
                val r = k.frame(q["kind"] ?: "depth", q["w"]?.toIntOrNull() ?: 320, q["q"]?.toIntOrNull() ?: 70, q["overlay"] == "1")
                if (r.ok && r.type.startsWith("image/")) Reply("200 OK", r.body, "image/jpeg")
                else err(if (r.code == 409) "409 Conflict" else "503 Service Unavailable", r.text.trim())
            }
            m == "GET" && p == "/api/kinect/people" -> pass(k.people())
            m == "GET" && p == "/api/kinect/audio" -> pass(k.audio())
            m == "POST" && p == "/api/kinect/audio/open" -> pass(k.audioOpen())
            m == "POST" && p == "/api/kinect/audio/close" -> pass(k.audioClose())
            // The mono mix for the music visuals on the other walls (M1.2): signed members only,
            // never relayed (a relayed call carries a hop, so its caller isn't "peer:…").
            m == "GET" && p == "/api/kinect/audio/stream" ->
                if (caller?.startsWith("peer:") != true) err("403 Forbidden", "cluster members only") else audioStream(caller)
            m == "GET" && p == "/api/kinect/audio/events" ->
                pass(k.call("GET", "/audio/events?since=" + (q["since"]?.toLongOrNull() ?: 0L), 4000))
            // Dev recorder (plan kinect-sound 0.4): raw mic audio, loopback only (adb forward), never relayed.
            p == "/api/kinect/audio/rec" -> when {
                !svc.security.isLocal(r0) -> err("403 Forbidden", "raw audio: loopback only (adb forward)")
                m == "POST" -> pass(k.call("POST", "/audio/rec?s=" + (q["s"]?.toIntOrNull() ?: 10), 4000))
                else -> pass(k.call("GET", "/audio/rec" + if (q["take"] == "1") "?take=1" else "", 15000))
            }
            m == "GET" && p == "/api/kinect/room" -> ok(Json.write(k.roomJson()) + "\n")
            m == "POST" && p == "/api/kinect/place" -> {
                val why = k.place(q, caller ?: "open")
                if (why == null) ok(Json.write(k.summary()) + "\n") else bad(why)
            }
            m == "POST" && p == "/api/kinect/learn" -> pass(k.learn())
            m == "POST" && p == "/api/kinect/forget" -> pass(k.forget())
            m == "POST" && p == "/api/kinect/floor" -> pass(k.floor())
            m == "POST" && p == "/api/kinect/mount" -> {
                val why = k.setMount(q["h"]?.toDoubleOrNull() ?: -1.0)
                if (why == null) ok(Json.write(k.summary()) + "\n") else bad(why)
            }
            m == "POST" && p == "/api/kinect/release" -> pass(k.release())
            // Frigate event bridge token (plan kinect-nvr-camera v4, 3.5). The URL and camera name
            // are ordinary settings (frigate_url, frigate_camera); the token is a secret, so it has
            // its own route and is never echoed back (only `key_hint` in /api/kinect).
            m == "POST" && p == "/api/kinect/frigate" -> {
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else when {
                    q["clear_key"] == "1" -> { k.frigate.clearKey(); ok("ok" to true, "key_set" to false) }
                    q["key"] != null -> if (k.frigate.setKey(q["key"]!!)) ok("ok" to true, "key_set" to true)
                        else err("400 Bad Request", "key too short or has control characters")
                    else -> ok(Json.write(k.frigate.state()) + "\n")
                }
            }
            m == "GET" && p == "/api/kinect/body" -> {
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else ok(k.bodyProbe(q["s"]?.toIntOrNull() ?: 3).toString() + "\n")
            }
            // Body tracking v2 (plan body-tracking-v2 5.1): people, six points, events. Polling keeps it active 10 s.
            m == "GET" && p == "/api/kinect/body2" -> {
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else { k.body.lease(10_000); ok(k.body.json().toString() + "\n") }
            }
            m == "GET" && p == "/api/kinect/latency" -> { k.body.lease(10_000); ok(k.body.latencyJson().toString() + "\n") }
            // Tune the drawing lead on the wall (owner: shadow 20 cm behind a walker): ?lead_ms=0..250, saved.
            m == "POST" && p == "/api/kinect/latency" -> {
                val v = q["lead_ms"]?.toLongOrNull()
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else if (v == null) err("400 Bad Request", "lead_ms=0..250")
                else { k.setBodyLead(v); ok(k.body.latencyJson().toString() + "\n") }
            }
            // Raw depth recorder (dev, plan stick-fight SF7): secs=1..300 starts (every=2: 15 fps), secs=0 stops, clear=1 deletes
            // the files (on the unit: files/rec/*.kdr, pulled with adb run-as). Stops when an adult scene starts.
            m == "GET" && p == "/api/kinect/depth-record" -> {
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else pass(k.call("GET", "/depthrec", 3000))
            }
            m == "POST" && p == "/api/kinect/depth-record" -> {
                val secs = q["secs"]?.toIntOrNull()?.coerceIn(0, 300) ?: 0
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else if (q["clear"] == "1") pass(k.call("POST", "/depthrec/clear", 5000))
                else {
                    val every = q["every"]?.toIntOrNull()?.coerceIn(1, 4) ?: 1
                    val r = k.call("POST", "/depthrec?secs=$secs&every=$every", 5000)
                    if (secs > 0) Thread {
                        val until = android.os.SystemClock.elapsedRealtime() + secs * 1000L
                        while (android.os.SystemClock.elapsedRealtime() < until) {
                            if (svc.adultOrNull?.active() != null) { k.call("POST", "/depthrec?secs=0", 5000); break }
                            Thread.sleep(500)
                        }
                    }.apply { isDaemon = true; name = "depthrec-guard" }.start()
                    pass(r)
                }
            }
            m == "GET" && p == "/api/kinect/grid" -> {
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else pass(k.call("GET", "/grid", 10000))
            }
            m == "POST" && p == "/api/kinect/standby-test" -> {
                if (caller == null) err("401 Unauthorized", "log in with the PIN first")
                else pass(k.standbyTest(q["on"] == "1"))
            }
            // Interactive effects (plan kinect-interactive 3-8): state, latency, presence.
            m == "GET" && p == "/api/kinect/fx" -> ok(Json.write(svc.kinectFx.json()) + "\n")
            // Kinect -> projector calibration: projected stripes (automatic); ?mode=wall = the wall only (nobody asked to
            // step in: a partial calibration, or the saved one confirmed); ?mode=check = the ~1 s dot check
            // against the saved calibration (launcher in front; &patches=1 = black only behind the dots; a small miss is touched
            // up and checked again); ?undo=<t> = back to the calibration before the touch-up logged at t (history).
            m == "GET" && p == "/api/kinect/calibrate" -> ok(Json.write(svc.kinectFx.calibJson()) + "\n")
            // The room as the Kinect measures it (plan kinect-calibration-v2 C5): surfaces from depth (nothing projected),
            // with a calibration also the picture's size, edge heights, throw and gaps to the side walls / ceiling.
            m == "GET" && p == "/api/kinect/measure" -> {
                val c = svc.kinectFx.cal
                val path = "/surfaces?frames=10" + (c?.let { "&cal=" + java.net.URLEncoder.encode(it.encode(), "UTF-8") } ?: "")
                val r = svc.kinect.link.call("GET", path, 15_000)
                if (r.ok) ok(r.text.trimEnd() + "\n") else err("503 Service Unavailable", r.text.trim().take(200))
            }
            // The calibration's history (plan kinect-calibration-v2 C1): checks, calibrations, touch-ups, oldest first.
            m == "GET" && p == "/api/kinect/calibrate/history" ->
                ok(svc.kinectFx.history.read(q["limit"]?.toIntOrNull() ?: 200).toString() + "\n")
            m == "POST" && p == "/api/kinect/calibrate" -> {
                val fx = svc.kinectFx
                val why = when {
                    q["cancel"] == "1" -> { fx.cancelCalibration(); null }
                    q["clear"] == "1" -> { fx.clearCalibration(); null }
                    q["undo"] != null -> fx.undoTouchUp(q["undo"]!!.toLongOrNull() ?: -1)
                    q["mode"] == "check" -> fx.startQuickCheck(patches = q["patches"] == "1",
                        knobs = listOf("ae_ms", "settle_ms", "frames").mapNotNull { k -> q[k]?.toIntOrNull()?.let { k to it } }.toMap())
                    else -> fx.startCalibration(wallOnly = q["mode"] == "wall")
                }
                if (why == null) ok(Json.write(fx.calibJson()) + "\n") else err("409 Conflict", why)
            }
            // Old multi-wall Pong (kinect-pong-game v4 2.2): units on the old version still send
            // their court here during the rollout; nothing draws it any more.
            m == "POST" && p == "/api/kinect/pong" -> {
                if (!svc.security.isPeer(r0)) err("403 Forbidden", "cluster members only")
                else ok("ok" to false, "why" to "pong is a game on the main wall now")
            }
            else -> err("404 Not Found", "unknown: $m $p")
        }
    }

    // ---- Games (plan kinect-pong-game v4, 5.2) --------------------------------------------------

    /**
     * `GET /api/games/duck`: the sly duck's state (plan ball-games v1).
     * `POST /api/games/duck?action=open|close|new|throw`: open the screen (this wall must have the camera, or `preview=1`
     * for a look at the pond), leave it, start again, or a throw without a ball at `x`, `y` (metres in the picture; none = at
     * the duck). Setting: `duck_level`.
     */
    private fun duck(m: String, q: Map<String, String>): Reply {
        val g = svc.duck
        if (m == "GET") return ok(Json.write(g.json()) + "\n")
        if (m != "POST") return err("405 Method Not Allowed", "GET or POST")
        return when (q["action"]) {
            "open" -> {
                val preview = q["preview"] == "1"
                if (!g.hasCamera() && !preview) return err("409 Conflict", "this wall has no Kinect")
                if (io.github.bogdanr.polyorama.agent.launcher.DuckActivity.current != null) return ok("ok" to true)
                if (preview) { svc.catalog.openDuck(preview = true); return ok("ok" to true) }
                val c = svc.catalog.start(io.github.bogdanr.polyorama.core.catalog.Catalog.DUCK, who = "api")
                ok("ok" to c.ok, "started" to c.started, "result" to c.error)
            }
            "close" -> {
                val a = io.github.bogdanr.polyorama.agent.launcher.DuckActivity.current
                a?.runOnUiThread { a.finish() }
                ok("ok" to (a != null))
            }
            "new" -> if (!g.open) err("409 Conflict", "the game is not open") else { g.newGame(); ok(Json.write(g.json()) + "\n") }
            "throw" -> if (!g.open) err("409 Conflict", "the game is not open") else ok("hit" to g.pretend(q["x"]?.toDoubleOrNull(), q["y"]?.toDoubleOrNull()))
            else -> bad("action=open|close|new|throw")
        }
    }

    /**
     * `GET /api/games/hoops`: the basketball coach (plan ball-games v1): the training, and what each player could do first and
     * can now. `POST /api/games/hoops?action=open|close|new|next|prev`: open the screen (this wall must have the camera, or
     * `preview=1`: somebody made up trains), leave it, start again, go to the next drill or the one before.
     */
    private fun hoops(m: String, q: Map<String, String>): Reply {
        val g = svc.hoops
        if (m == "GET") return if (q["seen"] == "1") ok(g.seen()) else ok(Json.write(g.json()) + "\n")
        if (m != "POST") return err("405 Method Not Allowed", "GET or POST")
        val a = io.github.bogdanr.polyorama.agent.launcher.HoopsActivity.current
        return when (q["action"]) {
            "open" -> {
                val preview = q["preview"] == "1"
                if (!g.hasCamera() && !preview) return err("409 Conflict", "this wall has no Kinect")
                if (a != null) return ok("ok" to true)
                if (preview) { svc.catalog.openHoops(preview = true); return ok("ok" to true) }
                val c = svc.catalog.start(io.github.bogdanr.polyorama.core.catalog.Catalog.HOOPS, who = "api")
                ok("ok" to c.ok, "started" to c.started, "result" to c.error)
            }
            "close" -> { a?.runOnUiThread { a.finish() }; ok("ok" to (a != null)) }
            "new", "next", "prev" -> if (!g.open) err("409 Conflict", "the game is not open") else {
                when (q["action"]) { "new" -> g.newGame(); "next" -> g.skip(1); else -> g.skip(-1) }
                ok(Json.write(g.json()) + "\n")
            }
            else -> bad("action=open|close|new|next|prev")
        }
    }

    /**
     * `GET /api/games/fight`: Stick Fight's state (plan kinect-stick-fight v4, 4.3).
     * `POST /api/games/fight?action=open|close|new|demo|sound`: open the screen (this wall must have the
     * camera), leave it, a new game, a game of two dummies, or play every sound for a check at the
     * wall. Settings: `fight_*`.
     */
    private fun fight(m: String, q: Map<String, String>): Reply {
        val g = svc.fight
        if (m == "GET" && q["trace"] != null) return ok(Json.write(g.trace()) + "\n")
        if (m == "GET") return ok(Json.write(g.json()) + "\n")
        if (m != "POST") return err("405 Method Not Allowed", "GET or POST")
        return when (q["action"]) {
            "open" -> {
                if (!g.hasCamera()) return err("409 Conflict", "this wall has no Kinect")
                if (io.github.bogdanr.polyorama.agent.launcher.FightActivity.current != null) return ok("ok" to true)
                // through the catalogue: an uncalibrated Kinect calibrates first
                val c = svc.catalog.start(io.github.bogdanr.polyorama.core.catalog.Catalog.FIGHT, who = "api")
                ok("ok" to c.ok, "started" to c.started, "result" to c.error)
            }
            "close" -> {
                val a = io.github.bogdanr.polyorama.agent.launcher.FightActivity.current
                a?.runOnUiThread { a.finish() }
                ok("ok" to (a != null))
            }
            "new" -> if (!g.open) err("409 Conflict", "the game is not open") else { g.newGame(); ok(Json.write(g.json()) + "\n") }
            "demo" -> if (!g.open) err("409 Conflict", "the game is not open") else { g.exhibition(); ok(Json.write(g.json()) + "\n") }
            "sound" -> if (!g.open) err("409 Conflict", "the game is not open") else { g.soundCheck(); ok("ok" to true) }
            else -> bad("action=open|close|new|demo|sound")
        }
    }

    /**
     * `GET /api/games/paint`: light painting's state (plan light-painting v1).
     * `POST /api/games/paint?action=open|close|clear|save|demo`: open the screen (this wall must have the
     * camera), leave it, wipe the wall, save it (as three claps) to `files/artworks/`, or let a ghost
     * paint one stroke with every brush (~20 s; a look at the wall without anyone in front of it, so
     * it opens the screen even on a wall without the camera; `quiet=1` without its sounds).
     */
    private fun paint(m: String, q: Map<String, String>): Reply {
        val g = svc.paint
        if (m == "GET") return ok(Json.write(g.json()) + "\n")
        if (m != "POST") return err("405 Method Not Allowed", "GET or POST")
        return when (q["action"]) {
            "open" -> {
                if (!g.hasCamera()) return err("409 Conflict", "this wall has no Kinect")
                if (io.github.bogdanr.polyorama.agent.launcher.PaintActivity.current != null) return ok("ok" to true)
                val c = svc.catalog.start(io.github.bogdanr.polyorama.core.catalog.Catalog.PAINT, who = "api")
                ok("ok" to c.ok, "started" to c.started, "result" to c.error)
            }
            "close" -> {
                val a = io.github.bogdanr.polyorama.agent.launcher.PaintActivity.current
                a?.runOnUiThread { a.finish() }
                ok("ok" to (a != null))
            }
            "clear" -> if (!g.open) err("409 Conflict", "the game is not open") else { g.clear(); ok(Json.write(g.json()) + "\n") }
            "save" -> if (!g.open) err("409 Conflict", "the game is not open") else ok("ok" to g.requestSave())
            // The demo needs no camera: it opens the screen itself.
            "demo" -> { g.demoLayers = q["what"] == "layers"; if (g.open) ok("ok" to g.demo(quiet = q["quiet"] == "1")) else {
                g.demoNext = q["quiet"] == "1"
                svc.catalog.openPaint()
                ok("ok" to true, "opening" to true)
            } }
            "trace" -> if (!g.open) err("409 Conflict", "the game is not open") else ok("ok" to g.trace(q["s"]?.toIntOrNull() ?: 20))
            "lead" -> {
                val ms = q["ms"]?.toLongOrNull() ?: return bad("ms=0..200")
                g.leadMs = ms.coerceIn(0L, 200L)
                ok("lead_ms" to g.leadMs)
            }
            "splash" -> if (!g.open) err("409 Conflict", "the game is not open") else
                ok("splash_sound" to g.splashSound(q["v"]?.toIntOrNull() ?: return bad("v=0..2")))
            else -> bad("action=open|close|clear|save|demo|trace|lead|splash")
        }
    }

    /**
     * Saved light paintings (plan light-painting-kids v2 PK7, owner 2026-12-12: delete the ones saved
     * by accident, from the phone and the web app).
     * `GET /api/games/paint/paintings`: every wall's list (from the collection): unit, file, title, year, image.
     * `POST /api/games/paint/paintings/delete?file=` | `restore?file=`: on the wall that keeps it (any
     * wall reaches it through `/api/u/<unit>/...`); deleted ones wait 7 days (`trash` in the list).
     */
    private fun paintings(m: String, p: String, q: Map<String, String>): Reply {
        val g = svc.paint.gallery
        return when {
            m == "GET" && p == "/api/games/paint/paintings" -> ok(Json.write(Json.obj(
                "paintings" to g.list(), "unit" to svc.store.unitId, "trash" to g.trashed())) + "\n")
            m == "POST" && p == "/api/games/paint/paintings/delete" -> {
                val f = q["file"] ?: return bad("file=paint-….png")
                if (g.delete(f)) ok("ok" to true, "deleted" to f) else err("404 Not Found", "no such painting here")
            }
            m == "POST" && p == "/api/games/paint/paintings/restore" -> {
                val f = q["file"] ?: return bad("file=paint-….png")
                if (g.restore(f)) ok("ok" to true, "restored" to f) else err("404 Not Found", "not in this wall's trash")
            }
            else -> err("404 Not Found", "GET /api/games/paint/paintings, POST …/delete?file= | …/restore?file=")
        }
    }

    /**
     * `GET /api/games/pong`: the game state (`here` = this unit has the camera).
     * `POST /api/games/pong?action=open|close|new|sound`: open the game screen (on the Kinect's wall,
     * from any wall), leave it, start a new game, or play the three sounds for a check at the wall.
     * Settings go through `/api/settings` (`pong_*`).
     */
    private fun pong(m: String, q: Map<String, String>): Reply {
        val g = svc.pong
        if (m == "GET") return ok(Json.write(g.json()) + "\n")
        if (m != "POST") return err("405 Method Not Allowed", "GET or POST")
        return when (q["action"]) {
            "open" -> {
                if (!g.hasCamera()) {
                    val wall = g.openElsewhere() ?: return err("409 Conflict", "no wall with a Kinect could open the game")
                    return ok("ok" to true, "wall" to wall + 1)
                }
                if (io.github.bogdanr.polyorama.agent.launcher.PongActivity.current != null) return ok("ok" to true, "wall" to svc.cluster.prefs.wall + 1)
                // The launcher's music screen is a separate activity, so the launcher isn't "current"
                // while it is in front: the instance is enough, and openPong() closes the music screen.
                val h = HomeActivity.current ?: HomeActivity.instance
                    ?: return err("409 Conflict", "the launcher is not in front on this wall")
                h.runOnUiThread { h.openPong() }
                ok("ok" to true, "wall" to svc.cluster.prefs.wall + 1)
            }
            "close" -> {
                val a = io.github.bogdanr.polyorama.agent.launcher.PongActivity.current
                a?.runOnUiThread { a.finish() }
                ok("ok" to (a != null))
            }
            "new" -> {
                if (!g.open) err("409 Conflict", "the game is not open") else { g.newGame(); ok(Json.write(g.json()) + "\n") }
            }
            "sound" -> {
                if (!g.open) err("409 Conflict", "the game is not open") else { g.soundCheck(); ok("ok" to true) }
            }
            else -> bad("action=open|close|new|sound")
        }
    }

    /**
     * `POST /api/games/pong/board?action=open|close&from=<unit>&role=shared|left|right` (plan v4
     * Phase 7.3): the Kinect wall asks another wall to show its scoreboard while the game runs.
     * Signed members only. The receiving wall decides if it is free: awake, its own launcher or the
     * music visuals screen in front, no game of its own. Anything else (standby, an app, video, the
     * light screen) answers `busy` and shows nothing: a board never wakes a unit and never takes the
     * lamp.
     *
     * The check is per wall on purpose: the shared overlay says EXTERNAL while *any* wall runs an
     * app (the game wall itself does, for Pong), so it can't decide for this one.
     */
    private fun pongBoard(m: String, q: Map<String, String>): Reply {
        if (m != "POST") return err("405 Method Not Allowed", "POST")
        val launcher = io.github.bogdanr.polyorama.agent.launcher.PongBoardActivity
        when (q["action"]) {
            "close" -> {
                // A flag the board's poll picks up (never lost if [current] is stale), plus a direct
                // finish for the common case.
                launcher.closeAsked = true
                launcher.current?.let { a -> a.runOnUiThread { a.finish() } }
                return ok("ok" to true)
            }
            "open" -> {}
            else -> return bad("action=open|close")
        }
        val from = q["from"] ?: return bad("from=<unit>")
        val role = q["role"]?.takeIf { it in setOf("shared", "left", "right") } ?: "shared"
        // Already showing a board: just retarget it (the game wall may have changed its role).
        launcher.closeAsked = false
        launcher.current?.let { a ->
            a.runOnUiThread { a.update(from, role) }
            return ok("ok" to true, "role" to role)
        }
        if (!svc.power.interactive || svc.lamp.off) return busy("standby")
        if (io.github.bogdanr.polyorama.agent.launcher.PongActivity.current != null) return busy("a game is open here")
        // Free = this wall shows its launcher or the music visuals screen (a scene since M1.2).
        // With music in front the launcher is paused, so the board is started from the service.
        if (HomeActivity.current == null && io.github.bogdanr.polyorama.agent.launcher.MusicActivity.current == null) {
            return busy("an app is in front")
        }
        return try {
            // `launcher` is the companion object, so its ::class is Companion, not the activity.
            val i = android.content.Intent(svc, io.github.bogdanr.polyorama.agent.launcher.PongBoardActivity::class.java)
                .putExtra(launcher.EXTRA_FROM, from)
                .putExtra(launcher.EXTRA_ROLE, role)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            svc.startActivity(i)
            AgentLog.add("pong board: $role from ${from.take(8)}")
            ok("ok" to true, "role" to role)
        } catch (e: Exception) {
            busy(e.javaClass.simpleName)
        }
    }

    private fun busy(why: String): Reply {
        AgentLog.add("pong board: busy ($why)")
        return ok("ok" to false, "result" to "busy: $why")
    }

    // ---- Power ---------------------------------------------------------------------------------

    /** `standby` = lamp off, `wake` = lamp on (lamp plan 2026-10-18): Android stays awake. */
    private fun power(r: Request, state: String?): Reply {
        val lamp = svc.lamp
        val exempt = svc.security.exempt(r)
        val now = SystemClock.elapsedRealtime()
        val d = when (state) {
            "standby" -> svc.powerPolicy.standby(now, lamp.lit, svc.lampProblem(), exempt)
            "wake" -> svc.powerPolicy.wake(now, lamp.lit, exempt)
            else -> return bad("state=standby|wake")
        }
        if (!d.ok) {
            AgentLog.add("api power $state from ${r.remote}: ${d.reason}")
            return Reply("409 Conflict", Json.of("ok" to false, "result" to d.reason))
        }
        val result = if (!d.run) d.reason else if (state == "standby") lamp.off("api ${r.remote}", manual = true) else lamp.on("api ${r.remote}")
        return ok("ok" to true, "result" to result)
    }

    // ---- Adult section (adult plan v2) ------------------------------------------------------------

    /**
     * `GET /api/adult` (lock, running scene, reading), `POST /api/adult?action=unlock|lock`,
     * `GET /api/adult/state`, `POST /api/adult/state` (members only: a wall's reading),
     * `GET|POST /api/adult/sim` (the simulated partner). Unlock: from a person (web UI, PIN, the
     * unit itself) or a member relaying one; a token caller (Home Assistant) only with
     * `adult_ha_unlock` on. Lock: anyone signed in.
     */
    private fun adult(r: Request, m: String, p: String, q: Map<String, String>, caller: String?): Reply {
        val hub = svc.adult
        val peer = caller?.startsWith("peer") == true
        // A member's own fan-out (no hop): the PIN was checked where the unlock started. A call a
        // member relays for someone (`/api/u/<unit>/…`) carries the hop and needs the PIN too.
        val fanout = caller?.startsWith("peer:") == true && r.header(Security.HOP) == null
        fun state() = ok(Json.write(hub.json()) + "\n")
        fun refused(why: String) = when {
            why == "pin_wrong" -> err("403 Forbidden", "pin_wrong")
            why.startsWith("pin_wait:") -> err("429 Too Many Requests", why)
            why == "pin_format" -> bad("pin=1-6 digits")
            why == AdultGate.LOCKED -> err("403 Forbidden", why)
            else -> bad(why)
        }
        return when {
            m == "GET" && p == "/api/adult" -> state()
            m == "POST" && p == "/api/adult" -> when (q["action"]) {
                "unlock" -> {
                    // A Home Assistant token (full scope; a phone always needs the PIN), here or
                    // relayed by a member for it (`/api/u/<unit>/…`).
                    val token = (caller?.startsWith("token:") == true && svc.security.tokenScope(r).let { it == null || it == io.github.bogdanr.polyorama.core.api.Credentials.SCOPE_FULL }) ||
                        r.header(Security.HOP)?.let { it.startsWith("token") && '#' !in it } == true
                    val pin = q["pin"]
                    when {
                        fanout -> if (hub.setUnlocked(true, caller ?: "?", fromPeer = true)) state() else err("500 Internal Server Error", "boot id unreadable; stays locked")
                        hub.unlocked -> state()
                        // Adult lock plan v3: a PIN on every surface; Home Assistant without one only with adult_ha_unlock.
                        token && pin == null && svc.settings.effective("adult_ha_unlock") == "true" ->
                            if (hub.setUnlocked(true, caller ?: "?", fromPeer = false)) state() else err("500 Internal Server Error", "boot id unreadable; stays locked")
                        token && pin == null -> err("403 Forbidden", "unlock from Home Assistant needs the PIN or adult_ha_unlock")
                        pin == null -> err("403 Forbidden", if (hub.pinSet) "pin_required" else "pin_create")
                        else -> hub.unlockWithPin(pin, caller ?: "?")?.let(::refused) ?: state()
                    }
                }
                "lock" -> { hub.setUnlocked(false, caller ?: "?", fromPeer = fanout); state() }
                "pin" -> hub.changePin(q["old"].orEmpty(), q["pin"].orEmpty(), caller ?: "?")?.let(::refused) ?: state()
                "label" -> {
                    val key = q["key"].orEmpty()
                    val on = q["on"]?.let { it == "1" || it == "true" } ?: return bad("on=1|0")
                    hub.setLabel(key, on, caller ?: "?")?.let(::refused) ?: state()
                }
                else -> bad("action=unlock|lock|pin|label")
            }
            m == "GET" && p == "/api/adult/state" ->
                if (!hub.unlocked) err("403 Forbidden", AdultGate.LOCKED) else ok(Json.write(hub.stateJson()) + "\n")
            m == "POST" && p == "/api/adult/state" -> when {
                !peer -> err("403 Forbidden", "cluster members only")
                !hub.unlocked -> err("403 Forbidden", AdultGate.LOCKED)
                hub.offer(String(r.body, Charsets.UTF_8), caller!!.removePrefix("peer:")) -> ok("ok" to true)
                else -> bad("state: k=v&...")
            }
            // The band paired here, for the member whose wall runs the scene (adult PeerBand): a
            // member's own call only (never relayed for a phone), only while unlocked.
            m == "GET" && p == "/api/adult/band" -> when {
                !fanout -> err("403 Forbidden", "cluster members only")
                !hub.unlocked -> err("403 Forbidden", AdultGate.LOCKED)
                else -> ok(Json.write(hub.bandJson()) + "\n")
            }
            p == "/api/adult/sim" -> when {
                !hub.unlocked -> err("403 Forbidden", AdultGate.LOCKED)
                m == "GET" -> ok(Json.write(hub.simJson()) + "\n")
                m == "POST" -> hub.setSim(q)?.let { bad(it) } ?: ok(Json.write(hub.simJson()) + "\n")
                else -> err("405 Method Not Allowed", "GET or POST")
            }
            // The nights' pictures (adult-muse plan v1, 12): only while unlocked, never to a member's
            // own fan-out (they stay on this unit), never cached. Delete: POST ?action=delete.
            p == "/api/adult/afterglow" || p.startsWith("/api/adult/afterglow/") -> {
                val name = p.removePrefix("/api/adult/afterglow").removePrefix("/").takeIf { it.isNotEmpty() }
                when {
                    !hub.unlocked -> err("403 Forbidden", AdultGate.LOCKED)
                    fanout -> err("403 Forbidden", "stays on this unit")
                    name != null && !Regex("afterglow-\\d{8}-\\d{6}\\.png").matches(name) -> bad("name=afterglow-yyyyMMdd-HHmmss.png")
                    m == "POST" && q["action"] == "delete" ->
                        if (hub.deleteAfterglow(name)) ok("ok" to true) else err("404 Not Found", "no such picture")
                    m != "GET" -> err("405 Method Not Allowed", "GET, or POST action=delete")
                    name == null -> ok(Json.write(Json.obj("pictures" to hub.afterglows().map { f ->
                        Json.obj("name" to f.name, "bytes" to f.length(), "time_ms" to f.lastModified())
                    })) + "\n")
                    else -> hub.afterglows().firstOrNull { it.name == name }?.let { f ->
                        Reply("200 OK", f.readBytes(), "image/png", headers = listOf("Cache-Control" to "no-store"))
                    } ?: err("404 Not Found", "no such picture")
                }
            }
            else -> err("404 Not Found", "see GET /api/adult")
        }
    }

    // ---- Actions and presets -------------------------------------------------------------------

    /** Arguments that are transport, not action parameters. */
    private val transport = setOf("id", "action", "target", "at", "ext", "token")

    /** Exempt from the automation limits: a person at a wall, unless the peer relays an automation. */
    private fun exempt(r: Request) = svc.security.exempt(r) && r.args["ext"] != "1"

    private fun runAction(r: Request, id: String, target: String, caller: String): Reply {
        val (only, self) = when {
            target == "self" || target == "all" -> null to true
            target.startsWith("room:") -> {
                val id = target.removePrefix("room:")
                if (id !in svc.room.rooms()) return bad("target=room:<id>: unknown room '$id'")
                svc.room.units(id).toSet() to true
            }
            target.startsWith("unit:") -> setOf(target.removePrefix("unit:")) to true
            else -> return bad("target=self|all|room:<id>|unit:<id>")
        }
        // Retired actions (settings cleanup v1): old automations keep working, the call does nothing.
        if (id in Actions.RETIRED) return ok("ok" to true, "result" to "'$id' was retired; nothing to do")
        val adultOpen = svc.adult.unlocked
        if (Actions.isAdult(id) && !adultOpen) return err("403 Forbidden", AdultGate.LOCKED)
        val def = Actions.byId(id, adultOpen) ?: return err("404 Not Found", "unknown action '$id'; see GET /api/actions")
        if (def.scope == io.github.bogdanr.polyorama.core.actions.Scope.SHARED && only != null && svc.store.unitId !in only) {
            val lead = only.firstOrNull { svc.store.online(it) } ?: return err("409 Conflict", "No online projector in the selected room")
            val args = r.args.filterKeys { it !in setOf("target", "token") } + ("target" to "self")
            return postToUnit(lead, "/api/actions/run", if (exempt(r)) args else args + ("ext" to "1"))
        }
        val (res, e) = Actions.resolve(id, r.args, svc.actions.storedDefaults(def), transport, withAdult = adultOpen)
        if (res == null) return bad(e!!)
        val ex = exempt(r)
        val results = when {
            target == "all" -> svc.actions.runAll(res, ex, caller)
            only == null -> {
                // `at` only from a wall of the cluster (the lead of a group call), never from outside.
                val at = if (svc.security.exempt(r)) r.args["at"]?.toLongOrNull() else null
                listOf("self" to svc.actions.runLocal(res, at, ex, caller))
            }
            else -> svc.actions.runAll(res, ex, caller, self, only)
        }
        return results(results)
    }

    private fun qForRelay(args: Map<String, String>) = args.entries.joinToString("&") {
        java.net.URLEncoder.encode(it.key, "UTF-8") + "=" + java.net.URLEncoder.encode(it.value, "UTF-8")
    }

    private fun results(rs: List<Pair<String, ActionRunner.Result>>): Reply {
        if (rs.isEmpty()) return ok("ok" to true, "result" to "nothing to do", "results" to emptyList<Any>())
        val okAll = rs.all { it.second.ok }
        val body = Json.of("ok" to okAll, "result" to rs.first().second.result, "results" to rs.map { (who, x) -> x.json(who) })
        // One wall refused (guard, rate limit, launcher not in front): 409 like /api/power.
        val status = if (rs.size == 1 && rs[0].second.conflict) "409 Conflict" else "200 OK"
        return Reply(status, body)
    }

    private fun setPresets(json: String?): Reply {
        if (json.isNullOrEmpty()) return bad("{\"presets\":[{\"name\":..,\"steps\":[{\"action\":..}]}]}")
        val list = try { svc.presets.parse(json) } catch (e: Exception) { return bad("presets: ${e.message}") }
        svc.presets.replace(list)?.let { return bad(it) }
        return ok(Json.write(svc.presets.json()) + "\n")
    }

    private fun runPreset(r: Request, q: Map<String, String>, caller: String): Reply {
        val id = q["id"].orEmpty()
        val target = q["target"] ?: "all"
        // A lead hands us the preset itself; otherwise ours.
        val sent = if (svc.security.exempt(r)) q["book"]?.let(Presets::decode)?.byId(id) else null
        val preset = sent ?: svc.presets.book.byId(id)
            ?: return err("404 Not Found", "no preset '$id'; presets: ${svc.presets.book.presets.joinToString(",") { it.id }}")
        if (target.startsWith("room:")) {
            val members = svc.room.units(target.removePrefix("room:"))
            if (svc.store.unitId !in members) {
                val lead = members.firstOrNull { svc.store.online(it) } ?: return err("409 Conflict", "No online projector in the selected room")
                return postToUnit(lead, "/api/presets/run", if (exempt(r)) q else q + ("ext" to "1"))
            }
        }
        val ex = exempt(r)
        return when (target) {
            "all" -> results(svc.presets.runAll(preset, ex, caller))
            "self" -> {
                val start = q["start"]?.toLongOrNull()?.takeIf { svc.security.exempt(r) } ?: (svc.showMs() + 300)
                results(listOf("self" to svc.presets.runLocal(preset, start, lead = sent == null || (svc.security.isPeer(r) && q["room_lead"] == "1"), exempt = ex, who = caller)))
            }
            else -> {
                val only = when {
                    target.startsWith("room:") -> {
                        val id = target.removePrefix("room:")
                        if (id !in svc.room.rooms()) return bad("target=room:<id>: unknown room '$id'")
                        svc.room.units(id).toSet()
                    }
                    target.startsWith("unit:") -> setOf(target.removePrefix("unit:"))
                    else -> return bad("target=all|self|room:<id>|unit:<id>")
                }
                results(svc.presets.runAll(preset, ex, caller, true, only))
            }
        }
    }

    /** Every member, from the document and the live member links (no fan-out per request). */
    private fun cluster(): Json.Obj {
        val v = svc.cluster.view()
        val st = svc.store
        val walls = st.members().sortedWith(compareBy({ it.unitId != st.unitId }, { it.wall }, { it.name })).map { mb ->
            if (mb.unitId == st.unitId) Json.obj(
                "unit" to "self", "online" to true, "unit_id" to mb.unitId, "name" to svc.cluster.prefs.name, "room" to mb.room,
                "wall" to svc.cluster.prefs.wall, "addr" to (svc.ipv4() ?: mb.addr), "interactive" to svc.power.interactive,
                "guard" to svc.guardState(),
                "version" to svc.packageManager.getPackageInfo(svc.packageName, 0).versionName,
                "cams" to st.myCams().sorted(),
            ) else {
                val live = svc.memberView.state(mb.unitId)
                fun obj(k: String) = live[k]?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
                val status = obj("status")
                // `status` comes once, at connect; `power` and `guard` events keep it current (0.3).
                val power = obj("power") ?: status?.optJSONObject("power")
                val guard = obj("guard") ?: status?.optJSONObject("guard")
                val addr = st.addrOf(mb.unitId) ?: mb.addr
                Json.obj(
                    "unit" to addr, "online" to st.online(mb.unitId), "unit_id" to mb.unitId, "name" to mb.name, "room" to mb.room,
                    "wall" to mb.wall, "addr" to addr,
                    "interactive" to power?.let { if (it.has("interactive")) it.optBoolean("interactive") else null },
                    // Members older than standby plan v3 still report a mode.
                    "guard" to (guard?.optString("state")?.ifEmpty { null } ?: guard?.optString("mode")?.ifEmpty { null }?.let { "mode $it" }),
                    "version" to (status?.optString("version")?.ifEmpty { null } ?: mb.version),
                    // Its cameras (camera-aware CH1), from its member entry.
                    "cams" to mb.cams.sorted(),
                )
            }
        }
        return Json.obj(
            "cluster_id" to st.identity.clusterId,
            "live" to v.live, "active" to v.active, "clustered" to v.clustered,
            "walls" to walls,
            // Projector number -> its own colour in this room (web: wallColor / accentVar).
            "colors" to Json.obj(svc.room.colors().map { (n, c) -> n.toString() to io.github.bogdanr.polyorama.core.room.ProjectorColors.hex(c) }),
        )
    }

    // ---- Cluster (C2.4, C4.2, C4.3) -------------------------------------------------------------

    private fun membersObj(): Json.Obj {
        val st = svc.store
        val members = st.membersJson()
        val known = st.members().map { it.unitId }.toSet()
        val candidates = (svc.nsd?.candidates() ?: emptyList()).filter { it.unitId !in known }.map {
            Json.obj("unit_id" to it.unitId, "addr" to it.addr, "name" to it.name, "wall" to it.wall,
                "cluster_id" to it.cluster, "api_version" to it.api, "joinable" to (it.api >= API_VERSION))
        }
        return Json.obj(
            "cluster_id" to st.identity.clusterId, "self" to st.unitId, "members" to members,
            "candidates" to candidates, "legacy_peers" to svc.cluster.prefs.peers,
            "rooms" to svc.room.rooms().map { id -> Json.obj("id" to id, "name" to svc.room.roomName(id)) },
        )
    }

    private fun selfState(): Json.Obj = Json.obj(
        "connected" to true, "error" to null,
        "status" to statusObj(),
        "telemetry" to svc.telemetry.snapshot?.let(Telemetry::json),
        "launcher" to launcherObj(),
        "guard" to svc.guardJson(),
        "alarm" to null, "power" to null,
        "kinect" to svc.kinect.summary(),
        "net" to svc.net.json(),
    )

    private fun clusterState(): Json.Obj {
        val st = svc.store
        val m = st.membersJson().map { mj ->
            val u = mj["unit_id"] as String
            val live = if (u == st.unitId) selfState() else svc.memberView.json(u)
            mj + live
        }
        return Json.obj("cluster_id" to st.identity.clusterId, "self" to st.unitId, "show_ms" to svc.showMs(), "members" to m)
    }

    /** Add a unit: no code/pin -> ask it to show one on its wall; then pair, hand over the bundle. */
    private fun joinUnit(q: Map<String, String>): Reply {
        val addr = q["addr"].orEmpty().trim()
        if (!Regex("""\d{1,3}(\.\d{1,3}){3}(:\d+)?""").matches(addr)) return bad("addr=<ip of the unit to add>")
        val code = q["code"]
        val pin = q["pin"]
        if (code.isNullOrEmpty() && pin.isNullOrEmpty()) {
            val rs = Peers.request(addr, "POST", "/api/pair/start", 4000, "name=${java.net.URLEncoder.encode("cluster ${svc.cluster.prefs.name}", "UTF-8")}".toByteArray())
            val o = runCatching { org.json.JSONObject(rs.text) }.getOrNull()
            return if (rs.ok) ok("ok" to true, "step" to "code", "ttl_s" to o?.optInt("ttl_s"))
            else Reply("409 Conflict", Json.of("ok" to false, "step" to "code", "error" to (o?.optString("error") ?: "no agent at $addr (${rs.code})"),
                "pin_set" to o?.optBoolean("pin_set")))
        }
        val o = svc.store.join(addr, code, pin)
        return Reply(if (o["ok"] == true) "200 OK" else "409 Conflict", Json.write(o))
    }

    /**
     * `/api/u/<unit>/<path>`: the same call on member <unit>, signed by this wall; the user's
     * authorization was checked here (route), the target trusts the signature. One hop only.
     */
    private fun proxy(r: Request, caller: String?): Reply {
        val rest = r.target.removePrefix(PROXY_PREFIX)
        val unit = rest.substringBefore('/').substringBefore('?')
        val target = "/" + rest.substringAfter('/', "")
        if (!target.startsWith("/api/") || target.startsWith(PROXY_PREFIX)) return bad("/api/u/<unit_id>/api/...")
        // The member trusts this wall's signature: camera data needs an authorized user here.
        if (caller == null && (target.startsWith("/api/kinect/frame") || target.startsWith("/api/kinect/people") ||
                target.startsWith("/api/kinect/room") || target.startsWith("/api/kinect/body") ||
                target.startsWith("/api/kinect/grid") || target.startsWith("/api/kinect/depth-record") ||
                target.startsWith("/api/kinect/standby-test") ||
                target.startsWith("/api/kinect/audio") || target.startsWith("/api/kinect/stream") ||
                target.startsWith("/api/kinect/snapshot") || target.startsWith("/api/camera/") || target.startsWith("/api/immich/"))) {
            return err("401 Unauthorized", "log in with the PIN first")
        }
        if (unit == svc.store.unitId) {
            val path = java.net.URLDecoder.decode(target.substringBefore('?'), "UTF-8").trimEnd('/')
            return route(Request(r.method, path, r.headers, r.args, r.remote, target, r.body, r.upload).also { it.auth = r.auth })
        }
        if (r.header(Security.HOP) != null) return err("508 Loop Detected", "already relayed once")
        // A camera stream is endless: relaying it would buffer forever. NVRs connect to the unit.
        if (target.startsWith("/api/kinect/stream") || target.startsWith("/api/kinect/audio.pcm"))
            return bad("a camera stream connects to the unit directly, not through /api/u/")
        if (!svc.store.isMember(unit)) return err("404 Not Found", "no member $unit")
        if (target.startsWith("/api/events")) return bad("events of every wall: GET /api/events?scope=cluster")
        val addr = svc.store.addrOf(unit) ?: return unitOff(unit, "503 Service Unavailable", "no address for $unit yet")
        // Switched off (the cluster has not heard from it): say so at once, not after a connect
        // timeout, and never as "no projector answers" (the web went offline for any 502).
        if (!svc.store.online(unit)) return unitOff(unit, "503 Service Unavailable", null)
        val hop = when {
            caller == null -> "anon"
            caller.startsWith("peer") -> "local" // a person at a wall
            // A phone's token says so (`#remote`): the member must not take it for Home Assistant.
            else -> caller + (svc.security.tokenScope(r)?.takeIf { it != io.github.bogdanr.polyorama.core.api.Credentials.SCOPE_FULL }?.let { "#$it" } ?: "")
        }
        if (r.upload != null) return relayUpload(r.upload, unit, addr, target, hop)
        if (r.method == "GET" && target.startsWith("/api/video/file")) return relayClip(r, unit, addr, target)
        val body = if (r.method == "GET") null else r.body
        // Cutting a clip's file copies what is kept: longer than any other call.
        val res = Peers.request(addr, r.method, target, if (r.method == "POST" && "action=trim" in target) 180_000 else 10_000, body,
            r.header("content-type") ?: "application/x-www-form-urlencoded", mapOf(Security.HOP to hop))
        if (res.code < 0) return unitOff(unit, "502 Bad Gateway", "$unit at $addr: ${res.type}")
        val type = res.type.substringBefore(';').trim()
        return Reply("${res.code} ${reason(res.code)}", res.body, type, headers = listOf("X-Polyorama-Unit" to unit))
    }

    /**
     * Member [unit] can't be reached through the relay (web load plan WL1): `{"offline":true}` and
     * the `X-Polyorama-Unit-Off` header, so a page shows that wall as off instead of going offline.
     */
    private fun unitOff(unit: String, status: String, why: String?): Reply {
        val name = svc.store.member(unit)?.name?.ifEmpty { null } ?: unit
        return Reply(status, Json.of("ok" to false, "offline" to true, "unit" to unit, "name" to name,
            "error" to (why ?: "$name is off")).toByteArray(), headers = listOf("X-Polyorama-Unit-Off" to unit, "X-Polyorama-Unit" to unit))
    }

    /**
     * A clip of member [unit] for the editor's player, passed on as it arrives with the byte range
     * the browser asked for. The plain relay reads a whole answer into memory, within 10 s, and
     * drops `Range`: a player could neither start nor seek through it.
     */
    private fun relayClip(r: Request, unit: String, addr: String, target: String): Reply {
        val c = try {
            Peers.openStream(addr, target, 3000, 15_000, r.header("range"))
        } catch (e: Exception) {
            return err("502 Bad Gateway", "$unit at $addr: ${e.javaClass.simpleName}")
        } ?: return err("404 Not Found", "$unit has no such clip")
        val headers = listOf("Content-Length", "Content-Range", "Accept-Ranges", "Cache-Control")
            .mapNotNull { h -> c.getHeaderField(h)?.let { h to it } } + ("X-Polyorama-Unit" to unit)
        var left = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        return Reply("${c.responseCode} ${reason(c.responseCode)}", ByteArray(0), "video/mp4", headers = headers, stream = {
            try {
                c.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        write(buf, 0, n)
                        left -= n
                    }
                }
                // Short of what the header promised: the browser must see a broken answer, not a short clip.
                if (left > 0) throw IOException("$unit stopped $left bytes short")
            } finally {
                c.disconnect()
            }
        })
    }

    /** Uploads relayed to another member, waiting here for it to pull them: id -> file. */
    private val staged = java.util.concurrent.ConcurrentHashMap<String, java.io.File>()

    /**
     * A clip uploaded through this wall for member [unit]: a signed request carries no body bigger
     * than memory and its signature covers the body, so the member pulls the file instead
     * (`POST /api/video/pull`, which reads `GET /api/video/staged` here) and answers like an upload.
     */
    private fun relayUpload(tmp: java.io.File, unit: String, addr: String, target: String, hop: String): Reply {
        val id = java.util.UUID.randomUUID().toString().replace("-", "")
        staged[id] = tmp
        try {
            val query = target.substringAfter('?', "")
            val pull = "/api/video/pull?from=" + java.net.URLEncoder.encode(svc.store.unitId, "UTF-8") + "&staged=$id" +
                (if (query.isNotEmpty()) "&$query" else "")
            // A big clip over Wi-Fi takes minutes; the browser waits for the member's answer.
            val res = Peers.request(addr, "POST", pull, 20 * 60_000, ByteArray(0), headers = mapOf(Security.HOP to hop))
            if (res.code < 0) return err("502 Bad Gateway", "$unit at $addr: ${res.type}")
            if (res.code == 404) return err("502 Bad Gateway", "$unit runs an older version that can't take an upload through another projector; open its own page to upload there")
            return Reply("${res.code} ${reason(res.code)}", res.body, res.type.substringBefore(';').trim(), headers = listOf("X-Polyorama-Unit" to unit))
        } finally {
            staged.remove(id)
            tmp.delete()
        }
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 202 -> "Accepted"; 206 -> "Partial Content"; 304 -> "Not Modified"; 416 -> "Range Not Satisfiable"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 409 -> "Conflict"; 413 -> "Payload Too Large"; 429 -> "Too Many Requests"
        503 -> "Service Unavailable"; 500 -> "Internal Server Error"; 502 -> "Bad Gateway"; else -> if (code < 400) "OK" else "Error"
    }

    // ---- Events (SSE) --------------------------------------------------------------------------

    private fun events(cluster: Boolean, skip: Set<String> = emptySet(), only: Set<String>? = null): Reply {
        val sub = Events.subscribe(cluster, skip, only) ?: return err("503 Service Unavailable", "too many event clients (${Events.MAX_CLIENTS})")
        return Reply("200 OK", ByteArray(0), "text/event-stream", stream = {
            try {
                write("retry: 5000\n".toByteArray())
                fun first(unit: String, type: String, data: String) {
                    // A kept `settings` is a change that already happened, not a state: replayed, the
                    // web reloaded every settings screen on each connect (web load plan WL1).
                    if (!sub.wants(type) || type == "settings") return
                    write(Events.frame(type, if (cluster) Events.wrap(unit, data) else data).toByteArray())
                }
                val me = svc.store.unitId
                first(me, "status", Json.write(statusObj()))
                svc.telemetry.snapshot?.let { first(me, "telemetry", Json.write(Telemetry.json(it))) }
                first(me, "kinect", Json.write(svc.kinect.summary()))
                // Also for the other walls (their MemberView): which screen is in front here, and which app.
                first(me, "launcher", Json.write(launcherObj()))
                if (cluster) {
                    for (o in svc.store.others()) {
                        first(o.unitId, "member", Json.write(Json.obj("unit_id" to o.unitId, "online" to svc.store.online(o.unitId))))
                        for ((t, d) in svc.memberView.state(o.unitId)) first(o.unitId, t, d)
                    }
                }
                // The replay is over: what follows is a change.
                write(Events.frame("ready", if (cluster) Events.wrap(me, "{}") else "{}").toByteArray())
                flush()
                while (!sub.dropped) {
                    val f = sub.q.poll(PING_S, TimeUnit.SECONDS)
                    write((f ?: ": ping\n\n").toByteArray())
                    flush()
                }
            } finally {
                Events.unsubscribe(sub)
            }
        })
    }

    // ---- Muse S headband (Muse plan v1) ----------------------------------------------------------

    private val museStreams = java.util.concurrent.atomic.AtomicInteger()

    /** Brain and heart readings are personal: an authorized caller only, and never during an adult scene. */
    private fun muse(m: String, p: String, q: Map<String, String>, caller: String?): Reply {
        if (caller == null) return err("401 Unauthorized", "log in with the PIN first")
        if (svc.adultOrNull?.active() != null) return err("403 Forbidden", "adult_scene_running: headband readings are off while an adult scene runs")
        if (m == "GET" && p == "/api/muse/stream") return museStream()
        // a Muse lab recording or its markers (plan muse-lab v1, ML4): a person's EEG, dev builds only
        if (m == "GET" && p == "/api/muse/lab/file") {
            if (!Sys.devBuild(svc)) return err("403 Forbidden", "dev builds only")
            val name = q["name"].orEmpty()
            if (!Regex("[A-Za-z0-9_-]{1,80}\\.(bin|events\\.jsonl)").matches(name)) return err("400 Bad Request", "bad name")
            val f = java.io.File(svc.muse.labDir, name)
            return if (f.isFile) Reply("200 OK", f.readBytes(), "application/octet-stream") else err("404 Not Found", "no such file")
        }
        return svc.muse.handle(m, p, q).let { o -> Reply("${o.code} ${reason(o.code)}", o.body) }
    }

    /**
     * `GET /api/muse/stream`: NDJSON, ~30 lines a second, each with the new wave samples (EEG at
     * 128 Hz, IMU, pulse) and the current readings. Keeps the band streaming while connected.
     */
    private fun museStream(): Reply {
        if (museStreams.incrementAndGet() > 3) {
            museStreams.decrementAndGet()
            return err("503 Service Unavailable", "too many headband streams")
        }
        return Reply("200 OK", ByteArray(0), "application/x-ndjson", stream = {
            val snap = io.github.bogdanr.polyorama.core.muse.MuseSnap()
            val cur = io.github.bogdanr.polyorama.agent.muse.MuseHub.Cursor()
            try {
                while (true) {
                    svc.muse.lease(3000)
                    write(svc.muse.streamLine(snap, cur).toByteArray())
                    flush()
                    Thread.sleep(33)
                }
            } catch (_: Exception) {
            } finally {
                museStreams.decrementAndGet()
            }
        })
    }

    // ---- Camera export for an NVR (plan kinect-nvr-camera v4 1.3) --------------------------------

    private val cameraStreams = java.util.concurrent.atomic.AtomicInteger()

    /**
     * `GET /api/kinect/stream.mjpeg?kind=rgb|ir&w=160..640&q=30..90&fps=1..30`: the Kinect as an
     * MJPEG camera (multipart/x-mixed-replace), for go2rtc/ffmpeg/Frigate and the web UI. The
     * connection is a camera claim: the Kinect stays open, also with the lamp off, until it ends.
     * A slow client loses frames, never builds up delay.
     */
    private fun cameraStream(q: Map<String, String>, who: String): Reply {
        if (cameraStreams.incrementAndGet() > 4) {
            cameraStreams.decrementAndGet()
            return err("503 Service Unavailable", "too many camera streams")
        }
        val kind = q["kind"]?.takeIf { it == "ir" || it == "rgb" } ?: "rgb"
        val w = (q["w"]?.toIntOrNull() ?: 640).coerceIn(160, 640)
        val quality = (q["q"]?.toIntOrNull() ?: 70).coerceIn(30, 90)
        val fps = (q["fps"]?.toIntOrNull() ?: 10).coerceIn(1, 30)
        return Reply("200 OK", ByteArray(0), "multipart/x-mixed-replace; boundary=polybnd", stream = {
            val done = java.util.concurrent.CountDownLatch(1)
            val feed = svc.kinect.link.streamAv(kind, w, quality, fps, false,
                onFrame = { b, n ->
                    try {
                        write("--polybnd\r\nContent-Type: image/jpeg\r\nContent-Length: $n\r\n\r\n".toByteArray())
                        write(b, 0, n)
                        write("\r\n".toByteArray())
                        flush()
                    } catch (e: Exception) {
                        done.countDown()
                    }
                },
                onPcm = { _, _ -> },
                onEnd = { done.countDown() })
            AgentLog.add("camera: stream to ${who.removePrefix("token:")} ($kind ${w}px ${fps} fps)")
            try {
                done.await()
            } finally {
                feed.close()
                cameraStreams.decrementAndGet()
                AgentLog.add("camera: stream to ${who.removePrefix("token:")} ended")
            }
        })
    }

    /**
     * `GET /api/kinect/audio.pcm`: the Kinect's mono mix as raw s16 LE, 16 kHz, for the MJPEG soak
     * (the RTSP stream carries video and audio together). Keeps the mics open while connected.
     */
    private fun cameraAudio(who: String): Reply {
        if (cameraStreams.incrementAndGet() > 4) {
            cameraStreams.decrementAndGet()
            return err("503 Service Unavailable", "too many camera streams")
        }
        return Reply("200 OK", ByteArray(0), "audio/L16; rate=16000; channels=1", stream = {
            val done = java.util.concurrent.CountDownLatch(1)
            val feed = svc.kinect.link.streamAudio({ pcm, n ->
                val b = ByteArray(2 * n)
                for (i in 0 until n) { val v = pcm[i].toInt(); b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() }
                try {
                    write(b)
                    flush()
                } catch (e: Exception) {
                    done.countDown()
                }
            })
            AgentLog.add("camera: audio to ${who.removePrefix("token:")}")
            try {
                done.await()
            } finally {
                feed.close()
                cameraStreams.decrementAndGet()
                AgentLog.add("camera: audio to ${who.removePrefix("token:")} ended")
            }
        })
    }

    // ---- Kinect sound for the other walls (M1.2) ------------------------------------------------

    private val audioStreams = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The Kinect's mono mix (16 kHz s16) to another member's music visuals, in the `:kinect`
     * socket's framing: `[u32 LE n][n x s16 LE]`, n = 0 = keep-alive (once a second without sound).
     * Live only: a slow reader loses chunks, never builds up delay. Nothing is stored.
     */
    private fun audioStream(caller: String): Reply {
        if (audioStreams.incrementAndGet() > 4) {
            audioStreams.decrementAndGet()
            return err("503 Service Unavailable", "too many sound streams")
        }
        return Reply("200 OK", ByteArray(0), "application/octet-stream", stream = {
            val q = java.util.concurrent.ArrayBlockingQueue<ByteArray>(32)
            val feed = svc.kinect.link.streamAudio({ pcm, n ->
                val b = ByteArray(4 + 2 * n)
                b[0] = n.toByte(); b[1] = (n shr 8).toByte(); b[2] = (n shr 16).toByte(); b[3] = (n shr 24).toByte()
                for (i in 0 until n) { val v = pcm[i].toInt(); b[4 + 2 * i] = v.toByte(); b[5 + 2 * i] = (v shr 8).toByte() }
                if (!q.offer(b)) { q.poll(); q.offer(b) } // drop the oldest: stay live
            })
            AgentLog.add("kinect: sound stream to ${caller.removePrefix("peer:")}")
            val keepAlive = ByteArray(4)
            try {
                while (true) {
                    write(q.poll(1, TimeUnit.SECONDS) ?: keepAlive)
                    flush()
                }
            } finally {
                feed.close()
                audioStreams.decrementAndGet()
                AgentLog.add("kinect: sound stream to ${caller.removePrefix("peer:")} ended")
            }
        })
    }

    // ---- Pairing and auth ----------------------------------------------------------------------

    private fun pairStart(name: String): Reply {
        val h = HomeActivity.current
            ?: return Reply("409 Conflict", Json.of("error" to "the launcher is not in front, so the wall can't show a code; use the PIN",
                "pin_set" to svc.security.creds.pinSet))
        val code = svc.security.pairing.start(System.currentTimeMillis())
        val who = Credentials.clean(name)
        h.runOnUiThread { h.showCode(code, "Polyorama  ·  $who", svc.security.pairing.ttlMs) }
        AgentLog.add("auth: pairing code shown for '$who'")
        Events.publish("pairing", Json.write(Json.obj("state" to "shown", "name" to who)))
        return ok("ok" to true, "ttl_s" to svc.security.pairing.ttlMs / 1000, "digits" to Pairing.DIGITS)
    }

    private fun pairFinish(q: Map<String, String>): Reply {
        val sec = svc.security
        val now = System.currentTimeMillis()
        val code = q["code"]
        val pin = q["pin"]
        val auto = q["auto"] == "1"
        val okay = when {
            auto -> {
                // Automatic join (home + rooms v3): a projector joining without a code. Only the
                // cluster-join token may use this path (never a phone), and only a home with no PIN
                // that is either inside its open window or has `cluster_auto_join` on.
                if (q["name"] != ClusterStore.JOIN_TOKEN_NAME) return err("403 Forbidden", "auto= is only for a projector joining a home")
                if (sec.creds.pinSet) return err("403 Forbidden", "this home has a PIN; pair with the code on the wall")
                if (!svc.store.openForJoin() && !svc.store.autoJoinAllowed()) {
                    return err("403 Forbidden", "this home is not open for automatic joining; pair with the code on the wall")
                }
                true
            }
            !code.isNullOrEmpty() -> when (sec.pairing.check(now, code)) {
                Pairing.Check.OK -> true
                Pairing.Check.WRONG -> return err("403 Forbidden", "wrong code")
                Pairing.Check.LOCKED -> return err("403 Forbidden", "too many wrong codes; wait a minute, then ask for a new one")
                Pairing.Check.EXPIRED -> return err("403 Forbidden", "code expired; start pairing again")
                Pairing.Check.NONE -> return err("403 Forbidden", "no pairing in progress")
            }
            !pin.isNullOrEmpty() -> {
                if (!sec.creds.pinSet) return err("403 Forbidden", "no PIN set on this unit; pair with the code on the wall")
                if (sec.pinFails.locked(now)) return err("429 Too Many Requests", "too many wrong PINs; wait a minute")
                sec.creds.checkPin(pin).also { sec.pinFails.record(now, it) }.also { if (!it) return err("403 Forbidden", "wrong PIN") }
            }
            else -> return bad("code= (shown on the wall) or pin=")
        }
        check(okay)
        val scope = io.github.bogdanr.polyorama.core.api.Credentials.cleanScope(q["scope"])
        val (secret, t) = sec.creds.issue(q["name"].orEmpty(), now, scope)
        sec.save()
        AgentLog.add("auth: token ${t.id} issued to '${t.name}' ($scope)")
        Events.publish("pairing", Json.write(Json.obj("state" to "paired", "name" to t.name, "id" to t.id, "scope" to scope)))
        HomeActivity.current?.let { h -> h.runOnUiThread { h.showCode("✓", t.name, 2500) } }
        return ok("token" to secret, "id" to t.id, "name" to t.name, "scope" to scope, "unit_id" to sec.unitId)
    }

    private fun login(pin: String): Reply {
        val sec = svc.security
        val now = System.currentTimeMillis()
        if (!sec.creds.pinSet) return ok("session" to null, "pin_set" to false)
        if (sec.pinFails.locked(now)) return err("429 Too Many Requests", "too many wrong PINs; wait a minute")
        val good = sec.creds.checkPin(pin)
        sec.pinFails.record(now, good)
        return if (good) ok("session" to sec.newSession(), "expires_s" to Security.SESSION_MS / 1000)
        else err("403 Forbidden", "wrong PIN")
    }

    private fun authState(caller: String) = Json.of(
        "pin_set" to svc.security.creds.pinSet,
        "you" to caller,
        "tokens" to svc.security.creds.list().map { Json.obj("id" to it.id, "name" to it.name, "created_ms" to it.createdMs, "scope" to it.scope) },
    )

    // ---- Bodies --------------------------------------------------------------------------------

    private fun info(): String {
        val pkg = svc.packageManager.getPackageInfo(svc.packageName, 0)
        val prefs = svc.cluster.prefs
        val st = svc.store
        return Json.of(
            "api_version" to API_VERSION,
            "unit_id" to svc.security.unitId,
            "cluster_id" to st.identity.clusterId,
            "name" to prefs.name,
            "wall" to prefs.wall,
            // Home + rooms v3: enough for a phone to group units into one home before pairing.
            "room" to svc.room.myRoom(),
            "room_name" to svc.room.roomName(svc.room.myRoom()),
            "rooms" to svc.room.rooms().map { id -> Json.obj("id" to id, "name" to svc.room.roomName(id)) },
            "state" to if (st.others().isEmpty() && st.doc.get(io.github.bogdanr.polyorama.core.cluster.Keys.ROOMS) == null) "solo" else "home",
            "open" to st.openForJoin(),
            // Whether a PIN exists, so a member can tell a home of one it may adopt (no PIN) from
            // one somebody configured. Never the PIN itself.
            "pin_set" to svc.security.creds.pinSet,
            "peers" to prefs.peers,
            // Where else to reach this cluster (Home Assistant fails over along this list, C7.2).
            "members" to st.members().map { mb ->
                Json.obj("unit_id" to mb.unitId, "name" to mb.name, "wall" to mb.wall, "room" to mb.room,
                    "addr" to (if (mb.unitId == st.unitId) svc.ipv4() ?: mb.addr else st.addrOf(mb.unitId) ?: mb.addr),
                    "online" to st.online(mb.unitId))
            },
            "interactive" to svc.power.interactive,
            "guard" to svc.guardState(),
            "actions_rev" to Actions.revision,
            "presets_rev" to svc.presets.book.rev,
            "model" to Build.MODEL,
            "manufacturer" to Build.MANUFACTURER,
            "app" to svc.packageName,
            "version" to pkg.versionName,
            // Whether http://<projector>/ answers without a port ([Port80]): active | no root | off: <why>.
            "port80" to Port80.state,
            // The names this wall answers to on the local network ([LocalName]) and whether it listens.
            "local_names" to listOf(LocalName.SHARED, svc.localName?.own() ?: ""),
            "local_name_state" to (svc.localName?.state ?: "off"),
            "cast" to (svc.dial?.json() ?: Json.obj("state" to "off")),
            "auth" to Json.obj("pin_set" to svc.security.creds.pinSet, "pairing" to (HomeActivity.current != null)),
        )
    }

    private fun status(): String = Json.write(statusObj()) + "\n"

    /**
     * The shared synth engine's output state (plan kinect-instruments-v5). `latency_ms` is AAudio's
     * own estimate of how far ahead of the DAC the HAL's frame position is, so a large value here
     * means the app-side buffer, and a small one means the delay is below the HAL (owner 2026-10-18:
     * the Pong hit sounds about half a second late).
     */
    private fun synthJson(): Json.Obj {
        val st = try { Synth.stats() } catch (e: Throwable) { null }
        if (st == null) return Json.obj("running" to false)
        return Json.obj(
            "running" to st.running,
            "rate" to st.sampleRate,
            "block_frames" to st.blockFrames,
            "blocks" to st.blocks,
            "burst_frames" to st.burstFrames,
            "buffer_frames" to st.bufferFrames,
            "buffer_capacity" to st.bufferCapacity,
            "low_latency" to st.lowLatency,
            "exclusive" to st.exclusive,
            "latency_ms" to st.latencyMs,
            "xruns" to st.xruns,
            "load_avg" to st.loadAvg,
            "load_max" to st.loadMax, "queue_drops" to st.queueDrops, "queue_deferred" to st.queueDeferred, "amy_oom" to st.amyOom,
            "diagnostic_muted" to Synth.outputMutedForDiagnostics,
            // How far ahead of what is being heard the next block to render is: the real
            // write-to-speaker lag of the whole path (AAudio + AudioFlinger + the OEM HAL).
            "heard_lag_ms" to heardLagMs(),
            // The highest sample the engine made in its last 170 ms, 1 = full scale: how much of what the output
            // can give a scene's sound uses (asked a few times in a row, it tells how loud its mix is).
            "out_peak" to outPeak(),
        )
    }

    private val peakBuf = FloatArray(8192)
    private fun outPeak(): Double = synchronized(peakBuf) {
        val n = try { Synth.tap(peakBuf) } catch (e: Throwable) { 0 }
        var m = 0f
        for (i in 0 until n) { val v = Math.abs(peakBuf[i]); if (v > m) m = v }
        Math.round(m * 1000.0) / 1000.0
    }

    /** Engine time still to be rendered minus the engine time heard now, in ms (-1 unknown). */
    private fun heardLagMs(): Double {
        return try {
            val heard = Synth.msAtNanoTime(System.nanoTime())
            if (heard < 0) -1.0 else (Synth.nowMs() - heard).toDouble()
        } catch (e: Throwable) {
            -1.0
        }
    }

    private fun statusObj(): Json.Obj {
        val p = svc.power
        val pkg = svc.packageManager.getPackageInfo(svc.packageName, 0)
        val mono = System.nanoTime()
        val cs = svc.clock.status(mono)
        val show = svc.clock.showNs(mono)
        return Json.obj(
            "api_version" to API_VERSION,
            "unit_id" to svc.security.unitId,
            "app" to svc.packageName,
            "version" to pkg.versionName,
            "code" to pkg.longVersionCode,
            "model" to Build.MODEL,
            "uptime_s" to SystemClock.elapsedRealtime() / 1000,
            "power" to Json.obj(
                "interactive" to p.interactive,
                "bl_power" to p.blPower(),
                "shutdown_backlight" to p.guardProp(),
                "cpu_mc" to Sys.milliC(Sys.T_CPU),
                "gpu_mc" to Sys.milliC(Sys.T_GPU),
                "device_admin" to p.adminActive,
                "awake_s" to svc.awakeSinceElapsed.let { if (it < 0) -1 else (SystemClock.elapsedRealtime() - it) / 1000 },
            ),
            "guard" to svc.guardJson(),
            "audio" to Json.obj(
                "route" to AudioRoute.current(),
                "forced_speaker" to AudioRoute.forcedSpeaker,
            ),
            "lamp" to svc.lamp.json(),
            "colour" to Json.obj("test" to ColourTestOverlay.showing?.id, "gain" to ColourMatch.json(svc)),
            "radio" to HY450Radio.json(),
            "crashes" to CrashLog.summary(svc),
            "clock" to Json.obj(
                "ntp_host" to svc.ntpHost,
                "ntp_source" to svc.ntpSource,
                "synced" to cs.synced,
                "acquiring" to svc.clock.acquiring,
                "show_time_ms" to (show?.div(1_000_000) ?: -1),
                "system_minus_show_ms" to (show?.let { fmt1((System.currentTimeMillis() * 1e6 - it) / 1e6) } ?: 0.0),
                "freq_ppm" to fmt2(cs.freqPpm),
                "pending_ms" to fmt2(cs.pendingNs / 1e6),
                "rtt_ms" to fmt2(cs.lastRttNs / 1e6),
                "accepted" to cs.accepted,
                "rejected_rtt" to cs.rejectedRtt,
                "rejected_offset" to cs.rejectedOffset,
                "steps" to cs.steps,
                "last_event" to cs.lastEvent,
            ),
            "home" to HomeRole.resolved(svc),
            "home_default" to HomeRole.isDefault(svc),
            "home_fix" to HomeRole.lastFix,
            "events_clients" to Events.clients,
            "boot" to Json.obj(
                "service_started_ms" to AgentService.startedAtElapsed,
                "started_by" to AgentService.startedBy,
                "home_created_ms" to HomeActivity.createdAtElapsed,
            ),
        )
    }

    private fun fmt1(v: Double) = String.format(Locale.US, "%.1f", v).toDouble()
    private fun fmt2(v: Double) = String.format(Locale.US, "%.2f", v).toDouble()

    private fun launcherObj(): Json.Obj {
        val c = svc.cluster
        val p = c.prefs
        val v = c.view()
        return Json.obj(
            "wall" to p.wall, "name" to p.name, "peers" to p.peers.joinToString(","),
            "display" to p.display.name.lowercase(), "menu_bar" to p.menuBar.id,
            // This unit's launcher is the screen in front (peers read it from the launcher event).
            "front" to (HomeActivity.current != null),
            // The app the launcher opened on this wall, if any (empty when the launcher is in front).
            "app" to CatalogRunner.lastApp, "app_label" to CatalogRunner.lastAppLabel,
            "idle" to p.idle.name.lowercase(), "idle_min" to p.idleMin, "tz" to p.tz,
            "lang" to p.lang.name.lowercase(),
            "apps" to p.row.map { Json.obj("package" to it.pkg, "label" to it.label, "shared" to it.shared) },
            "cluster" to Json.obj(
                "clustered" to v.clustered, "live" to v.live.joinToString(","), "active" to v.active,
                "bar" to v.layout.bar.id, "on_bar" to v.state.bar, "page" to v.state.page,
                "menu" to v.state.menu, "focus" to v.state.focus.joinToString(","),
                "overlay" to v.state.overlay.name.lowercase(),
                "rev" to v.state.rev, "writer" to v.state.writer, "rx" to c.rx, "tx" to c.tx,
            ),
        )
    }

    private fun launcher(): String = Json.write(launcherObj()) + "\n"

    /**
     * The old launcher endpoint, now a facade over [UnitSettings]: shared keys (display, idle,
     * idle_min, tz, lang) go to every wall, name/wall stay here (retired remote/ambient are ignored). `peers` is the
     * pre-cluster IP list, kept only to bring old units into the cluster (C2.5).
     */
    private fun setLauncher(d: Map<String, String>, who: String): Reply {
        d["peers"]?.let { s ->
            val ips = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (ips.any { !Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(it) }) return bad("peers=ip,ip")
            svc.cluster.prefs.peers = ips
            svc.cluster.reconfigure()
            svc.store.syncSoon()
        }
        d["wall"]?.toIntOrNull()?.let { svc.room.setWall(svc.store.unitId, it) }
        val keys = d.filterKeys { it in UnitSettings.LAUNCHER_KEYS && it != "wall" }
        if (keys.isNotEmpty()) {
            val o = svc.settings.set(keys, who)
            if (o.error != null) return bad(o.error)
        }
        // The Apps row (apps plan v2, Phase C; menu plan v8): per wall, comma-separated packages in order; empty entries are dropped.
        d["apps"]?.let { s ->
            val p = svc.cluster.prefs
            val pkgs = s.split(',').map { it.trim() }
            p.apps = pkgs.filter { it.isNotEmpty() }.take(Tiles.APPS_MAX)
                .map { pkg -> LauncherPrefs.AppSlot(pkg, Apps.label(svc.packageManager, pkg) ?: pkg) }
            HomeActivity.current?.runOnUiThread { HomeActivity.current?.refreshPages() }
        }
        // One of this unit's own apps added at the end, or taken off (the Apps page; owner 2026-12-03).
        val add = d["app_add"].orEmpty()
        val remove = d["app_remove"].orEmpty()
        if (add.isNotEmpty() || remove.isNotEmpty()) {
            val p = svc.cluster.prefs
            if (add.isNotEmpty() && !Apps.installed(svc.packageManager, add)) return bad("not installed: $add")
            val list = p.apps.filter { it.packageName != remove && it.packageName != add }
            p.apps = (if (add.isEmpty()) list else list + LauncherPrefs.AppSlot(add, Apps.label(svc.packageManager, add) ?: add)).take(Tiles.APPS_MAX)
            HomeActivity.current?.runOnUiThread { HomeActivity.current?.refreshPages() }
        }
        val body = launcherObj()
        Events.publish("launcher", Json.write(body))
        return ok(Json.write(body) + "\n")
    }

    fun publishLauncher() = Events.publish("launcher", Json.write(launcherObj()))

    /**
     * The Apps page of this unit (owner 2026-12-03): `row`, its apps as the wall shows them (the
     * shared ones, then its own); `pending`, shared apps that are not installed here yet; `apps`,
     * every launchable app here (what can be added); `suggested`; `open`, the app in front.
     */
    private fun appsJson(): Json.Obj {
        val pm = svc.packageManager
        fun icon(pkg: String) = Apps.knownIcon(pkg)?.name?.lowercase() ?: "real"
        val names = io.github.bogdanr.polyorama.core.apps.AppSync.SUGGESTED.toMap()
        val list = Apps.installedApps(pm, svc.packageName).map { a ->
            Json.obj("package" to a.packageName, "label" to a.label, "system" to a.system, "leanback" to a.leanback, "icon" to icon(a.packageName))
        }
        val shared = svc.appSync.wantedHere()
        return Json.obj(
            "apps" to list,
            "row" to svc.cluster.prefs.row.map { Json.obj("package" to it.pkg, "label" to it.label, "icon" to icon(it.pkg), "shared" to it.shared) },
            "pending" to shared.filter { !Apps.installed(pm, it) }.map { it to (names[it] ?: it) }.sortedBy { it.second.lowercase() }.map { (pkg, label) ->
                Json.obj("package" to pkg, "label" to label, "icon" to icon(pkg), "state" to svc.appSync.pendingState(pkg))
            },
            "suggested" to names.filter { it.key !in shared }.map { Json.obj("package" to it.key, "label" to it.value, "icon" to icon(it.key)) },
            "open" to CatalogRunner.lastApp,
        )
    }

    /**
     * An app's real icon as a PNG (apps plan v2, Phase C): the web UI's fallback for the apps we
     * don't draw with one of our line icons. Cached for an hour; the icon can't change while installed.
     */
    private fun appIcon(pkg: String): Reply {
        if (pkg.isEmpty()) return bad("package=<pkg>")
        val png = Apps.iconPng(svc.packageManager, pkg) ?: return err("404 Not Found", "no icon for $pkg")
        return Reply("200 OK", png, "image/png", headers = listOf("Cache-Control" to "max-age=3600"))
    }

    // ---- Phone remote (plan phone-remote v2, S1) -------------------------------------------------
    //
    // The phone's four tabs and the web UI's Remote tab talk to these. A start is a quiet command
    // ([CatalogRunner]): the walls crossfade, the menu never opens and the target wall doesn't move.

    /**
     * Everything that can be started, in the wall's own order: the moods, the items of each with
     * their remembered settings, what runs now, and this unit's app slots.
     */
    private fun catalogJson(lang: String? = null): Json.Obj {
        val words = wordsIn(lang)
        val v = svc.cluster.view()
        val prefs = svc.cluster.prefs
        val rows = Tiles.rows(svc, prefs, v.layout)
        val running = if(svc.instrument.active)Catalog.INSTRUMENT else Nav.runningId(v.state)
        val scenePrefs = ScenePrefs(svc)
        val moods = Mood.values().map { m ->
            Json.obj("id" to m.id, "label" to Tiles.moodName(svc, m), "items" to rows.getOrNull(m.ordinal).orEmpty().map { it.id })
        }
        val items = rows.flatMapIndexed { mood, row ->
            row.mapIndexed { i, card ->
                val def = Scenes.byId(card.id)
                val params = when {
                    def == null -> emptyList()
                    v.state.scene == def.id -> def.normalize(v.state.params)
                    else -> scenePrefs.params(def)
                }
                itemJson(card, Mood.values()[mood].id, i, def, params, running, words)
            }
        }
        return Json.obj(
            "unit" to svc.store.unitId, "wall" to prefs.wall,
            "moods" to moods, "items" to items,
            "running" to running, "target" to v.state.target, "overlay" to v.state.overlay.name.lowercase(),
            "menu" to v.state.menu,
            "favourites" to favouritesList(),
            "apps" to prefs.row.mapIndexed { i, a -> Json.obj("slot" to i, "package" to a.pkg, "label" to a.label, "shared" to a.shared) },
        )
    }

    /** The wall's words in [lang] (`?lang=` of a phone), else in the wall's own language. */
    private fun wordsIn(lang: String?): android.content.Context {
        if (lang.isNullOrEmpty() || lang !in setOf("en", "ro") || lang == io.github.bogdanr.polyorama.agent.scene.SceneText.lang(svc)) return svc
        val conf = android.content.res.Configuration(svc.resources.configuration).apply { setLocale(java.util.Locale(lang)) }
        return svc.createConfigurationContext(conf)
    }

    /**
     * A setting as the remote shows it: the wall's own words for it and its options (artefact and
     * collection titles from the published catalog, art collections, stories), only the options
     * that hold something ([Scenes.skipOption]), and for an artefact the collections it is in, so
     * the phone lists what the chosen collection has (phone-ui v5 round 2, owner 2026-11-08).
     */
    private fun settingJson(words: android.content.Context, def: SceneDef, s: io.github.bogdanr.polyorama.core.scene.Setting, value: String): Json.Obj {
        val shown = s.order.map { s.options[it] }.filter { !Scenes.skipOption(def, s.key, it) && !emptySlot(def, s.key, it) }
        val within = if (def.id == Scenes.ARCHEOLOGY.id && s.key == "item") {
            val slotOf = io.github.bogdanr.polyorama.core.archeology.Artefacts.catalog.collections.associate { it.id to "k${it.slot}" }
            Json.obj("key" to "collection", "of" to shown.associateWith { o ->
                io.github.bogdanr.polyorama.core.archeology.Artefacts.itemOf(o)?.collections?.mapNotNull { slotOf[it] }.orEmpty()
            })
        } else null
        return Json.obj("key" to s.key, "options" to s.options, "value" to value, "numeric" to s.numeric,
            "name" to io.github.bogdanr.polyorama.agent.scene.SceneText.setting(words, def, s.key),
            "shown" to shown,
            "labels" to shown.associateWith { io.github.bogdanr.polyorama.agent.scene.SceneText.option(words, def, it) },
            "within" to within)
    }

    /**
     * A photo collection (`c1..c8`) nobody saved, or a story slot (`s1..s8`) with no story: the wall's
     * strip names them "Collection 3" / "Story 3" so they can be filled from there; the phone
     * lists only what holds something.
     */
    private fun emptySlot(def: SceneDef, key: String, o: String): Boolean = try {
        when {
            def.id == "gallery" && key == "collection" && o.matches(Regex("c[1-8]")) ->
                svc.immich.book().slot(o)?.name.isNullOrBlank()
            def.id == "constellation" && key == "story" && o.matches(Regex("s[1-8]")) ->
                svc.journey.book().stories.getOrNull(o.drop(1).toInt() - 1) == null
            else -> false
        }
    } catch (e: Exception) { false }

    private fun itemJson(card: Tiles.Card, mood: String, index: Int, def: SceneDef?, params: List<Int>, running: String?,
                         words: android.content.Context = svc): Json.Obj {
        val kind = when {
            card.action == Tiles.Action.APP_SLOT || card.action == Tiles.Action.ADD_APP -> "app"
            card.action == Tiles.Action.LIGHT -> "light"
            card.action == Tiles.Action.VIDEO -> "video"
            card.action == Tiles.Action.SYSTEM || card.action == Tiles.Action.DISCOVER -> "system"
            card.id == Catalog.AMBIENT -> "ambient"
            card.id == Catalog.PONG || card.id == Catalog.FIGHT || card.id == Catalog.PAINT || card.id == Catalog.DUCK || card.id == Catalog.HOOPS || card.id == Catalog.SPORT -> "game"
            card.id == Catalog.INSTRUMENT -> "instrument"
            card.id == Catalog.MUSE || card.id == Catalog.RELAX || card.id == Catalog.MUSE_LAB -> "headband"
            card.id == Catalog.ENTITY -> "entity"
            card.id == Catalog.LEARN || card.id == Catalog.TYPING -> "learn"
            else -> "scene"
        }
        // Where a start lands: the whole room, one projector, the camera's wall, or only on the wall.
        val placement = when {
            card.action == Tiles.Action.SYSTEM || card.action == Tiles.Action.DISCOVER -> "wall"
            card.action == Tiles.Action.APP_SLOT || card.action == Tiles.Action.ADD_APP || card.action == Tiles.Action.VIDEO -> "projector"
            card.id == Catalog.PONG || card.id == Catalog.FIGHT || card.id == Catalog.PAINT || card.id == Catalog.DUCK || card.id == Catalog.HOOPS || card.id == Catalog.SPORT -> "camera"
            card.id == Catalog.MUSE || card.id == Catalog.RELAX || card.id == Catalog.MUSE_LAB || card.id == Catalog.ENTITY || card.id == Catalog.LEARN || card.id == Catalog.TYPING -> "wall"
            else -> "room"
        }
        return Json.obj(
            "id" to card.id, "mood" to mood, "index" to index,
            "label" to card.label, "hint" to card.hint, "kind" to kind, "placement" to placement,
            "icon" to ((card.art as? io.github.bogdanr.polyorama.agent.launcher.Art.Line)?.icon?.name?.lowercase() ?: "real"),
            "off" to card.off, "reason" to if (card.off) card.hint else null,
            "running" to (card.id == running),
            // Adult lock plan v3: the 18+ badge (the item is listed only while unlocked).
            "r18" to (kind == "scene" && AdultLabels.labelled(AdultLabels.scene(card.id))),
            "slot" to (if (card.slot >= 0) card.slot else null),
            "settings" to def?.settings?.mapIndexed { i, s -> settingJson(words, def, s, s.options[params.getOrElse(i) { s.default }]) },
        )
    }

    /** The room's favourites, merged with the music visuals' own (core `Favourites`). */
    private fun favouritesList(): List<String> =
        Favourites.merged(Favourites.parse(svc.settings.effective("favourites")), MusicLibrary.favs(svc))

    /**
     * Favourites (phone UI plan v5): `GET /api/favourites` = refs, newest first;
     * `POST /api/favourites?ref=item:<id>|art:<slot>|visual:<file>&on=0|1`. A visual also goes in
     * or out of `music_favs`, so the wall's music "favourites" group stays the same list.
     */
    private fun favourites(m: String, q: Map<String, String>, caller: String?): Reply {
        if (m == "GET") return ok("favourites" to favouritesList())
        if (m != "POST") return err("405 Method Not Allowed", "GET or POST")
        val ref = q["ref"].orEmpty()
        if (!Favourites.valid(ref)) return bad("ref=item:<id>|art:<slot>|visual:<file>")
        val on = q["on"] != "0"
        val who = caller ?: "api"
        if (ref.startsWith(Favourites.VISUAL)) {
            val file = ref.removePrefix(Favourites.VISUAL)
            if (on && MusicLibrary.load(svc).visual(file) == null) return bad("no such visual: $file")
            MusicLibrary.setFav(svc, file, on, who)?.let { return bad(it) }
        }
        val order = Favourites.toggle(Favourites.parse(svc.settings.effective("favourites")), ref, on)
        svc.settings.set(mapOf("favourites" to Favourites.format(order)), who).error?.let { return bad(it) }
        AgentLog.add("favourites: ${if (on) "+" else "-"}$ref by $who")
        return ok("ok" to true, "favourites" to favouritesList())
    }

    /** Start a catalogue item (or `app:<pkg>`) on the room; option keys override the remembered settings. */
    private fun catalogStart(q: Map<String, String>, who: String): Reply {
        val id = q["id"]?.takeIf { it.isNotEmpty() } ?: return bad("id=<catalogue id>")
        if (id.startsWith("app:")) return appsLaunch(q + ("package" to id.removePrefix("app:")), who)
        val settings = q.filterKeys { it !in setOf("id", "unit", "token") }
        val r = svc.catalog.start(id, settings, who)
        return if (r.ok) ok("ok" to true, "started" to r.started, "wall" to r.wall)
        else bad(r.error ?: "cannot start $id")
    }

    /** Next/previous item of the running carousel, started quietly. */
    private fun catalogStep(q: Map<String, String>, who: String): Reply {
        val d = when (q["dir"] ?: "next") {
            "next", "1" -> 1
            "prev", "previous", "-1" -> -1
            else -> return bad("dir=next|prev")
        }
        val r = svc.catalog.step(d, who)
        return if (r.ok) ok("ok" to true, "started" to r.started) else bad(r.error ?: "cannot step")
    }

    /** Open an app on one projector (`unit=`), in front of its launcher; the room keeps running. */
    private fun appsLaunch(q: Map<String, String>, who: String): Reply {
        val pkg = q["package"].orEmpty()
        if (pkg.isEmpty()) return bad("package=<pkg>")
        val unit = q["unit"] ?: svc.store.unitId
        if (unit == svc.store.unitId) {
            val r = svc.catalog.launchApp(pkg, who, q["url"], q["at_ms"]?.toLongOrNull() ?: 0L, q["len_ms"]?.toLongOrNull() ?: 0L)
            return if (r.ok) ok("ok" to true, "unit" to unit, "started" to r.started) else bad(r.error ?: "cannot open $pkg")
        }
        return onUnit(unit, "/api/apps/launch?package=${enc(pkg)}" + (q["url"]?.let { "&url=${enc(it)}&at_ms=${q["at_ms"]?.toLongOrNull() ?: 0}&len_ms=${q["len_ms"]?.toLongOrNull() ?: 0}" } ?: ""))
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /**
     * The app in front of one projector goes to another (owner 2026-12-03): this one reads what plays
     * and where, the other opens the app on it, then this one's launcher comes back. An app whose
     * link we don't know (or that plays nothing) just opens there.
     */
    private fun appsMove(q: Map<String, String>, who: String): Reply {
        val to = q["to"]?.takeIf { it.isNotEmpty() } ?: return bad("to=<unit>")
        val from = q["unit"] ?: svc.store.unitId
        if (from == to) return bad("it is already there")
        if (from != svc.store.unitId) return onUnit(from, "/api/apps/move?to=${enc(to)}")
        val pkg = CatalogRunner.lastApp
        if (pkg.isEmpty() || !svc.appFronts.foreign) return err("409 Conflict", "no app is in front of this projector")
        val addr = svc.store.addrOf(to) ?: return err("404 Not Found", "no such unit: $to")
        val s = svc.media.list().firstOrNull { it.pkg == pkg }
        if (s?.playing == true) svc.media.send("pause", pkg)
        val move = io.github.bogdanr.polyorama.core.apps.AppMove
        // YouTube here names the title and the channel only: the video is looked up by them.
        var lenMs = 0L
        var advert = false
        val link = s?.let { move.link(pkg, it.hints, it.posNow(), it.durationMs)
            ?: run {
                val came = svc.appFronts.came?.takeIf { c -> c.pkg == pkg }
                // An advert may play under its own name: then the video is the one this app was opened on here.
                val v = (if (pkg == move.YOUTUBE_TV || pkg == move.YOUTUBE) io.github.bogdanr.polyorama.agent.apps.VideoFinder.youtube(it.title, it.artist) else null)
                    ?: came?.video ?: return@run null
                lenMs = v.lengthMs
                // During an advert nobody says where the video itself is: it goes on from where it
                // came here, when it did, else from the start.
                advert = if (lenMs > 0) move.advert(it.durationMs, lenMs) else v === came?.video
                val back = came?.takeIf { c -> c.video.id == v.id }?.atMs ?: 0L
                if (advert) move.link(pkg, listOf(v.id), if (back > 0) back + move.BACK_MS else 0, 0)
                else move.link(pkg, listOf(v.id), it.posNow(), it.durationMs)
            } }
        val atMs = link?.let { move.startMs(it) } ?: 0L
        val r = Peers.request(addr, "POST", "/api/apps/launch?package=${enc(pkg)}" + (link?.let { "&url=${enc(it)}&at_ms=$atMs&len_ms=$lenMs" } ?: ""), timeoutMs = 6000)
        if (r.code != 200) {
            if (s?.playing == true) svc.media.send("play", pkg) // it stays here: carry on
            return peerReply(r)
        }
        val label = CatalogRunner.lastAppLabel.ifEmpty { pkg }
        svc.appFronts.back("moved")
        AgentLog.add("apps: $label moved to projector ${(svc.store.member(to)?.wall ?: -1) + 1} by $who${link?.let { " ($it)" + (if (advert) ", an advert was playing: from ${atMs / 1000} s" else "") } ?: ", not resumed: " + (if (s == null) "nothing was playing" else "could not tell which video plays")}")
        return ok("ok" to true, "from" to from, "to" to to, "package" to pkg, "resumed" to (link != null), "link" to link,
            "at_s" to atMs / 1000, "advert" to advert)
    }

    /** Bring a projector's launcher back in front (the room content again). */
    private fun appsClose(q: Map<String, String>, who: String): Reply {
        val unit = q["unit"] ?: svc.store.unitId
        if (unit == svc.store.unitId) {
            val r = svc.catalog.closeApp(who)
            return if (r.ok) ok("ok" to true, "unit" to unit) else bad(r.error ?: "cannot close")
        }
        return onUnit(unit, "/api/apps/close")
    }

    /** Forward structured room edits in the body, preserving upstream validation/conflicts. */
    private fun postToUnit(unit: String, path: String, args: Map<String, String>): Reply {
        val addr = svc.store.addrOf(unit) ?: return err("404 Not Found", "no such unit: $unit")
        return peerReply(Peers.request(addr, "POST", path, timeoutMs = 4000,
            body = qForRelay(args).toByteArray(Charsets.UTF_8)))
    }

    private fun peerReply(r: Peers.Resp): Reply = if (r.code < 0) err("502 Bad Gateway", "projector unreachable: ${r.text}")
        else Reply("${r.code} Upstream", r.body, r.type)

    /** A signed POST to another wall, answered as that wall answered. */
    private fun onUnit(unit: String, target: String): Reply {
        val addr = svc.store.addrOf(unit) ?: return err("404 Not Found", "no such unit: $unit")
        val r = Peers.request(addr, "POST", target, timeoutMs = 4000)
        return peerReply(r)
    }

    /** A signed GET to another wall, answered as that wall answered. */
    private fun fromUnit(unit: String, target: String): Reply {
        val addr = svc.store.addrOf(unit) ?: return err("404 Not Found", "no such unit: $unit")
        val r = Peers.request(addr, "GET", target, timeoutMs = 4000)
        return peerReply(r)
    }

    /**
     * What plays on this projector, for the phone's Now tab and the web UI (S1.8). `unit=` asks
     * another wall. `access: false` means the media-control (notification listener) access is off:
     * the phone hides the buttons instead of showing dead ones.
     */
    private fun mediaJson(q: Map<String, String>): Reply {
        q["unit"]?.takeIf { it != svc.store.unitId }?.let { return fromUnit(it, "/api/media") }
        val m = svc.media
        val sessions = m.list().map { s ->
            Json.obj(
                "package" to s.pkg, "app" to s.app, "title" to s.title, "artist" to s.artist,
                "playing" to s.playing, "pos_ms" to s.posNow(), "dur_ms" to s.durationMs,
                "can_next" to s.canNext, "can_prev" to s.canPrev,
                // What another projector would open to carry on from here (a move), when we can tell.
                "link" to io.github.bogdanr.polyorama.core.apps.AppMove.link(s.pkg, s.hints, s.posNow(), s.durationMs),
                "meta" to s.meta,
            )
        }
        return ok(Json.write(Json.obj(
            "unit" to svc.store.unitId, "wall" to svc.cluster.prefs.wall,
            "access" to m.access(), "sessions" to sessions,
        )) + "\n")
    }

    /** One transport button on this projector's session (`unit=` sends it to another wall). */
    private fun mediaAction(q: Map<String, String>, who: String): Reply {
        val action = q["action"]?.lowercase() ?: return bad("action=${Media.ACTIONS.joinToString("|")}")
        if (action !in Media.ACTIONS) return bad("action=${Media.ACTIONS.joinToString("|")}")
        val pkg = q["package"]
        q["unit"]?.takeIf { it != svc.store.unitId }?.let { unit ->
            val target = "/api/media?action=$action" + (pkg?.let { "&package=${java.net.URLEncoder.encode(it, "UTF-8")}" } ?: "")
            return onUnit(unit, target)
        }
        if (!svc.media.access()) return err("409 Conflict", "no media control access on this unit")
        val sent = svc.media.send(action, pkg)
        return if (sent) ok("ok" to true, "action" to action) else err("404 Not Found", "nothing is playing")
    }

    /** The room as the phone's projector rail needs it: one row per wall, its colour, lamp and apps. */
    private fun roomJson(): Json.Obj {
        val c = svc.cluster
        val v = c.view()
        val me = svc.store.unitId
        val members = (listOfNotNull(svc.store.member(me)) + svc.store.others()).filter { it.room == svc.room.myRoom() }.sortedBy { it.wall }
        val units = members.map { m ->
            val here = m.unitId == me
            val lamp = if (here) Json.write(svc.lamp.json()) else svc.memberView.state(m.unitId)["lamp"]
            Json.obj(
                "unit" to m.unitId, "name" to m.name, "wall" to m.wall,
                // Its cameras (camera-aware CH1): what Settings › Cameras and the live view can offer for it.
                "cams" to (if (here) svc.store.myCams() else m.cams).sorted(),
                "accent" to String.format(Locale.ROOT, "#%06x", 0xFFFFFF and Design.wall(m.wall)),
                // The launchers' own greetings alone called a floor projector offline while it was dark for want of a
                // picture (owner 2026-12-28): a member the home hears from is there.
                "online" to (here || m.wall in v.live || svc.store.online(m.unitId)),
                "active" to (m.wall == v.active), "target" to (m.wall == v.state.target),
                "lamp" to lamp?.let { Json.Raw(it) },
                "apps" to (if (here) c.prefs.row.size else null),
                // The launcher is in front (not an app, Pong or the music screen): per wall, because an
                // app opens on one projector while the room content keeps running on the others.
                "front" to (if (here) HomeActivity.current != null else frontOf(svc.memberView.state(m.unitId)["launcher"])),
                // The app in front of that wall's launcher ("Plex on projector 2"), or empty.
                "app" to (if (here) CatalogRunner.lastApp else appOf(svc.memberView.state(m.unitId)["launcher"])),
                "app_label" to (if (here) CatalogRunner.lastAppLabel else appLabelOf(svc.memberView.state(m.unitId)["launcher"])),
            )
        }
        return Json.obj(
            "unit" to me, "wall" to c.prefs.wall,
            "clustered" to v.clustered, "active" to v.active, "target" to v.state.target,
            "running" to (if(svc.instrument.active)Catalog.INSTRUMENT else Nav.runningId(v.state)), "overlay" to v.state.overlay.name.lowercase(),
            "menu" to v.state.menu,
            "units" to units,
        )
    }

    /**
     * Whether a peer's launcher is in front, from its cached `/api/launcher` event (null = unknown,
     * a peer on an older build or one that never answered). Our own writer's format, so a plain match.
     */
    private fun frontOf(launcher: String?): Boolean? =
        launcher?.let { Regex("\"front\":(true|false)").find(it)?.groupValues?.get(1)?.toBoolean() }

    /** The app a peer's launcher has in front, from its cached `/api/launcher` event ("" = none). */
    private fun appOf(launcher: String?): String =
        launcher?.let { Regex("\"app\":\"([^\"]*)\"").find(it)?.groupValues?.get(1) } ?: ""

    private fun appLabelOf(launcher: String?): String =
        launcher?.let { Regex("\"app_label\":\"([^\"]*)\"").find(it)?.groupValues?.get(1) } ?: ""

    /**
     * One remote key, as if the target wall's IR receiver heard it (the phone's Remote tab).
     * Only the active wall applies a press, so when the remote points at another wall the key is
     * relayed there (signed, one hop) instead of being dropped here.
     */
    private fun remoteKey(q: Map<String, String>): Reply {
        val k = Key.values().firstOrNull { it.name.equals(q["key"], ignoreCase = true) }
            ?: return bad("key=${Key.values().joinToString("|") { it.name.lowercase() }}")
        val repeat = q["repeat"]?.toIntOrNull()?.coerceIn(0, 20) ?: 0
        val long = q["long"] == "1" || q["long"] == "true"
        // who pressed (lessons, SMC-PAD plan PD8): a relayed key says it (`src`), else it is the phone's
        val input = io.github.bogdanr.polyorama.core.tutorial.Input.parse(q["src"]) ?: io.github.bogdanr.polyorama.core.tutorial.Input.PHONE
        return pressAt(svc.cluster.view().state.target, k, repeat, long, wait = false, input = input)
    }

    /**
     * Phone keys for another wall, in order, off the request (snappy plan v1): the phone gets its
     * answer at once instead of after a second network hop (p50 110–170 ms, p95 up to 560 ms when
     * the target wall was on slow Wi-Fi).
     */
    private val keyRelay = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "key-relay").apply { isDaemon = true } }

    /**
     * A key from a game pad on this projector (Controller Live plan, CL7): the pad is the room's
     * remote, so its key goes to the wall the remote commands now, like the phone's. Blocking (a peer
     * call): off the key thread. Null when it went, else the failed call's status.
     */
    fun padKey(k: Key, repeat: Int, long: Boolean,
               input: io.github.bogdanr.polyorama.core.tutorial.Input = io.github.bogdanr.polyorama.core.tutorial.Input.PAD): String? =
        pressAt(padWall(), k, repeat, long, input = input).status.takeUnless { it.startsWith("200") }

    /**
     * A key from this projector's pad pressed on this wall, whatever wall the remote commands (PD9: `<` held while VMS-1 or
     * the synth plays here: Home is this wall's). Blocking. Null when it went, else its status.
     */
    fun hereKey(k: Key, input: io.github.bogdanr.polyorama.core.tutorial.Input = io.github.bogdanr.polyorama.core.tutorial.Input.PAD): String? =
        pressAt(svc.cluster.prefs.wall, k, 0, false, input = input).status.takeUnless { it.startsWith("200") }

    /**
     * Where the pad's keys go: the wall the remote commands; but while this wall is dark for a video on another one (VD1),
     * that wall, whatever this wall's view of the remote says (owner 2026-12-04 21:45: YouTube on wall 3, p1 holding the
     * pad and dark for it, every press lost: "It worked for a few seconds then after 1 minute break it stopped working").
     */
    fun padWall(): Int {
        val active = svc.cluster.view().active
        val video = svc.lamp.videoDarkWall
        return if (video >= 0 && video != svc.cluster.prefs.wall) video else active
    }

    /** The unit of the wall the remote commands when that is another wall of this room; null = this one (or nobody). */
    fun activeUnit(): String? {
        val active = padWall()
        if (active < 0 || active == svc.cluster.prefs.wall) return null
        return svc.store.members().firstOrNull { it.wall == active && it.room == svc.room.myRoom() }?.unitId?.takeIf { it != svc.store.unitId }
    }

    /**
     * A signed POST to the wall the remote commands (the pad's chip and quick menu show where its keys go, SMC-PAD plan
     * PD2). Blocking: off the MIDI thread. Null = that wall is this one; false = it did not take it (an older build).
     */
    fun onWall(wall: Int, path: String): Boolean? {
        if (wall < 0 || wall == svc.cluster.prefs.wall) return null
        val unit = svc.store.members().firstOrNull { it.wall == wall && it.room == svc.room.myRoom() }?.unitId?.takeIf { it != svc.store.unitId }
            ?: return null
        return onUnit(unit, path).status.startsWith("200")
    }

    fun onActive(path: String): Boolean? {
        val unit = activeUnit() ?: return null
        return onUnit(unit, path).status.startsWith("200")
    }

    private fun pressAt(target: Int, k: Key, repeat: Int, long: Boolean, wait: Boolean = true,
                        input: io.github.bogdanr.polyorama.core.tutorial.Input = io.github.bogdanr.polyorama.core.tutorial.Input.PHONE): Reply {
        val here = svc.cluster.prefs.wall
        if (target >= 0 && target != here) {
            val unit = svc.store.members().firstOrNull { it.wall == target && it.room == svc.room.myRoom() }?.unitId
            if (unit != null && unit != svc.store.unitId) {
                val path = "/api/remote/key?key=${k.name.lowercase()}&repeat=$repeat&long=${if (long) 1 else 0}&src=${input.id}"
                if (!wait) {
                    keyRelay.execute {
                        val r = onUnit(unit, path)
                        if (!r.status.startsWith("200")) AgentLog.add("keys: phone ${k.name.lowercase()} to wall ${target + 1}: ${r.status}")
                    }
                    return ok("ok" to true, "key" to k.name.lowercase(), "wall" to target, "relayed" to true)
                }
                val r = onUnit(unit, path)
                return if (r.status.startsWith("200")) ok("ok" to true, "key" to k.name.lowercase(), "wall" to target) else r
            }
        }
        // the pad's help (PD8): Back closes it, OK held starts its lesson
        if (svc.midi.helpKey(k, repeat, held = false)) return ok("ok" to true, "key" to k.name.lowercase(), "wall" to here, "help" to true)
        // a lesson's offer takes its OK; every key is a lesson's event (SMC-PAD plan PD8)
        if (svc.tutorialOrNull?.key(k, repeat, input) == true) return ok("ok" to true, "key" to k.name.lowercase(), "wall" to here, "lesson" to true)
        // A wall screen other than the launcher is in front (Settings, Room, Kinect, Light,
        // Music, app picker): it gets the key, not the launcher's reducer behind it.
        if (KeyBus.press(k)) return ok("ok" to true, "key" to k.name.lowercase(), "wall" to here, "screen" to "wall")
        // Menu aimed at a wall with an app in front (the phone's "Open the menu on this wall"): the menu is
        // the launcher's, so the app gives way. A menu already open there (or an app the active wall
        // opened, which takes no key but Home) needs no press: one more Menu would open Settings.
        if (k == Key.MENU && repeat == 0 && svc.appFronts.foreign) {
            val st = svc.cluster.view().state
            if (st.menu || st.overlay == io.github.bogdanr.polyorama.core.remote.Overlay.EXTERNAL) {
                svc.appFronts.back("menu")
                return ok("ok" to true, "key" to "menu", "wall" to here, "screen" to "launcher")
            }
        }
        // The other keys go into the app in front, as this projector's own remote's do (rooted walls).
        if (k != Key.HOME && k != Key.MENU && svc.appFronts.key(k)) return ok("ok" to true, "key" to k.name.lowercase(), "wall" to here, "screen" to "app")
        // Another app in front: Home brings the launcher back (its HOME intent is the press), as the remote's does.
        if (k == Key.HOME && HomeActivity.current == null) {
            svc.startActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
                .setPackage(svc.packageName).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            return ok("ok" to true, "key" to "home", "wall" to here, "screen" to "launcher")
        }
        // The pad's (and a relayed DualShock's) arrows, OK, Back and play/pause go into that app, as this projector's own
        // remote's do (SMC-PAD plan PD2). The phone's keys keep their old way (lane app-front has its own for them).
        if (input != io.github.bogdanr.polyorama.core.tutorial.Input.PHONE && io.github.bogdanr.polyorama.agent.apps.AppKeys.press(k))
            return ok("ok" to true, "key" to k.name.lowercase(), "wall" to here, "screen" to "app")
        svc.cluster.local(k, repeat, long)
        return ok("ok" to true, "key" to k.name.lowercase(), "wall" to here)
    }

    /** Move the remote to a wall without opening the menu there (the phone's projector rail). */
    private fun remoteTarget(q: Map<String, String>): Reply {
        val w = q["wall"]?.toIntOrNull() ?: return bad("wall=<projector number, 0-based>")
        svc.cluster.quietTarget(w)
        return ok("ok" to true, "target" to w)
    }

    private fun history(minutes: Int): Reply {
        val s = svc.telemetry.history.series(minutes, trim = true)
        // now_ms on the history's own clock (the agent's NTP clock), so a browser with a wrong clock can line units up.
        val now = svc.clock.showNs(System.nanoTime())?.div(1_000_000) ?: System.currentTimeMillis()
        val pairs = mutableListOf<Pair<String, Any?>>("start_ms" to s.startMs, "step_ms" to s.bucketMs, "now_ms" to now)
        Telemetry.CHANNELS.forEachIndexed { i, name -> pairs += name to s.values[i].map { Json.round1(it) } }
        return ok(Json.write(Json.obj(pairs)) + "\n")
    }

    /** [Scenes.all] without the 18+ ones while locked (adult lock plan v3). */
    private fun visibleScenes() = Scenes.all.filter { !it.r18 || svc.adult.unlocked }

    private val SCENE_HOST_KEYS = listOf("flora_jungle_mix", "picture_h_cm")

    private fun scenePictures(): List<Pair<String, Any?>> {
        val room = svc.roomOrNull ?: return emptyList()
        return try {
            room.placedUnits().mapNotNull { u ->
                room.placement(u, withMesh = false)?.let { p ->
                    u to Json.obj("x0" to p.x0, "span" to p.span, "total" to p.total, "hero" to p.hero,
                        "hero_span" to p.heroSpan, "index" to p.index, "count" to p.count, "surface" to p.surface.id)
                }
            }
        } catch (e: Exception) { emptyList() }
    }

    private fun scene(): String {
        val s = svc.cluster.view().state
        val d = Scenes.byId(s.scene)
        return Json.of(
            "running" to (s.overlay == Overlay.SCENE && d != null),
            "scene" to s.scene,
            "seed" to s.seed,
            "t0_ms" to s.sceneT0,
            "settings" to (d?.let { def -> Json.obj(def.settings.map { it.key to def.option(s.params, it.key) }) }),
            // Each setting in the wall's words with its options (the web's glasses calibration picks pages from it).
            "described" to (d?.takeIf { s.overlay == Overlay.SCENE }?.let { def -> def.settings.map { settingJson(svc, def, it, def.option(s.params, it.key)) } }),
            "strip" to s.strip,
            // The cluster settings the shared drawers read (SceneHost.setting): the phone's player
            // draws with the room's own (plan phone-ui v5 round 2).
            "host" to Json.obj(SCENE_HOST_KEYS.map { k -> k to svc.settings.effective(k) }),
            // Where each unit's picture sits in the world (room plan v7): the phone draws a wall
            // the way that wall does. Missing = today's equal slices.
            "pictures" to Json.obj(scenePictures()),
            "scenes" to visibleScenes().joinToString(",") { it.id },
            "render" to Json.obj(
                "fps" to fmt1(SceneStats.fps),
                "target_fps" to SceneStats.targetFps,
                "draw_ms" to fmt2(SceneStats.drawMs),
                "frames" to SceneStats.frames,
                "objects" to SceneStats.drawn,
                "surface" to SceneStats.surface,
                "soc_c" to SceneStats.socC,
                "gl" to SceneStats.gl,
                "error" to SceneStats.error,
            ),
            "audio" to Json.obj(SceneAudio.stats()),
            "gallery" to (if (s.scene == "gallery" || io.github.bogdanr.polyorama.agent.scene.ScenePreview.active(svc.showMs())?.def?.id == "gallery") Json.obj(io.github.bogdanr.polyorama.agent.scene.GalleryStats.json()) else null),
        )
    }

    /** Values by option key (`boldness=curious`, `count=3`) or index; unknown keys are refused. */
    private fun setScene(q: Map<String, String>): Reply {
        val c = svc.cluster
        if (q["stop"] == "1") { c.stopScene(); return ok(scene()) }
        val cur = c.view().state
        val id = q["id"]
        if (q["if_scene"] != null && (q["if_scene"] != cur.scene || cur.overlay != Overlay.SCENE))
            return err("409 Conflict", "The running content changed; reopen its details")
        val d = Scenes.byId(id ?: cur.scene) ?: return bad("id=${visibleScenes().joinToString("|") { it.id }}")
        if (d.r18 && !svc.adult.unlocked) return err("403 Forbidden", AdultGate.LOCKED)
        val prefs = ScenePrefs(svc)
        val params = (if (id == null) d.normalize(cur.params) else prefs.params(d)).toMutableList()
        for ((k, v) in q) {
            if (k == "id" || k == "seed" || k == "token" || k == "if_scene") continue
            if (d.dropped(k)) continue
            val i = d.index(k)
            if (i < 0) return bad("$k: settings are ${d.settings.joinToString(",") { it.key }}")
            val opts = d.settings[i].options
            params[i] = opts.indexOf(v).takeIf { it >= 0 } ?: v.toIntOrNull()?.takeIf { it in opts.indices }
                ?: return bad("$k=${opts.joinToString("|")}")
        }
        if (!svc.adult.unlocked && Scenes.hiddenNow(d, params)) return err("403 Forbidden", AdultGate.LOCKED)
        if (id != null) {
            val seed = q["seed"]?.let { it.toLongOrNull() ?: return bad("seed=number") } ?: (java.util.Random().nextLong() and 0xFFFF_FFFFL)
            if (!c.startScene(d, params, seed)) return err("403 Forbidden", AdultGate.LOCKED)
            // A trial on this wall covers the shared scene: a deliberate start (web UI, HA) ends it,
            // otherwise the wall keeps showing the trial and the switch looks ignored (owner 2026-10-19).
            io.github.bogdanr.polyorama.agent.scene.ScenePreview.stop()
        } else {
            if (cur.scene != d.id) return bad("no scene: start one with id=")
            if (!c.setSceneParams(d, params)) return err("403 Forbidden", AdultGate.LOCKED)
        }
        return ok(scene())
    }

    private fun sceneTrial(): String {
        val t = io.github.bogdanr.polyorama.agent.scene.ScenePreview.active(svc.showMs())
        return Json.of(
            "active" to (t != null),
            "scene" to t?.def?.id,
            "left_s" to t?.let { (it.untilMs - svc.showMs()) / 1000 },
            "settings" to t?.let { tr -> Json.obj(*tr.def.settings.mapIndexed { i, s -> s.key to s.options[tr.params[i]] }.toTypedArray()) },
        )
    }

    /**
     * `GET /api/scene/frame?id=<scene>&t=<show s>&seed=&w=&h=&lead=<s>&wall=&walls=&surface=&<setting>=<value>`
     * (`bench=<frames>`: no picture but how long each of that many frames took to draw, JSON):
     * one frame of a scene drawn offscreen in the lab (PNG), one wall alone (or wall `wall` of a
     * room of `walls` equal slices, 0-based: a scene's view from each wall; `surface=ceiling|floor`:
     * a projector aimed there, over the middle of the room; `unit=<id>`: as that unit of this room
     * shows it, its real place and view, so a whole room can be looked at from one unit). Any moment of its
     * timeline (an eruption at second 40 of its cycle), the lamp on or off, nothing on the wall
     * changes and nothing is saved. For looking at scenes from a desk (agents, the owner).
     */
    private fun sceneFrame(q: Map<String, String>): Reply {
        val d = Scenes.byId(q["id"].orEmpty()) ?: return bad("id=<scene>")
        if (d.r18) return err("403 Forbidden", AdultGate.LOCKED)
        val params = ScenePrefs(svc).params(d).toMutableList()
        for ((k, v) in q) {
            if (k in setOf("id", "seed", "token", "t", "w", "h", "lead", "wall", "walls", "surface", "bench", "unit", "cue", "cue_at", "cue_value")) continue
            if (Scenes.isVms(d.id) && k in setOf("station", "note", "ms", "up", "voice", "accent", "play", "focus", "step", "rec", "motion", "role")) continue
            if (d.dropped(k) || (d.id == Scenes.WINDOWS.id && k in setOf("panes", "open", "lost"))) continue
            val i = d.index(k)
            if (i < 0) return bad("$k: settings are ${d.settings.joinToString(",") { it.key }}")
            val opts = d.settings[i].options
            params[i] = opts.indexOf(v).takeIf { it >= 0 } ?: v.toIntOrNull()?.takeIf { it in opts.indices }
                ?: return bad("$k=${opts.joinToString("|")}")
        }
        val lab = io.github.bogdanr.polyorama.agent.mood.MoodLab.start(svc)
        // Ferestre: these windows (this wall's without them), this far open; the streams start with the first frame asked for.
        if (d.id == Scenes.WINDOWS.id) io.github.bogdanr.polyorama.agent.windows.WindowsDraw.labView(q["panes"], q["open"]?.toDoubleOrNull() ?: 0.0, q["lost"]?.toDoubleOrNull() ?: 0.0)
        // VMS-1: a test frame of one picture with its sound going, silently (VmsHost.demo lists the keys).
        // (always through VmsHost.demo: it also holds the place the frame is drawn for, so the wall's own picture is not disturbed)
        val vms = Scenes.isVms(d.id)
        if (vms) io.github.bogdanr.polyorama.agent.vms.VmsHost.demo(q)
        // A Snow Globe cue at scene second cue_at (what the pad or the Kinect would send): cue=shake&cue_at=20.
        val pace = io.github.bogdanr.polyorama.core.snowglobe.SnowGlobe.Cue.of(q["cue"].orEmpty())?.let { c ->
            io.github.bogdanr.polyorama.core.scene.PaceAnchor(((q["cue_at"]?.toDoubleOrNull() ?: 1.0).coerceAtLeast(0.001) * 1000).toLong(),
                c.code.toLong(), q["cue_value"]?.toIntOrNull()?.coerceIn(0, 1000) ?: 0)
        } ?: io.github.bogdanr.polyorama.core.scene.PaceAnchor()
        val bench = q["bench"]?.toIntOrNull()
        if (bench != null) {
            // bench=<frames>: time that many frames at 30 a second from t, at the wall's own size, the lamp on or off
            val b = lab.sceneBench(d, params, q["t"]?.toDoubleOrNull() ?: 10.0, q["seed"]?.toLongOrNull() ?: 7L,
                q["w"]?.toIntOrNull() ?: 1920, q["h"]?.toIntOrNull() ?: 1080, bench.coerceIn(5, 600),
                (q["walls"]?.toIntOrNull() ?: 1).coerceIn(1, 8).let { n -> (q["wall"]?.toIntOrNull() ?: 0).coerceIn(0, n - 1) },
                (q["walls"]?.toIntOrNull() ?: 1).coerceIn(1, 8),
                io.github.bogdanr.polyorama.core.room.Kind.values().firstOrNull { it.id == q["surface"] } ?: io.github.bogdanr.polyorama.core.room.Kind.WALL,
                q["unit"], pace)
            return b.fold({ ok(Json.write(it) + "\n") }, { err("422 Unprocessable Entity", it.message ?: "could not draw") })
        }
        val r = lab.sceneFrame(d, params, q["t"]?.toDoubleOrNull() ?: 10.0, q["seed"]?.toLongOrNull() ?: 7L,
            q["w"]?.toIntOrNull() ?: 1280, q["h"]?.toIntOrNull() ?: 720, q["lead"]?.toDoubleOrNull() ?: 0.0,
            (q["walls"]?.toIntOrNull() ?: 1).coerceIn(1, 8).let { n -> (q["wall"]?.toIntOrNull() ?: 0).coerceIn(0, n - 1) },
            (q["walls"]?.toIntOrNull() ?: 1).coerceIn(1, 8),
            io.github.bogdanr.polyorama.core.room.Kind.values().firstOrNull { it.id == q["surface"] } ?: io.github.bogdanr.polyorama.core.room.Kind.WALL,
            q["unit"], pace)
        if (vms) io.github.bogdanr.polyorama.agent.vms.VmsHost.demoEnd()
        return r.fold({ Reply("200 OK", it, "image/png") }, { err("422 Unprocessable Entity", it.message ?: "could not draw") })
    }

    /**
     * `POST /api/scene/trial?id=<scene>&<setting>=<value>&ttl=<s>`: show a scene on this wall
     * only, over whatever runs, for `ttl` seconds (default 600, max 14400), without changing the
     * cluster state (the other units keep what they show). `stop=1` ends it. For tests on one unit.
     * `solo=1` lays it out for this wall alone instead of its slice of the room (the Moon or the
     * Sun on this wall, to look at it here).
     */
    private fun setSceneTrial(q: Map<String, String>): Reply {
        val preview = io.github.bogdanr.polyorama.agent.scene.ScenePreview
        if (q["stop"] == "1") {
            preview.stop()
            HomeActivity.current?.sceneTrialChanged()
            return ok(sceneTrial())
        }
        val home = HomeActivity.current ?: return err("409 Conflict", "launcher not in front")
        val d = Scenes.byId(q["id"].orEmpty()) ?: return bad("id=${visibleScenes().joinToString("|") { it.id }}")
        if (d.r18 && !svc.adult.unlocked) return err("403 Forbidden", AdultGate.LOCKED)
        // Music visuals have their own screen (M1.2), not a SceneView picture to try out.
        if (d == Scenes.MUSIC) return bad("music has no trial: start it with POST /api/scene")
        val params = ScenePrefs(svc).params(d).toMutableList()
        for ((k, v) in q) {
            if (k in setOf("id", "seed", "token", "ttl", "solo")) continue
            if (d.dropped(k)) continue
            val i = d.index(k)
            if (i < 0) return bad("$k: settings are ${d.settings.joinToString(",") { it.key }}")
            val opts = d.settings[i].options
            params[i] = opts.indexOf(v).takeIf { it >= 0 } ?: v.toIntOrNull()?.takeIf { it in opts.indices }
                ?: return bad("$k=${opts.joinToString("|")}")
        }
        val seed = q["seed"]?.let { it.toLongOrNull() ?: return bad("seed=number") } ?: (java.util.Random().nextLong() and 0xFFFF_FFFFL)
        if (!svc.adult.unlocked && Scenes.hiddenNow(d, params)) return err("403 Forbidden", AdultGate.LOCKED)
        val ttl = (q["ttl"]?.toLongOrNull() ?: 600L).coerceIn(5L, 14_400L)
        preview.start(d, params, ScenePrefs(svc).seedFor(d, seed), svc.showMs(), ttl * 1000)
        preview.solo = q["solo"] == "1"
        home.sceneTrialChanged()
        AgentLog.add("scene trial '${d.id}' on this wall (${ttl}s)")
        return ok(sceneTrial())
    }

    // ---- The projector as a lamp (plan light-fixtures v3) ---------------------------------------

    private fun light(): String {
        val l = svc.cluster.view().state.light
        return Json.of(
            "on" to l.on,
            "brightness" to l.brightness,
            "rgb" to l.rgb,
            "color_temp_k" to l.colorTempK,
            "mask" to l.mask,
            "fade_ms" to l.fadeMs,
            "transition" to l.transition.name.lowercase(),
            "content" to l.content,
            // The flood's soft edge (% of the shorter side), a cluster setting: for the previews.
            "edge" to (svc.settings.effective(Masks.EDGE_KEY)?.toIntOrNull() ?: Masks.EDGE_DEFAULT),
            "masks" to Masks.all.map {
                Json.obj("id" to it.id, "name" to it.name, "kind" to it.kind.name.lowercase(), "animated" to it.animated)
            },
            "transitions" to Transition.values().map { it.name.lowercase() },
            "max_fade_ms" to Transition.MAX_FADE_MS,
            "scenes" to visibleScenes().filter { it.canBeLight }.map { it.id },
        )
    }

    private fun setLight(q: Map<String, String>): Reply {
        val cur = svc.cluster.view().state.light
        val on = q["on"]?.let { it == "1" || it.equals("true", ignoreCase = true) } ?: cur.on
        val brightness = q["brightness"]?.toIntOrNull() ?: cur.brightness
        val rgb = q["rgb"]?.let { parseColor(it) ?: return bad("rgb=0xRRGGBB or decimal") } ?: cur.rgb
        val temp = q["temp"]?.toIntOrNull() ?: q["color_temp_k"]?.toIntOrNull() ?: cur.colorTempK
        val mask = q["mask"] ?: cur.mask
        if (Masks.byId(mask) == null) return bad("mask=${Masks.all.joinToString("|") { it.id }}")
        val fade = q["fade"]?.toIntOrNull() ?: q["fade_ms"]?.toIntOrNull() ?: cur.fadeMs
        val transition = q["transition"]?.let {
            Transition.byName(it) ?: return bad("transition=${Transition.values().joinToString("|") { t -> t.name.lowercase() }}")
        } ?: cur.transition
        val content = q["content"] ?: cur.content
        if (content.isNotEmpty() && Scenes.byId(content)?.canBeLight != true) {
            return bad("content= or a light-capable scene (${visibleScenes().filter { it.canBeLight }.joinToString("|") { it.id }})")
        }
        if (q["content"] != null && content.isNotEmpty() && AdultLabels.sceneHidden(content)) return err("403 Forbidden", AdultGate.LOCKED)
        // replay=1: the entrance plays again on every wall (the web's ▶, to see it on the walls).
        svc.cluster.setLight(LightState(on, brightness, rgb, temp, mask, fade, transition, content).normalized(), replay = q["replay"] == "1")
        // The light is the lamps (lamp plan 2026-10-18): on lights every wall, off turns every lamp
        // off (a black wall would burn the lamp for nothing). Only on a change, not on every dim.
        val lampAction = when {
            on && (!cur.on || !svc.lamp.lit) -> Actions.WAKE
            !on && cur.on -> Actions.STANDBY
            else -> null
        }
        if (lampAction != null) svc.actions.runAll(Actions.resolve(lampAction, emptyMap()).first!!, exempt = true, who = "light", only = svc.room.units().toSet())
        return ok(light())
    }

    // ---- Light shapes on trial (plan light-shapes v2, S2): this wall only, never replicated ----

    /** The trial, its compile result and the frame cost measured while it runs. */
    private fun shapeTrial(): String {
        val t = ShapePreview.active(svc.showMs())
        val compiled = t != null && ShapePreview.compiledGen == t.gen
        return Json.of(
            "active" to (t != null),
            "gen" to t?.gen,
            "name" to t?.name,
            "fps" to t?.fps,
            "scale" to t?.scale,
            "compiled" to (compiled && ShapePreview.error.isEmpty()),
            "pending" to (t != null && !compiled),
            "error" to ShapePreview.error,
            "remaining_s" to t?.let { ((it.untilMs - svc.showMs()) / 1000).coerceAtLeast(0) },
            "draw_ms" to fmt2(SceneStats.drawMs),
            "draw_max_ms" to fmt2(SceneStats.drawMaxMs),
            "frame_fps" to fmt1(SceneStats.fps),
            "target_fps" to SceneStats.targetFps,
            "surface" to SceneStats.surface,
            "soc_c" to SceneStats.socC,
            "lint" to Json.obj("max_bytes" to ShapeLint.MAX_BYTES, "max_loop" to ShapeLint.MAX_LOOP, "max_nested" to ShapeLint.MAX_NESTED),
        )
    }

    /**
     * `POST /api/light/shape` with the GLSL as a `text/plain` body (or `mask=<catalogue id>`):
     * lint, then show it on this wall over whatever runs, for `ttl` seconds (default 600, max
     * 3600). `stop=1` ends it. Options: `name`, `fps` (1..30), `brightness`, `rgb`, `temp`.
     * The compile result arrives with the next frame: poll `GET /api/light/shape`.
     */
    private fun setShapeTrial(r: Request, q: Map<String, String>): Reply {
        if (q["stop"] == "1") {
            ShapePreview.stop()
            HomeActivity.current?.shapeTrialChanged()
            return ok(shapeTrial())
        }
        val home = HomeActivity.current ?: return err("409 Conflict", "launcher not in front")
        val maskId = q["mask"]
        val def = maskId?.let { Masks.byId(it) ?: return bad("mask=${Masks.SHAPES.joinToString("|") { s -> s.id }}") }
        if (def != null && def.kind != MaskDef.Kind.SHADER) return bad("mask $maskId is not a shader shape")
        val src = if (def != null) {
            try { svc.assets.open(def.asset).use { String(it.readBytes(), Charsets.UTF_8) } }
            catch (e: Exception) { return err("500 Internal Server Error", "asset ${def.asset}: ${e.message}") }
        } else String(r.body, Charsets.UTF_8)
        if (src.isBlank()) return bad("POST the GLSL as a text/plain body, or mask=<shape id>")
        val lint = ShapeLint.check(src)
        if (lint.isNotEmpty()) return Reply("422 Unprocessable Entity", Json.of("error" to "lint", "problems" to lint))
        // A file named like a catalogue shape (a new version of it) keeps that shape's rate.
        val known = def ?: q["name"]?.let { Masks.byId(it) }?.takeIf { it.kind == MaskDef.Kind.SHADER }
        val fps = (q["fps"]?.toIntOrNull() ?: known?.fps ?: 20).coerceIn(1, 30)
        val rgb = q["rgb"]?.let { parseColor(it) ?: return bad("rgb=0xRRGGBB or decimal") } ?: 0xFFFFFF
        val light = LightState(
            on = true,
            brightness = q["brightness"]?.toIntOrNull() ?: 200,
            rgb = rgb,
            colorTempK = q["temp"]?.toIntOrNull() ?: 0,
            fadeMs = 400,
        ).normalized()
        val ttl = (q["ttl"]?.toLongOrNull() ?: 600L).coerceIn(5L, 3600L)
        val name = q["name"] ?: def?.id ?: "trial"
        val scale = (q["scale"]?.toFloatOrNull() ?: ShapeDraw.SCALE).coerceIn(0.25f, 1f)
        ShapePreview.start(name, src, fps, light, svc.showMs(), ttl * 1000, scale)
        home.shapeTrialChanged()
        AgentLog.add("shape trial '$name' (${src.length} B, $fps fps, ${ttl}s)")
        return ok(shapeTrial())
    }

    /** `0xRRGGBB` / `#RRGGBB` (hex) or a decimal integer. */
    private fun parseColor(s: String): Int? = when {
        s.startsWith("#") || s.startsWith("0x", ignoreCase = true) ->
            s.removePrefix("#").removePrefix("0x").removePrefix("0X").toIntOrNull(16)
        else -> s.toIntOrNull()
    }

    // ---- Static files (W2.2) --------------------------------------------------------------------

    /**
     * A web UI file: the precompressed copy when the client takes gzip, an ETag per encoding,
     * `304 Not Modified` on a match. `no-cache` = always revalidate (cheap: no body), so a new
     * APK shows at once.
     */
    private fun asset(r: Request, name: String): Reply {
        val gzip = r.header("accept-encoding")?.contains("gzip") == true
        val a = Assets.get(svc, name, gzip) ?: return err("404 Not Found", "no such file: /$name")
        val headers = mutableListOf("ETag" to a.etag, "Cache-Control" to "no-cache", "Vary" to "Accept-Encoding")
        if (r.header("if-none-match")?.split(',')?.any { it.trim() == a.etag } == true) {
            return Reply("304 Not Modified", ByteArray(0), a.type, headers = headers)
        }
        if (a.gzip) headers += "Content-Encoding" to "gzip"
        return Reply("200 OK", a.bytes, a.type, headers = headers)
    }

    private inline fun <reified E : Enum<E>> enumArg(s: String): E? = enumValues<E>().firstOrNull { it.name.equals(s, ignoreCase = true) }
}

/**
 * Static web UI files from `assets/web/` (plan web-ui v1 W2.2/W4). The build adds a gzip copy of
 * each one under `assets/webgz/` (and `i18n.json` only there): served as-is to gzip clients,
 * inflated for the rest.
 * Assets can't change while the APK runs, so each file is read once and kept (~100 KB in all).
 */
object Assets {
    class Asset(val type: String, val bytes: ByteArray, val gzip: Boolean, val etag: String)

    private val types = mapOf(
        "html" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript", "css" to "text/css",
        "svg" to "image/svg+xml", "json" to "application/json", "png" to "image/png", "ico" to "image/x-icon",
        "webmanifest" to "application/manifest+json", "txt" to "text/plain",
        "glsl" to "text/plain", "md" to "text/markdown", "webp" to "image/webp", "jpg" to "image/jpeg", "ogg" to "audio/ogg",
        "mp3" to "audio/mpeg", "wav" to "audio/wav", "ttf" to "font/ttf",
    )
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Asset>()

    fun has(ctx: android.content.Context, name: String) = get(ctx, name, false) != null

    /** A web asset as text (`engine/CONTRACT.md` for MCP), or null. */
    fun text(ctx: android.content.Context, name: String): String? = get(ctx, name, false)?.bytes?.toString(Charsets.UTF_8)

    private fun read(ctx: android.content.Context, path: String): ByteArray? =
        try { ctx.assets.open(path).use { it.readBytes() } } catch (e: IOException) { null }

    fun get(ctx: android.content.Context, name: String, gzip: Boolean): Asset? {
        if (name.isEmpty() || name.contains("..") || name.startsWith("/") || name.endsWith(".gz")) return null
        val key = (if (gzip) "gz:" else "id:") + name
        cache[key]?.let { return it }
        val type = types[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
        val gz = read(ctx, "webgz/$name")
        val a = when {
            gzip && gz != null -> Asset(type, gz, true, etag(gz, "gz"))
            else -> {
                val raw = read(ctx, "web/$name")
                    ?: gz?.let { java.util.zip.GZIPInputStream(it.inputStream()).use { s -> s.readBytes() } }
                    ?: return null
                Asset(type, raw, false, etag(raw, "id"))
            }
        }
        cache[key] = a
        return a
    }

    private fun etag(b: ByteArray, enc: String): String {
        val d = java.security.MessageDigest.getInstance("SHA-256").digest(b)
        return "\"" + d.take(8).joinToString("") { "%02x".format(it) } + "-$enc\""
    }
}
