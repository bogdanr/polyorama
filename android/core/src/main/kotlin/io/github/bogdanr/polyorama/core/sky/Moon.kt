package io.github.bogdanr.polyorama.core.sky

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Moon as seen from Earth on a date (plan light-fixtures v7, 1.1): phase and optical
 * libration, low precision (Meeus, "Astronomical Algorithms", ch. 47-49 and 53, main terms only).
 * Good to about a degree, which is all a wall needs: the terminator sits where it does in the sky
 * tonight and the face nods the way the real one does over the month.
 *
 * Pure functions of time: every wall computes the same Moon from the shared clock.
 */
object Moon {
    /** Synodic month, days. */
    const val SYNODIC_DAYS = 29.530588853

    /** Julian Day for Unix ms. */
    fun julianDay(unixMs: Long): Double = unixMs / 86_400_000.0 + 2_440_587.5

    data class Phase(
        /** Sun-Moon-Earth angle, degrees: 0 = full, 180 = new. */
        val angleDeg: Double,
        /** Lit fraction of the disc, 0..1. */
        val illuminated: Double,
        /** Before full: lit on the right (as seen from the northern hemisphere). */
        val waxing: Boolean,
    )

    data class Libration(val lonDeg: Double, val latDeg: Double)

    private fun rad(d: Double) = d * PI / 180.0
    private fun norm360(d: Double) = ((d % 360.0) + 360.0) % 360.0

    /** Mean elements (degrees) for Julian centuries [t] since J2000. */
    private class Elements(t: Double) {
        /** Mean elongation of the Moon. */
        val d = norm360(297.8501921 + 445267.1114034 * t - 0.0018819 * t * t)
        /** Sun's mean anomaly. */
        val m = norm360(357.5291092 + 35999.0502909 * t - 0.0001536 * t * t)
        /** Moon's mean anomaly. */
        val mp = norm360(134.9633964 + 477198.8675055 * t + 0.0087414 * t * t)
        /** Moon's argument of latitude. */
        val f = norm360(93.2720950 + 483202.0175233 * t - 0.0036539 * t * t)
    }

    private fun centuries(unixMs: Long) = (julianDay(unixMs) - 2_451_545.0) / 36_525.0

    fun phase(unixMs: Long): Phase {
        val e = Elements(centuries(unixMs))
        // Meeus 48.4: phase angle from the mean elongation plus the largest periodic terms.
        val i = norm360(180.0 - e.d -
            6.289 * sin(rad(e.mp)) +
            2.100 * sin(rad(e.m)) -
            1.274 * sin(rad(2 * e.d - e.mp)) -
            0.658 * sin(rad(2 * e.d)) -
            0.214 * sin(rad(2 * e.mp)) -
            0.110 * sin(rad(e.d)))
        val angle = if (i > 180.0) 360.0 - i else i
        return Phase(angle, (1 + cos(rad(angle))) / 2, waxing = e.d < 180.0)
    }

    /**
     * Optical libration (Meeus ch. 53, dominated by the eccentricity and the 6.7 degree tilt of the
     * Moon's equator to its orbit). Positive longitude = more of the east limb (Mare Crisium side)
     * shows; positive latitude = more of the north pole.
     */
    fun libration(unixMs: Long): Libration {
        val e = Elements(centuries(unixMs))
        val lon = -6.289 * sin(rad(e.mp)) + 1.274 * sin(rad(2 * e.d - e.mp)) - 0.658 * sin(rad(2 * e.d))
        val lat = 6.687 * sin(rad(e.f))
        return Libration(lon, lat)
    }

    /**
     * A phase chosen by name (the scene's `phase` setting) as the Sun-Moon-Earth angle. Fixed
     * phases are shown waxing; "today" is the real one.
     */
    fun fixedAngle(name: String): Double? = when (name) {
        "full" -> 2.0 // not 0 (a hair of relief at the limb); 8 left a dark sliver on the wall (p2)
        "gibbous" -> 50.0
        "half" -> 90.0
        "crescent" -> 128.0
        else -> null
    }

    /**
     * Unit vector towards the Sun in the viewer's frame (x right, y up, z towards the viewer) for
     * a phase angle: 0 = behind the viewer (full), 180 = behind the Moon (new). [tiltDeg] turns
     * the terminator in the image plane (the real one leans with the hour and the latitude).
     */
    fun sunDir(angleDeg: Double, waxing: Boolean, tiltDeg: Double = 18.0): DoubleArray {
        val a = rad(angleDeg)
        val side = if (waxing) 1.0 else -1.0
        val t = rad(tiltDeg)
        val x = side * sin(a)
        return doubleArrayOf(x * cos(t), x * sin(t), cos(a))
    }

    /**
     * Earthshine strength 0..1. The Earth seen from the Moon is lit by `(1 - cos a) / 2` (near
     * full when the Moon is new); cubed because the eye loses it as soon as the lit crescent
     * grows (it is a crescent-moon sight).
     */
    fun earthshine(angleDeg: Double): Double {
        val earthLit = (1 - cos(rad(abs(angleDeg)))) / 2
        return earthLit * earthLit * earthLit
    }
}
