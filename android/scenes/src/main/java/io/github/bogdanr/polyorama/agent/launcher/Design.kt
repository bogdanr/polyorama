package io.github.bogdanr.polyorama.agent.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import io.github.bogdanr.polyorama.core.room.ProjectorColors
import kotlin.random.Random

/**
 * Design tokens of the launcher (launcher plan L1, Phase 1). Everything is laid out on a
 * 1280x720 px canvas (the panel, 240 dpi) and scaled by width/1280, so px here are panel px.
 *
 * Rules: the background is pure black (no light = the wall disappears); neutrals at rest; colour,
 * texture and glow only on the focused card, the active-wall marker and alerts. No pure white
 * areas. Strokes >= 3 px and text >= 28 px: keystone and ceiling correction resample the image.
 */
object Design {
    const val W = 1280f
    const val H = 720f
    const val SAFE = 48f

    const val BLACK = Color.BLACK
    /** Bright white (owner 2026-11-15): grey text read muddy on our projectors. Was #D9D9D9. */
    val TEXT = Color.WHITE
    /** Pure white, only for a small mark that must stand out from [TEXT]: light painting's selected tool (owner 2026-11-04). */
    val BRIGHT = Color.WHITE
    /**
     * Light grey for a graphic that is on but not selected, so [BRIGHT] still stands out next to it
     * (light painting's tool under a hand, VMS's focused play button, the drum accents). Never for
     * text: text is [TEXT] (owner 2026-11-15: grey is fine for shapes, not for words).
     */
    val LIT = Color.rgb(0xD9, 0xD9, 0xD9)
    val DIM = Color.rgb(0x6E, 0x6E, 0x6E)
    val FAINT = Color.rgb(0x2E, 0x2E, 0x2E)
    val ALERT = Color.rgb(0xFF, 0x5A, 0x4A)

    /** The six accents: palettes of games, instruments, Learn. A projector's own colour is [wall]. */
    private val ACCENTS = intArrayOf(
        Color.rgb(0x3F, 0xD8, 0xE8), // cyan
        Color.rgb(0xFF, 0xB5, 0x4A), // amber
        Color.rgb(0xFF, 0x5C, 0xA8), // magenta
        Color.rgb(0xA6, 0xE8, 0x6B), // lime
        Color.rgb(0xA8, 0x8B, 0xFF), // violet
        Color.rgb(0x5A, 0x9B, 0xFF), // blue
    )

    fun accent(wall: Int): Int = ACCENTS[Math.floorMod(wall, ACCENTS.size)]

    /** Projector number -> its own colour in this room ([setWalls]); see [ProjectorColors]. */
    @Volatile private var walls: Map<Int, Int> = emptyMap()

    /** The agent sets this whenever the room's projectors, numbers or surfaces change. */
    fun setWalls(byNumber: Map<Int, Int>) { walls = byNumber }

    /**
     * Projector number [n]'s own colour: wall projectors take the eight [ProjectorColors.WALLS] in
     * number order, ceiling and floor ones are white. For identity only (Identify, the corner number,
     * the menu's wall marks, the controller light); palettes of games and instruments use [accent].
     */
    fun wall(n: Int): Int = (walls[n] ?: ProjectorColors.fallback(n)) or 0xFF000000.toInt()

    // Type scale (px on the 1280x720 canvas).
    const val CLOCK = 64f
    const val CLOCK_IDLE = 168f
    const val TITLE = 52f
    const val LABEL = 36f
    const val BODY = 28f

    // Cards.
    const val CARD = 176f
    const val CARD_GAP = 40f
    const val CARD_RADIUS = 30f
    const val FOCUS_SCALE = 1.08f
    const val STROKE = 4f

    // Motion (ms).
    const val FOCUS_MS = 220L
    const val PAGE_MS = 380L
    const val COMET_MS = 520L

