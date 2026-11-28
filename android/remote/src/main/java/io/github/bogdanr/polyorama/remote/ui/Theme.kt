package io.github.bogdanr.polyorama.remote.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.provider.Settings

/**
 * Design tokens of the phone app (phone UI plan v4). The walls' surface is pure black, so the
 * phone is too; depth comes from a few raised surface layers, not shadows. Colour belongs to the
 * walls: each projector keeps its accent (the same table as the launcher's `Design.kt`).
 */
object T {
    // Surfaces, from the window up.
    val BG = Color.BLACK
    val S1 = Color.rgb(0x0E, 0x0E, 0x11)
    val S2 = Color.rgb(0x16, 0x16, 0x1A)
    val S3 = Color.rgb(0x1F, 0x1F, 0x24)
    val OUTLINE = Color.rgb(0x2A, 0x2A, 0x30)

    // Text.
    /** Bright white (owner 2026-11-15), like the wall's Design.TEXT. Was #ECECEC. */
    val TEXT = Color.WHITE
    val TEXT2 = Color.rgb(0x9A, 0x9A, 0xA2)
    val TEXT3 = Color.rgb(0x5E, 0x5E, 0x66)
    val ALERT = Color.rgb(0xFF, 0x5A, 0x4A)
    val OK = Color.rgb(0x5B, 0xD6, 0x8A)

    private val ACCENTS = intArrayOf(
        Color.rgb(0x3F, 0xD8, 0xE8), Color.rgb(0xFF, 0xB5, 0x4A), Color.rgb(0xFF, 0x5C, 0xA8),
        Color.rgb(0xA6, 0xE8, 0x6B), Color.rgb(0xA8, 0x8B, 0xFF), Color.rgb(0x5A, 0x9B, 0xFF),
    )

    /**
     * The app's accent, for selection and primary actions: the colour of the wall the remote keys
     * go to (phone UI plan v5), wall 1's cyan until a room says otherwise. Read it at build time;
     * [MainActivity] re-renders every tab when it changes.
     */
    var PRIMARY = ACCENTS[0]
        private set

    /** True if the accent changed. */
    fun setPrimary(c: Int): Boolean {
        val v = c or 0xFF000000.toInt()
        if (v == PRIMARY) return false
        PRIMARY = v
        return true
    }

    fun accent(wall: Int): Int = ACCENTS[Math.floorMod(wall, ACCENTS.size)]

    /** Projector number -> its own colour, from the room ([setWalls]); see core ProjectorColors. */
    @Volatile private var walls: Map<Int, Int> = emptyMap()

    fun setWalls(byNumber: Map<Int, Int>) { walls = byNumber }

    /** Projector number [n]'s own colour: wall projectors by number, ceiling and floor white. */
    fun wall(n: Int): Int = walls[n] ?: (io.github.bogdanr.polyorama.core.room.ProjectorColors.fallback(n) or 0xFF000000.toInt())

    /** [c] at [a] (0..1) alpha: the tonal fill behind an accent icon or a selected chip. */
    fun alpha(c: Int, a: Float): Int = Color.argb((a * 255).toInt().coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    fun tonal(c: Int): Int = alpha(c, 0.16f)

    /** A projector's colour from the API (`#ff00b4`), or the room table's colour for its number. */
    fun parse(s: String?, wall: Int): Int = try {
        if (s.isNullOrEmpty()) wall(wall) else Color.parseColor(s)
    } catch (e: Exception) { wall(wall) }

    // Type scale (sp).
    const val DISPLAY = 30f
    const val TITLE = 22f
    const val HEADLINE = 17f
    const val BODY = 15f
    const val LABEL = 13f
    const val CAPTION = 12f

    val REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    // Shape (dp).
    const val R_SMALL = 12f
    const val R_MEDIUM = 20f
    const val R_LARGE = 28f

    // Motion (ms).
    const val FAST = 150L
    const val MEDIUM_MS = 220L
    const val SLOW = 320L

    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    fun dpf(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density

    /** False when the person turned animations off (accessibility "Remove animations"). */
    fun animate(ctx: Context): Boolean = try {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    } catch (e: Exception) { true }
}
