package io.github.bogdanr.polyorama.core.cluster

/**
 * The cameras a projector has (camera-aware plan CH1, owner 2026-12-10: "options that don't do anything ...
 * should be hidden when a projector doesn't have the kinect"). Each unit puts its own in its member entry
 * ([Member.cams]), so every wall, the phone and the web know them for the whole home without asking.
 *
 * A setting or tool says what it [needs] ([SettingDef.needs], [ToolDef.needs]): a UNIT row is shown for a
 * projector that has it, a CLUSTER / INHERIT row while some projector of the home has it. Saved values are
 * kept either way: a Kinect plugged in again finds its settings as they were.
 */
object Cams {
    /** A Kinect on the USB. */
    const val KINECT = "kinect"
    /** The projector's own built-in camera (HY450 family, `/dev/video0`). */
    const val PROJECTOR = "projector"
    /** A [needs] value: either camera. */
    const val ANY = "camera"

    private val known = listOf(KINECT, PROJECTOR)

    /** True when [cams] satisfy [needs] (null needs nothing). */
    fun has(needs: String?, cams: Set<String>): Boolean = when (needs) {
        null, "" -> true
        ANY -> cams.isNotEmpty()
        else -> needs in cams
    }

    /** The form kept in the member entry: `kinect,projector` (sorted, known names only). */
    fun encode(cams: Set<String>): String = known.filter { it in cams }.joinToString(",")

    fun decode(s: String?): Set<String> =
        s.orEmpty().split(',').map { it.trim() }.filter { it in known }.toSet()
}
