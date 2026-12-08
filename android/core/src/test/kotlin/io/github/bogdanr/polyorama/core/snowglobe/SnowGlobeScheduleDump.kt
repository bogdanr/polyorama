package io.github.bogdanr.polyorama.core.snowglobe

import kotlin.test.Test

/** Dev aid (not an assertion): the moments of seed 7 for the lab, into snowglobe/tmp/schedule.txt. */
class SnowGlobeScheduleDump {
    @Test
    fun dump() {
        val out = java.io.File("/mnt/nvme0n1p6/hy300/snowglobe/tmp/schedule.txt")
        if (!out.parentFile.isDirectory) return
        val sb = StringBuilder()
        for (occ in SnowGlobe.Occasion.values()) for (rate in 0..1) {
            for (slot in 0L until 12L) {
                val (m, e) = SnowGlobe.inSlot(7L, occ, rate, slot)
                sb.append("$occ rate=$rate slot=$slot ${m.name} start=${"%.1f".format(e.startS)} r1=${"%.3f".format(e.r1)} r2=${"%.3f".format(e.r2)}\n")
            }
        }
        out.writeText(sb.toString())
    }
}
