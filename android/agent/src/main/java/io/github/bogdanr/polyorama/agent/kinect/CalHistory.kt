package io.github.bogdanr.polyorama.agent.kinect

import io.github.bogdanr.polyorama.agent.AgentLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The Kinect calibration's history (plan kinect-calibration-v2 C1, owner 2026-10-29: "keep a bit of
 * history of the calibration drift"): one JSON line per event in `files/kinect_cal_history.jsonl`,
 * append-only, the oldest dropped past [MAX_LINES].
 *
 * Events: `calibrate` (a full or refreshed calibration), `check` (a dot check: verdict, signed miss),
 * `touch_up` (a silent correction, with the calibration before and after, so it can be undone),
 * `undo`, `clear`. Each line carries the conditions that may explain a drift ([KinectFx.calContext]:
 * pitch, motor, keystone, projector tilt sensor, temperature, uptime, boot), so a slow creep shows a
 * direction and a cause instead of only "off".
 */
class CalHistory(private val file: File) {
    private val lock = Any()

    fun add(event: String, fields: Map<String, Any?>) {
        val o = JSONObject()
        o.put("t", System.currentTimeMillis())
        o.put("event", event)
        for ((k, v) in fields) if (v != null && !(v is Double && v.isNaN())) o.put(k, v)
        synchronized(lock) {
            try {
                file.appendText(o.toString() + "\n")
                if (file.length() > MAX_BYTES) trim()
            } catch (e: Exception) {
                AgentLog.add("kinect calibration history: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /** The last [limit] events, oldest first. */
    fun read(limit: Int = 200): JSONArray = synchronized(lock) {
        val out = JSONArray()
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        for (l in lines.takeLast(limit.coerceIn(1, MAX_LINES))) runCatching { out.put(JSONObject(l)) }
        out
    }

    /** The event at time [t] (ms), null = none. */
    fun at(t: Long): JSONObject? = synchronized(lock) {
        runCatching { file.readLines() }.getOrDefault(emptyList()).asReversed()
            .firstNotNullOfOrNull { l -> runCatching { JSONObject(l) }.getOrNull()?.takeIf { it.optLong("t") == t } }
    }

    private fun trim() {
        val lines = file.readLines()
        if (lines.size <= MAX_LINES) return
        val tmp = File(file.path + ".tmp")
        tmp.writeText(lines.takeLast(KEEP_LINES).joinToString("\n", postfix = "\n"))
        tmp.renameTo(file)
    }

    companion object {
        const val MAX_LINES = 2000
        const val KEEP_LINES = 1500
        /** Lines are ~300-600 bytes: check the count only past this size. */
        private const val MAX_BYTES = 600_000L
    }
}