    fun mix(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * u).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * u).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * u).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * u).toInt(),
        )
    }

    fun withAlpha(c: Int, a: Float): Int = Color.argb((255 * a.coerceIn(0f, 1f)).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    /** Darker, slightly hue-shifted partner of an accent for the card gradient. */
    fun deep(c: Int): Int = Color.rgb((Color.red(c) * 0.42f).toInt(), (Color.green(c) * 0.36f).toInt(), (Color.blue(c) * 0.55f).toInt())

    /**
     * Film grain, generated once (128x128, ~16 KB as ALPHA_8) and tiled: gives the lit cards a
     * printed, physical feel at zero runtime cost.
     */
    val grain: BitmapShader by lazy {
        val n = 128
        val rnd = Random(300)
        val px = IntArray(n * n) { Color.argb(rnd.nextInt(0, 256), 255, 255, 255) }
        val bmp = Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).extractAlpha()
        BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
}

/**
 * A card's artwork (apps plan v2, §3.5): one of our line icons when we have one for the app, or
 * the app's real icon otherwise. Keeping the line-icon family for the apps we know keeps the
 * launcher's visual language; the real-icon fallback keeps the Apps page universal.
 */
sealed class Art {
    data class Line(val icon: Icon) : Art()
    data class Real(val bmp: Bitmap) : Art()
}

/**
 * Line icons drawn as paths on a 100x100 box with one stroke width: one family, crisp at any
 * scale, no assets. [draw] fits the box into [r].
 */
enum class Icon {
    POWER, POWER_ALL, SUN, KEYSTONE, IDENTIFY, FILM, SPARK, WAVES, GEAR, PLAY, PLEX, GLOBE, GRID, PULSE, APP,
    TAG, MOON, THERMO, LOCK, CLOCK, ROOM,
    // Menu plan v8: catalogue items and the camera mark.
    GHOST, GRAVE, LAMP, CAMERA,
    // Photo gallery: a picture frame.
    FRAME,
    // Games (plan kinect-pong-game v4): two paddles and a ball.
    PONG,
    // Varmints (plan varmints v3): a cockroach on its way up the wall (web icons.js, same geometry).
    BUG,
    // Stick Fight (plan kinect-stick-fight v4): two stick men, the left one punching.
    FIGHT,
    // The sly duck (plan ball-games v1): a frowning duck and the ball that comes at it (web icons.js, same geometry).
    DUCK,
    // The basketball coach (plan ball-games v1): a player bouncing the ball (web icons.js, same geometry).
    HOOPS,
    // Bluetooth devices plan v1: the rune and one icon per kind (web icons.js, same geometry).
    BT, SPEAKER, HEADPHONES, GAMEPAD, KEYS, HEADBAND, KEYBOARD, REMOTE,
    // Light painting (plan light-painting v1): a brush trailing a curl of light.
    BRUSH,
    // Unwind (Muse plan v2): a breathing ring and the ripple of one heartbeat.
    UNWIND,
    // Archaeology (plan archeology v1): an amphora (web icons.js, same geometry).
    AMPHORA,
    // The entity (plan entity-v1): its open ring and the droplet coming to close it (web icons.js).
    ENTITY,
    // ChromaDepth (owner 2026-12-04: "a propper icon"): a beam into a prism, fanning out (web icons.js).
    PRISM,
    // Anaglyph (the same day): a pair of 3D glasses, the left lens hatched (web icons.js).
    ANAGLYPH,
    // Snow Globe (plan snow-globe v1): a six-armed snowflake, two pairs of branches on each arm (web icons.js).
    SNOWFLAKE,
    // Learn (plan learn-v1, the menu's Learn section): an abacus, three rods of beads (web icons.js).
    ABACUS,
    // Ferestre (plan camera-windows v1): a window of two sashes on its sill, a handle on each (web icons.js).
    WINDOW,
    // Sport (plan sport-v1): a stick man in the bottom of a squat, arms forward (web icons.js).
    SPORT;

