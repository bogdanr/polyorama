package io.github.bogdanr.polyorama.agent.camkey

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.kinect.RtspServer

/**
 * The built-in camera's NVR switch (`camera_nvr`, camera-aware CH6): off by default. On, and the projector has
 * the camera: the RTSP server listens on [BuiltInStream.PORT] (camera token or PIN, like the Kinect's); the
 * camera itself opens only while a client watches. Off: every request is refused. Nothing runs on a projector
 * that never turned it on (no thread, no port).
 */
object BuiltInNvr {
    const val KEY = "camera_nvr"
    @Volatile private var server: RtspServer? = null
    @Volatile private var stream: BuiltInStream? = null

    fun on(svc: AgentService): Boolean = ProjectorCamera.present() &&
        svc.getSharedPreferences("agent", android.content.Context.MODE_PRIVATE).getString(KEY, null) == "true"

    /** At start and after the switch changed. */
    @Synchronized
    fun follow(svc: AgentService) {
        if (server != null || !on(svc)) return
        val st = BuiltInStream({ svc.room.pose?.upsideDown ?: (svc.settings.effective("mirror")?.contains("ceiling") == true) }, { svc.lamp.lit }, { svc.lamp.room() })
        val s = RtspServer(st,
            verify = { pass: String -> svc.security.creds.verify(pass) != null || !svc.security.creds.pinSet },
            enabled = { on(svc) }, port = BuiltInStream.PORT, name = "rtsp-camera")
        stream = st
        server = s
        s.start()
        AgentLog.add("camera: NVR stream on rtsp://<this projector>:${BuiltInStream.PORT}/camera")
    }

    fun json(svc: AgentService): Any? = if (!ProjectorCamera.present()) null else io.github.bogdanr.polyorama.agent.Json.obj(
        "on" to on(svc), "port" to BuiltInStream.PORT,
        "rtsp" to server?.let { io.github.bogdanr.polyorama.agent.Json.obj(it.state().map { (k: String, v: Any) -> k to v }) },
        "fps" to stream?.fps?.let { Math.round(it * 10) / 10.0 },
    )
}
