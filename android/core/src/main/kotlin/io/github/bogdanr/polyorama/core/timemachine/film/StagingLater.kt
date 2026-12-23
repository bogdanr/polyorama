package io.github.bogdanr.polyorama.core.timemachine.film

import io.github.bogdanr.polyorama.core.timemachine.TimeMachine.Era

/** Who passes at home and in the future ([Staging]), in rows: x0, y0, h0, x1, y1, h1, near, fog, seconds, once in, turn, both ways, fades, own light, bob. */
internal object StagingLater {
    private class Row(val era: Era, val view: String, val creature: String, val clip: String, vararg val p: Double)
    private val ROWS = listOf(
        // somebody lives in the metro station
        Row(Era.HOME, "1", "cat", "walk", 0.40, 0.19, 0.075, 0.82, 0.21, 0.075, 0.80, 0.03, 13.0, 71.0, 0.0, 1.0, 0.0, 0.3, 0.0),
        Row(Era.HOME, "3", "cat", "walk", 0.30, 0.18, 0.06, 0.72, 0.18, 0.06, 0.85, 0.03, 12.0, 69.0, 0.0, 1.0, 0.0, 0.3, 0.0),
        Row(Era.HOME, "7", "cat", "walk", 0.10, 0.235, 0.05, 0.78, 0.235, 0.05, 0.62, 0.05, 16.0, 63.0, 0.0, 1.0, 0.0, 0.35, 0.0),
        Row(Era.HOME, "2", "eagle", "fly", 0.05, 0.70, 0.04, 0.95, 0.78, 0.05, 0.35, 0.20, 10.0, 77.0, 0.0, 1.0, 0.0, 0.0, 0.01),
        // the future: craft between the towers, a whale over the underwater city, small machines tending the gardens
        Row(Era.FUTURE, "0", "ship_future", "fly", -0.05, 0.62, 0.030, 1.05, 0.72, 0.045, 0.45, 0.18, 11.0, 44.0, 0.0, 1.0, 0.0, 0.2, 0.006),
        Row(Era.FUTURE, "1", "ship_future", "fly", 0.10, 0.58, 0.022, 0.92, 0.80, 0.040, 0.40, 0.15, 9.0, 52.0, 0.0, 1.0, 0.0, 0.2, 0.004),
        Row(Era.FUTURE, "2", "whale", "swim", 1.25, 0.58, 0.17, -0.25, 0.66, 0.17, 0.62, 0.45, 34.0, 66.0, 0.0, 1.0, 0.0, 0.0, 0.012),
        Row(Era.FUTURE, "3", "drone", "fly", 0.30, 0.42, 0.045, 0.72, 0.52, 0.055, 0.70, 0.10, 14.0, 48.0, 0.0, 1.0, 1.0, 0.3, 0.012),
        Row(Era.FUTURE, "5", "ship_future", "fly", 1.05, 0.66, 0.028, -0.05, 0.78, 0.045, 0.42, 0.18, 9.0, 47.0, 0.0, 1.0, 0.0, 0.2, 0.004),
        Row(Era.FUTURE, "6", "robot", "walk", 0.22, 0.16, 0.26, 0.82, 0.16, 0.26, 0.80, 0.03, 18.0, 82.0, 0.0, 1.0, 0.0, 0.35, 0.0),
        Row(Era.FUTURE, "7", "drone", "fly", 0.10, 0.52, 0.040, 0.85, 0.44, 0.050, 0.60, 0.10, 16.0, 55.0, 0.0, 1.0, 0.0, 0.3, 0.012),
        Row(Era.FUTURE, "U", "ship_future", "fly", -0.10, 0.35, 0.05, 1.10, 0.60, 0.06, 0.40, 0.12, 8.0, 49.0, 0.0, 1.0, 0.0, 0.2, 0.0),
    )
    fun <T> passes(make: (Era, String, String, String, DoubleArray) -> T): List<T> = ROWS.map { make(it.era, it.view, it.creature, it.clip, it.p) }
}
