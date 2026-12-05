package io.github.bogdanr.polyorama.agent

import java.io.File

/**
 * Every lamp on and off, kept across restarts and reboots (plan lamp-trust v1, F5): `files/lamp_log.jsonl`,
 * one line per change, `GET /api/lamp/log`. The agent's own log is in memory, and on 2026-12-05 a reboot
 * took the night's with it: nobody could say from the walls why they had been lit.
 */
object LampLog {
    private const val FILE = "lamp_log.jsonl"
    private const val KEEP = 1000
    private var lines = -1

    @Synchronized
    fun add(svc: AgentService, lit: Boolean, reason: String, room: Boolean?, people: Int, lastActivity: String, inputAgoS: Long) {
        runCatching {
            val f = File(svc.filesDir, FILE)
            if (lines < 0) lines = if (f.exists()) f.readLines().size else 0
            f.appendText(Json.write(Json.obj(
                "t" to java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()),
                "on" to lit, "reason" to reason, "room" to room, "people" to people,
                "last_activity" to lastActivity, "input_ago_s" to inputAgoS,
                "soc_c" to Sys.milliC(Sys.T_CPU) / 1000, "fan_rpm" to Sys.fanRpm(),
            )) + "\n")
            if (++lines > KEEP + 200) { f.writeText(f.readLines().takeLast(KEEP).joinToString("\n", postfix = "\n")); lines = KEEP }
        }.onFailure { AgentLog.add("lamp log: ${it.message}") }
    }

    @Synchronized
    fun dump(svc: AgentService, last: Int): String = runCatching {
        File(svc.filesDir, FILE).readLines().takeLast(last).joinToString("\n", postfix = "\n")
    }.getOrDefault("")
}