    fun draw(c: Canvas, r: RectF, paint: Paint) {
        val s = r.width() / 100f
        c.save()
        c.translate(r.left, r.top)
        c.scale(s, s)
        val p = Paint(paint).apply { strokeWidth = paint.strokeWidth / s }
        val path = Path()
        when (this) {
            POWER -> {
                c.drawArc(RectF(22f, 24f, 78f, 80f), -60f, 300f, false, p)
                c.drawLine(50f, 14f, 50f, 50f, p)
            }
            POWER_ALL -> {
                c.drawArc(RectF(30f, 30f, 70f, 70f), -60f, 300f, false, p)
                c.drawLine(50f, 22f, 50f, 50f, p)
                c.drawLine(12f, 36f, 12f, 64f, p)
                c.drawLine(88f, 36f, 88f, 64f, p)
            }
            SUN -> {
                c.drawCircle(50f, 50f, 15f, p)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val cx = Math.cos(a).toFloat(); val cy = Math.sin(a).toFloat()
                    c.drawLine(50 + cx * 26, 50 + cy * 26, 50 + cx * 38, 50 + cy * 38, p)
                }
            }
            KEYSTONE -> {
                path.moveTo(26f, 24f); path.lineTo(74f, 24f); path.lineTo(88f, 76f); path.lineTo(12f, 76f); path.close()
                c.drawPath(path, p)
                c.drawLine(50f, 34f, 50f, 66f, p)
                c.drawLine(38f, 50f, 62f, 50f, p)
            }
            IDENTIFY -> {
                c.drawCircle(50f, 50f, 34f, p)
                c.drawCircle(50f, 50f, 14f, p)
                c.drawLine(50f, 6f, 50f, 22f, p); c.drawLine(50f, 78f, 50f, 94f, p)
                c.drawLine(6f, 50f, 22f, 50f, p); c.drawLine(78f, 50f, 94f, 50f, p)
            }
            FILM -> {
                c.drawRoundRect(RectF(10f, 26f, 90f, 74f), 8f, 8f, p)
                c.drawLine(36f, 26f, 36f, 74f, p); c.drawLine(64f, 26f, 64f, 74f, p)
                c.drawLine(10f, 50f, 36f, 50f, p); c.drawLine(64f, 50f, 90f, 50f, p)
            }
            SPARK -> {
                fun star(cx: Float, cy: Float, r: Float) {
                    val q = Path()
                    q.moveTo(cx, cy - r); q.quadTo(cx, cy, cx + r, cy); q.quadTo(cx, cy, cx, cy + r)
                    q.quadTo(cx, cy, cx - r, cy); q.quadTo(cx, cy, cx, cy - r)
                    c.drawPath(q, p)
                }
                star(42f, 54f, 32f); star(76f, 22f, 13f)
            }
            WAVES -> for (k in 0 until 3) {
                val y = 34f + k * 16f
                val w = Path()
                w.moveTo(12f, y); w.cubicTo(30f, y - 12, 40f, y + 12, 56f, y); w.cubicTo(70f, y - 12, 80f, y + 12, 90f, y)
                c.drawPath(w, p)
            }
            GEAR -> {
                c.drawCircle(50f, 50f, 13f, p)
                c.drawCircle(50f, 50f, 30f, p)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0 + 22.5)
                    val cx = Math.cos(a).toFloat(); val cy = Math.sin(a).toFloat()
                    c.drawLine(50 + cx * 30, 50 + cy * 30, 50 + cx * 42, 50 + cy * 42, p)
                }
            }
            PLAY -> {
                c.drawRoundRect(RectF(10f, 22f, 90f, 78f), 18f, 18f, p)
                path.moveTo(42f, 36f); path.lineTo(64f, 50f); path.lineTo(42f, 64f); path.close()
                c.drawPath(path, p)
            }
            PLEX -> {
                path.moveTo(34f, 16f); path.lineTo(70f, 50f); path.lineTo(34f, 84f)
                c.drawPath(path, p)
            }
            GLOBE -> {
                c.drawCircle(50f, 50f, 36f, p)
                c.drawOval(RectF(32f, 14f, 68f, 86f), p)
                c.drawLine(14f, 50f, 86f, 50f, p)
            }
            GRID -> for (i in 0 until 3) for (j in 0 until 3) {
                c.drawRoundRect(RectF(14f + i * 26, 14f + j * 26, 34f + i * 26, 34f + j * 26), 4f, 4f, p)
            }
            PULSE -> {
                path.moveTo(8f, 54f); path.lineTo(30f, 54f); path.lineTo(40f, 28f); path.lineTo(54f, 78f)
                path.lineTo(64f, 46f); path.lineTo(72f, 54f); path.lineTo(92f, 54f)
                c.drawPath(path, p)
            }
            // Empty app slot: a "＋" in a rounded square ("Add app", apps plan v2 §3.5).
            APP -> {
                c.drawRoundRect(RectF(16f, 16f, 84f, 84f), 16f, 16f, p)
                c.drawLine(50f, 34f, 50f, 66f, p)
                c.drawLine(34f, 50f, 66f, 50f, p)
            }
            // Settings (web settings redesign): a name tag, a moon (idle), a thermometer (temperature
            // alarm), a padlock (security) and a clock (time). Same 100x100 box, one stroke width.
            TAG -> {
                path.moveTo(20f, 28f); path.lineTo(58f, 28f); path.lineTo(84f, 50f); path.lineTo(58f, 72f); path.lineTo(20f, 72f); path.close()
                c.drawPath(path, p)
                c.drawCircle(36f, 50f, 7f, p)
            }
            // The room unfolded (room plan v7): a wall in the middle, the walls beside it, the
            // ceiling above and the floor below.
            ROOM -> {
                path.moveTo(36f, 8f); path.lineTo(64f, 8f); path.lineTo(64f, 36f); path.lineTo(92f, 36f)
                path.lineTo(92f, 64f); path.lineTo(64f, 64f); path.lineTo(64f, 92f); path.lineTo(36f, 92f)
                path.lineTo(36f, 64f); path.lineTo(8f, 64f); path.lineTo(8f, 36f); path.lineTo(36f, 36f); path.close()
                c.drawPath(path, p)
                c.drawRect(36f, 36f, 64f, 64f, p)
            }
            MOON -> {
                // Crescent: outer circle (r 34) from (66,20) the long way to (66,80), inner circle
                // (r 30) back. The two circles meet at (66,20) and (66,80).
                path.moveTo(66f, 20f)
                path.arcTo(RectF(16f, 16f, 84f, 84f), -61.93f, -236.14f, false)
                path.arcTo(RectF(36f, 20f, 96f, 80f), 90f, 180f, false)
                path.close()
                c.drawPath(path, p)
            }
            THERMO -> {
                c.drawRoundRect(RectF(42f, 14f, 58f, 60f), 8f, 8f, p)
                c.drawCircle(50f, 72f, 16f, p)
                c.drawLine(50f, 30f, 50f, 62f, p)
                c.drawLine(58f, 26f, 68f, 26f, p)
                c.drawLine(58f, 38f, 68f, 38f, p)
            }
            LOCK -> {
                c.drawRoundRect(RectF(24f, 46f, 76f, 84f), 10f, 10f, p)
                c.drawArc(RectF(34f, 20f, 66f, 52f), 180f, 180f, false, p)
                c.drawLine(34f, 36f, 34f, 46f, p)
                c.drawLine(66f, 36f, 66f, 46f, p)
                c.drawCircle(50f, 64f, 5f, p)
            }
            CLOCK -> {
                c.drawCircle(50f, 50f, 36f, p)
                path.moveTo(50f, 28f); path.lineTo(50f, 50f); path.lineTo(64f, 60f)
                c.drawPath(path, p)
            }
            // A ghost: a dome with a wavy hem and two eyes.
            GHOST -> {
                path.moveTo(24f, 84f); path.lineTo(24f, 44f)
                path.arcTo(RectF(24f, 14f, 76f, 66f), 180f, 180f, false)
                path.lineTo(76f, 84f)
                path.quadTo(68f, 74f, 59f, 84f); path.quadTo(50f, 74f, 41f, 84f); path.quadTo(32f, 74f, 24f, 84f)
                c.drawPath(path, p)
                c.drawCircle(41f, 42f, 3.5f, p); c.drawCircle(59f, 42f, 3.5f, p)
            }
            // A gravestone on the ground.
            GRAVE -> {
                path.moveTo(30f, 82f); path.lineTo(30f, 40f)
                path.arcTo(RectF(30f, 20f, 70f, 60f), 180f, 180f, false)
                path.lineTo(70f, 82f)
                c.drawPath(path, p)
                c.drawLine(12f, 82f, 88f, 82f, p)
                c.drawLine(50f, 36f, 50f, 60f, p); c.drawLine(41f, 44f, 59f, 44f, p)
            }
            // A table lamp: shade, stem, foot.
            LAMP -> {
                path.moveTo(34f, 18f); path.lineTo(66f, 18f); path.lineTo(80f, 50f); path.lineTo(20f, 50f); path.close()
                c.drawPath(path, p)
                c.drawLine(50f, 50f, 50f, 80f, p)
                c.drawLine(32f, 82f, 68f, 82f, p)
            }
            // A depth camera (the Kinect): a bar with two lenses on a foot.
            CAMERA -> {
                c.drawRoundRect(RectF(10f, 34f, 90f, 60f), 12f, 12f, p)
                c.drawCircle(32f, 47f, 6f, p); c.drawCircle(68f, 47f, 6f, p)
                c.drawLine(50f, 60f, 50f, 76f, p)
                c.drawLine(36f, 78f, 64f, 78f, p)
            }
            // An amphora: lip, neck, handles from the neck down to the shoulders, a full belly
            // narrowing to a foot (owner 2026-11-06: the old one's loose half-circle handles and
            // floating foot looked bad).
            ENTITY -> {
                c.drawArc(RectF(18f, 18f, 82f, 82f), -30f, 300f, false, p)
                c.drawCircle(70f, 15.4f, 5f, p)
            }
            PRISM -> {
                path.moveTo(42f, 20f); path.lineTo(72f, 76f); path.lineTo(12f, 76f); path.close()
                c.drawPath(path, p)
                c.drawLine(4f, 58f, 27f, 48f, p)
                c.drawLine(27f, 48f, 59f, 52f, p)
                c.drawLine(59f, 52f, 96f, 30f, p)
                c.drawLine(59f, 52f, 96f, 52f, p)
                c.drawLine(59f, 52f, 96f, 74f, p)
            }
            ANAGLYPH -> {
                c.drawRoundRect(RectF(10f, 36f, 44f, 64f), 10f, 10f, p)
                c.drawRoundRect(RectF(56f, 36f, 90f, 64f), 10f, 10f, p)
                path.moveTo(44f, 46f); path.quadTo(50f, 38f, 56f, 46f)
                c.drawPath(path, p)
                c.drawLine(10f, 42f, 4f, 30f, p)
                c.drawLine(90f, 42f, 96f, 30f, p)
                c.drawLine(18f, 58f, 34f, 42f, p)
                c.drawLine(26f, 60f, 38f, 48f, p)
            }
            SNOWFLAKE -> for (k in 0 until 6) {
                val a = Math.toRadians(k * 60.0 - 90.0)
                val dx = Math.cos(a).toFloat(); val dy = Math.sin(a).toFloat()
                c.drawLine(50f, 50f, 50f + 42f * dx, 50f + 42f * dy, p)
                for ((r, l) in listOf(20f to 13f, 32f to 8f)) for (s in intArrayOf(-1, 1)) {
                    val b = a + s * Math.PI / 4
                    val px = 50f + r * dx; val py = 50f + r * dy
                    c.drawLine(px, py, px + l * Math.cos(b).toFloat(), py + l * Math.sin(b).toFloat(), p)
                }
            }
            AMPHORA -> {
                c.drawLine(37f, 9f, 63f, 9f, p)
                path.moveTo(41f, 9f); path.lineTo(41f, 22f)
                path.cubicTo(41f, 28f, 23f, 31f, 23f, 50f)
                path.cubicTo(23f, 70f, 39f, 79f, 44f, 86f)
                path.lineTo(56f, 86f)
                path.cubicTo(61f, 79f, 77f, 70f, 77f, 50f)
                path.cubicTo(77f, 31f, 59f, 28f, 59f, 22f)
                path.lineTo(59f, 9f)
                path.moveTo(44f, 86f); path.lineTo(44f, 92f); path.lineTo(56f, 92f); path.lineTo(56f, 86f)
                path.moveTo(41f, 14f); path.cubicTo(27f, 13f, 19f, 24f, 28f, 37f)
                path.moveTo(59f, 14f); path.cubicTo(73f, 13f, 81f, 24f, 72f, 37f)
                c.drawPath(path, p)
            }
            // A framed picture: frame, mat, a hill and the sun.
            SPORT -> {
                c.drawCircle(50f, 20f, 9f, p)
                path.moveTo(46f, 32f); path.lineTo(32f, 60f); path.lineTo(62f, 60f); path.lineTo(52f, 88f); path.lineTo(66f, 88f)
                path.moveTo(45f, 38f); path.lineTo(82f, 40f)
                c.drawPath(path, p)
                c.drawLine(12f, 94f, 88f, 94f, p)
            }
            ABACUS -> {
                c.drawRect(RectF(10f, 12f, 90f, 88f), p)
                for (y in floatArrayOf(31f, 50f, 69f)) c.drawLine(10f, y, 90f, y, p)
                for ((x, y) in listOf(25f to 31f, 43f to 31f, 25f to 50f, 43f to 50f, 61f to 50f, 25f to 69f, 75f to 69f)) c.drawCircle(x, y, 7f, p)
            }
            WINDOW -> {
                c.drawRect(RectF(18f, 12f, 82f, 80f), p)
                c.drawLine(50f, 12f, 50f, 80f, p)
                c.drawRect(RectF(10f, 80f, 90f, 88f), p)
                c.drawLine(43f, 42f, 43f, 54f, p)
                c.drawLine(57f, 42f, 57f, 54f, p)
            }
            FRAME -> {
                c.drawRect(RectF(14f, 20f, 86f, 80f), p)
                c.drawRect(RectF(24f, 30f, 76f, 70f), p)
                path.moveTo(24f, 70f); path.lineTo(42f, 50f); path.lineTo(54f, 62f); path.lineTo(62f, 54f); path.lineTo(76f, 70f)
                c.drawPath(path, p)
                c.drawCircle(64f, 40f, 4f, p)
            }
            PONG -> {
                c.drawLine(16f, 30f, 16f, 56f, p)
                c.drawLine(84f, 46f, 84f, 72f, p)
                c.drawCircle(52f, 44f, 6f, p)
                path.moveTo(26f, 58f); path.lineTo(40f, 50f)
                c.drawPath(path, p)
            }
            // A cockroach on its way up the wall: collar, wing cases, bent legs, long feelers (web icons.js, same geometry).
            BUG -> {
                path.moveTo(59.3f, 38.4f); path.cubicTo(66f, 43.6f, 62.4f, 55.1f, 54.9f, 64.7f); path.cubicTo(45.6f, 76.6f, 34.4f, 81f, 29.2f, 76.9f); path.cubicTo(24.1f, 72.9f, 25.6f, 61f, 34.9f, 49.1f); path.cubicTo(42.4f, 39.5f, 52.7f, 33.2f, 59.3f, 38.4f); path.close()
                path.moveTo(41.8f, 42.6f); path.cubicTo(43.3f, 49.7f, 52.2f, 56.7f, 59.5f, 56.5f)
                path.moveTo(47.8f, 53.2f); path.lineTo(29.8f, 76.2f)
                path.moveTo(57f, 35.4f); path.cubicTo(64.3f, 24.4f, 62.1f, 11.9f, 49.3f, 5.5f)
                path.moveTo(62.9f, 40f); path.cubicTo(71.7f, 30.2f, 84.3f, 29.3f, 93.7f, 40.2f)
                path.moveTo(44.1f, 39.6f); path.lineTo(38.3f, 30.3f); path.lineTo(41.5f, 18.5f)
                path.moveTo(61.9f, 53.5f); path.lineTo(72.3f, 56.9f); path.lineTo(83f, 50.9f)
                path.moveTo(33.7f, 50.6f); path.lineTo(23f, 42.2f); path.lineTo(11.7f, 42.9f)
                path.moveTo(53.7f, 66.2f); path.lineTo(64.5f, 74.6f); path.lineTo(66.5f, 85.7f)
                path.moveTo(27.5f, 62.4f); path.lineTo(15.8f, 60.5f); path.lineTo(9.5f, 68.6f)
                path.moveTo(43.8f, 75.1f); path.lineTo(48.4f, 86f); path.lineTo(42.1f, 94.1f)
                c.drawPath(path, p)
            }
            // Two stick men face to face; the left one's punch reaches the right one's head.
            FIGHT -> {
                c.drawCircle(24f, 24f, 8f, p); c.drawCircle(76f, 26f, 8f, p)
                c.drawLine(24f, 32f, 26f, 60f, p); c.drawLine(76f, 34f, 74f, 60f, p)
                c.drawLine(26f, 60f, 16f, 86f, p); c.drawLine(26f, 60f, 36f, 86f, p)
                c.drawLine(74f, 60f, 64f, 86f, p); c.drawLine(74f, 60f, 84f, 86f, p)
                path.moveTo(25f, 40f); path.lineTo(44f, 34f); path.lineTo(62f, 28f)
                c.drawPath(path, p)
                path.reset(); path.moveTo(25f, 42f); path.lineTo(34f, 50f); path.lineTo(36f, 38f)
                c.drawPath(path, p)
                path.reset(); path.moveTo(75f, 42f); path.lineTo(64f, 46f); path.lineTo(66f, 36f)
                c.drawPath(path, p)
            }
            // A sly duck: a frown over the eye, a wing, the water under it, a ball on its way.
            DUCK -> {
                path.moveTo(12f, 48f); path.lineTo(25f, 41f); path.cubicTo(25f, 21f, 55f, 21f, 55f, 42f); path.cubicTo(55f, 50f, 50f, 53f, 53f, 57f); path.cubicTo(64f, 62f, 76f, 59f, 87f, 46f); path.cubicTo(91f, 67f, 79f, 80f, 57f, 80f); path.lineTo(45f, 80f); path.cubicTo(25f, 80f, 21f, 65f, 31f, 54f); path.cubicTo(28f, 52f, 26f, 50f, 25f, 47f); path.lineTo(12f, 48f)
                path.moveTo(48f, 66f); path.cubicTo(54f, 73f, 66f, 72f, 71f, 65f)
                path.moveTo(34f, 34f); path.lineTo(47f, 38f)
                path.moveTo(10f, 91f); path.cubicTo(20f, 85f, 30f, 97f, 40f, 91f); path.cubicTo(50f, 85f, 60f, 97f, 70f, 91f); path.cubicTo(76f, 88f, 82f, 88f, 88f, 91f)
                path.moveTo(66f, 25f); path.lineTo(59f, 29f)
                c.drawPath(path, p)
                c.drawCircle(39.5f, 43.5f, 1.2f, p)
                c.drawCircle(80f, 17f, 9f, p)
            }
            // A player on the run, bouncing the ball.
            HOOPS -> {
                path.moveTo(43f, 28f); path.lineTo(38f, 54f); path.lineTo(53f, 69f); path.lineTo(47f, 91f)
                path.moveTo(38f, 54f); path.lineTo(27f, 71f); path.lineTo(13f, 82f)
                path.moveTo(43f, 32f); path.lineTo(58f, 44f); path.lineTo(73f, 47f)
                path.moveTo(43f, 32f); path.lineTo(27f, 42f); path.lineTo(21f, 56f)
                path.moveTo(65f, 74f); path.lineTo(91f, 74f)
                path.moveTo(78f, 61f); path.lineTo(78f, 87f)
                c.drawPath(path, p)
                c.drawCircle(46f, 16f, 9f, p)
                c.drawCircle(78f, 74f, 13f, p)
            }
            BT -> {
                path.moveTo(30f, 32f); path.lineTo(70f, 68f); path.lineTo(50f, 86f); path.lineTo(50f, 14f)
                path.lineTo(70f, 32f); path.lineTo(30f, 68f)
                c.drawPath(path, p)
            }
            SPEAKER -> {
                c.drawRoundRect(RectF(8f, 30f, 92f, 74f), 16f, 16f, p)
                c.drawCircle(32f, 52f, 10f, p); c.drawCircle(68f, 52f, 10f, p)
            }
            HEADPHONES -> {
                c.drawArc(RectF(18f, 20f, 82f, 84f), 180f, 180f, false, p)
                c.drawLine(18f, 52f, 18f, 64f, p); c.drawLine(82f, 52f, 82f, 64f, p)
                c.drawRoundRect(RectF(12f, 58f, 28f, 84f), 6f, 6f, p)
                c.drawRoundRect(RectF(72f, 58f, 88f, 84f), 6f, 6f, p)
            }
            GAMEPAD -> {
                path.moveTo(30f, 30f); path.lineTo(70f, 30f)
                path.cubicTo(84f, 30f, 92f, 46f, 92f, 62f); path.cubicTo(92f, 76f, 82f, 80f, 74f, 70f)
                path.lineTo(66f, 60f); path.lineTo(34f, 60f); path.lineTo(26f, 70f)
                path.cubicTo(18f, 80f, 8f, 76f, 8f, 62f); path.cubicTo(8f, 46f, 16f, 30f, 30f, 30f); path.close()
                c.drawPath(path, p)
                c.drawLine(28f, 40f, 28f, 52f, p); c.drawLine(22f, 46f, 34f, 46f, p)
                c.drawCircle(66f, 42f, 2f, p); c.drawCircle(74f, 50f, 2f, p)
            }
            KEYS -> {
                c.drawRoundRect(RectF(8f, 28f, 92f, 76f), 6f, 6f, p)
                for (x in floatArrayOf(29f, 50f, 71f)) c.drawLine(x, 54f, x, 76f, p)
                for (x in floatArrayOf(24f, 45f, 66f)) c.drawRect(RectF(x, 28f, x + 10f, 54f), p)
            }
            HEADBAND -> {
                c.drawCircle(50f, 54f, 32f, p)
                path.moveTo(20f, 44f); path.quadTo(50f, 28f, 80f, 44f)
                c.drawPath(path, p)
                path.reset(); path.moveTo(32f, 64f); path.lineTo(42f, 64f); path.lineTo(46f, 56f); path.lineTo(52f, 72f)
                path.lineTo(56f, 64f); path.lineTo(68f, 64f)
                c.drawPath(path, p)
            }
            KEYBOARD -> {
                c.drawRoundRect(RectF(8f, 30f, 92f, 74f), 8f, 8f, p)
                for (x in floatArrayOf(22f, 36f, 50f, 64f, 78f)) c.drawLine(x, 44f, x + 2f, 44f, p)
                c.drawLine(30f, 60f, 70f, 60f, p)
            }
            REMOTE -> {
                c.drawRoundRect(RectF(34f, 8f, 66f, 92f), 12f, 12f, p)
                c.drawCircle(50f, 30f, 8f, p)
                c.drawLine(44f, 56f, 56f, 56f, p); c.drawLine(44f, 70f, 56f, 70f, p)
            }
            // A stick figure (as in FIGHT) raising its right hand, a curl of light drawn from it.
            BRUSH -> {
                c.drawCircle(26f, 30f, 7f, p)
                c.drawLine(26f, 37f, 28f, 64f, p)
                c.drawLine(28f, 64f, 18f, 88f, p); c.drawLine(28f, 64f, 38f, 88f, p)
                c.drawLine(27f, 44f, 16f, 60f, p); c.drawLine(27f, 44f, 42f, 34f, p)
                path.moveTo(44f, 32f)
                path.cubicTo(52f, 18f, 70f, 12f, 80f, 18f)
                path.cubicTo(92f, 26f, 86f, 44f, 74f, 44f)
                path.cubicTo(62f, 44f, 62f, 30f, 74f, 30f)
                c.drawPath(path, p)
            }
            UNWIND -> {
                c.drawCircle(50f, 50f, 24f, p)
                c.drawArc(RectF(12f, 12f, 88f, 88f), 200f, 140f, false, p)
                c.drawArc(RectF(12f, 12f, 88f, 88f), 20f, 140f, false, p)
            }
        }
        c.restore()
    }
}
