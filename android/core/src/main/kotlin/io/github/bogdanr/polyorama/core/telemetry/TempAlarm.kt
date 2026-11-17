package io.github.bogdanr.polyorama.core.telemetry

/**
 * SoC temperature alarm as a state (plan web-ui v1 W1.3), shared by the wall alert, the web UI
 * and the Home Assistant binary sensor. A level is entered at its threshold and left only once
 * the temperature is [hysteresisMc] below it, so a reading hovering at 80 °C doesn't flap.
 */
class TempAlarm(
    var warnMc: Int = 80_000,
    /** 90 °C since 2026-11-16 (owner; was 85): a dark HY300-family wall sits at 85-86 °C after a lit session, which is normal. */
    var critMc: Int = 90_000,
    val hysteresisMc: Int = 3_000,
) {
    enum class Level { OK, WARN, CRITICAL }

    var level = Level.OK
        private set

    /** Feeds the hottest sensor reading (milli-°C); returns the new level. Invalid readings are ignored. */
    fun update(mc: Int): Level {
        if (mc <= 0) return level
        level = when {
            mc >= critMc -> Level.CRITICAL
            level == Level.CRITICAL && mc > critMc - hysteresisMc -> Level.CRITICAL
            mc >= warnMc -> Level.WARN
            level != Level.OK && mc > warnMc - hysteresisMc -> Level.WARN
            else -> Level.OK
        }
        return level
    }

    /** Thresholds must keep warn < crit and stay in a plausible SoC range. */
    fun configure(warnC: Int, critC: Int): Boolean {
        if (warnC !in 50..110 || critC !in 50..110 || warnC >= critC) return false
        warnMc = warnC * 1000
        critMc = critC * 1000
        return true
    }
}
