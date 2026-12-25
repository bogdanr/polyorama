package io.github.bogdanr.polyorama.remote.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * The app's icons: one family of round-capped line drawings in a 100x100 box, so they scale to
 * any size without a single bitmap or library (phone UI plan v4).
 *
 * The first block is a copy of the walls' own catalogue icons (`agent/launcher/Design.kt`,
 * `enum Icon`, same geometry), so a Library tile on the phone shows the very mark the wall menu
 * shows; [of] picks one by the catalogue's `icon` name. The second block is the phone's UI set
 * (navigation, transport, controls) in the same hand. Keep the copied block in sync with
 * `Design.kt` when a catalogue icon is added there.
 */
enum class Glyph(val filled: Boolean = false) {
    // ---- The walls' catalogue icons (copy of Design.kt Icon) ----
    POWER, POWER_ALL, SUN, KEYSTONE, IDENTIFY, FILM, SPARK, WAVES, GEAR, PLAY, PLEX, GLOBE, GRID, PULSE, APP,
    TAG, MOON, THERMO, LOCK, CLOCK, ROOM, GHOST, GRAVE, LAMP, CAMERA, FRAME, PONG, BUG, DUCK, HOOPS,
    // Bluetooth devices plan v1 (Design.kt Icon; the phone's own REMOTE stands for a remote).
    BT, SPEAKER, HEADPHONES, GAMEPAD, KEYS, HEADBAND, KEYBOARD,

    // ---- The phone's UI set ----
    HOME, LIBRARY, REMOTE, PLAY_TRI(true), PAUSE(true), STOP(true), PREV(true), NEXT(true),
    SEARCH, STAR, STAR_FILLED(true), CHECK, CLOSE, MORE(true), CHEVRON_RIGHT, CHEVRON_LEFT, CHEVRON_DOWN,
    BACK, MENU, TOUCHPAD, DPAD, WARNING, WIFI, PHONE, INFO, PLUS, MUSIC, UNDO, MINUS, CHEVRON_UP;

    fun draw(c: Canvas, r: RectF, paint: Paint) {
        val s = r.width() / 100f
        c.save()
        c.translate(r.left, r.top)
        c.scale(s, s)
        val p = Paint(paint).apply {
            strokeWidth = paint.strokeWidth / s
            if (filled) style = Paint.Style.FILL_AND_STROKE
        }
        val fill = Paint(p).apply { style = Paint.Style.FILL_AND_STROKE }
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
            // A framed picture: frame, mat, a hill and the sun.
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

            // ---- UI set ----
            HOME -> {
                path.moveTo(14f, 50f); path.lineTo(50f, 18f); path.lineTo(86f, 50f)
                path.moveTo(26f, 42f); path.lineTo(26f, 84f); path.lineTo(74f, 84f); path.lineTo(74f, 42f)
                c.drawPath(path, p)
                c.drawRoundRect(RectF(42f, 60f, 58f, 84f), 4f, 4f, p)
            }
            LIBRARY -> {
                c.drawRoundRect(RectF(14f, 14f, 44f, 44f), 8f, 8f, p)
                c.drawRoundRect(RectF(56f, 14f, 86f, 44f), 8f, 8f, p)
                c.drawRoundRect(RectF(14f, 56f, 44f, 86f), 8f, 8f, p)
                c.drawRoundRect(RectF(56f, 56f, 86f, 86f), 8f, 8f, p)
            }
            REMOTE -> {
                c.drawRoundRect(RectF(30f, 8f, 70f, 92f), 16f, 16f, p)
                c.drawCircle(50f, 36f, 10f, p)
                c.drawCircle(50f, 64f, 2.5f, fill)
                c.drawCircle(50f, 76f, 2.5f, fill)
            }
            PLAY_TRI -> {
                path.moveTo(34f, 22f); path.lineTo(78f, 50f); path.lineTo(34f, 78f); path.close()
                c.drawPath(path, p)
            }
            PAUSE -> {
                c.drawRoundRect(RectF(28f, 22f, 42f, 78f), 4f, 4f, p)
                c.drawRoundRect(RectF(58f, 22f, 72f, 78f), 4f, 4f, p)
            }
            STOP -> c.drawRoundRect(RectF(26f, 26f, 74f, 74f), 8f, 8f, p)
            PREV -> {
                c.drawRoundRect(RectF(22f, 24f, 30f, 76f), 3f, 3f, p)
                path.moveTo(78f, 24f); path.lineTo(38f, 50f); path.lineTo(78f, 76f); path.close()
                c.drawPath(path, p)
            }
            NEXT -> {
                c.drawRoundRect(RectF(70f, 24f, 78f, 76f), 3f, 3f, p)
                path.moveTo(22f, 24f); path.lineTo(62f, 50f); path.lineTo(22f, 76f); path.close()
                c.drawPath(path, p)
            }
            SEARCH -> {
                c.drawCircle(44f, 44f, 24f, p)
                c.drawLine(62f, 62f, 84f, 84f, p)
            }
            STAR, STAR_FILLED -> {
                for (i in 0 until 10) {
                    val a = Math.toRadians(-90.0 + i * 36.0)
                    val rr = if (i % 2 == 0) 38f else 16f
                    val x = 50f + Math.cos(a).toFloat() * rr
                    val y = 54f + Math.sin(a).toFloat() * rr
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                c.drawPath(path, p)
            }
            CHECK -> {
                path.moveTo(20f, 52f); path.lineTo(40f, 72f); path.lineTo(80f, 30f)
                c.drawPath(path, p)
            }
            CLOSE -> {
                c.drawLine(26f, 26f, 74f, 74f, p)
                c.drawLine(74f, 26f, 26f, 74f, p)
            }
            MORE -> {
                c.drawCircle(24f, 50f, 6f, p); c.drawCircle(50f, 50f, 6f, p); c.drawCircle(76f, 50f, 6f, p)
            }
            CHEVRON_RIGHT -> { path.moveTo(38f, 22f); path.lineTo(66f, 50f); path.lineTo(38f, 78f); c.drawPath(path, p) }
            CHEVRON_LEFT -> { path.moveTo(62f, 22f); path.lineTo(34f, 50f); path.lineTo(62f, 78f); c.drawPath(path, p) }
            CHEVRON_DOWN -> { path.moveTo(22f, 38f); path.lineTo(50f, 66f); path.lineTo(78f, 38f); c.drawPath(path, p) }
            CHEVRON_UP -> { path.moveTo(22f, 62f); path.lineTo(50f, 34f); path.lineTo(78f, 62f); c.drawPath(path, p) }
            MINUS -> c.drawLine(20f, 50f, 80f, 50f, p)
            BACK -> {
                // A U-turn arrow: the TV remote's "back".
                path.moveTo(36f, 22f); path.lineTo(18f, 40f); path.lineTo(36f, 58f)
                c.drawPath(path, p)
                val q = Path()
                q.moveTo(18f, 40f); q.lineTo(62f, 40f)
                q.arcTo(RectF(42f, 40f, 82f, 80f), -90f, 180f, false)
                q.lineTo(30f, 80f)
                c.drawPath(q, p)
            }
            MENU -> {
                c.drawLine(18f, 28f, 82f, 28f, p); c.drawLine(18f, 50f, 82f, 50f, p); c.drawLine(18f, 72f, 82f, 72f, p)
            }
            TOUCHPAD -> {
                c.drawRoundRect(RectF(12f, 20f, 88f, 80f), 12f, 12f, p)
                c.drawCircle(50f, 50f, 7f, fill)
                c.drawArc(RectF(32f, 32f, 68f, 68f), 200f, 140f, false, p)
            }
            DPAD -> {
                path.moveTo(38f, 12f); path.lineTo(62f, 12f); path.lineTo(62f, 38f); path.lineTo(88f, 38f)
                path.lineTo(88f, 62f); path.lineTo(62f, 62f); path.lineTo(62f, 88f); path.lineTo(38f, 88f)
                path.lineTo(38f, 62f); path.lineTo(12f, 62f); path.lineTo(12f, 38f); path.lineTo(38f, 38f); path.close()
                c.drawPath(path, p)
                c.drawCircle(50f, 50f, 5f, fill)
            }
            WARNING -> {
                path.moveTo(50f, 14f); path.lineTo(90f, 84f); path.lineTo(10f, 84f); path.close()
                c.drawPath(path, p)
                c.drawLine(50f, 40f, 50f, 60f, p)
                c.drawCircle(50f, 72f, 2.5f, fill)
            }
            WIFI -> {
                c.drawArc(RectF(10f, 26f, 90f, 106f), 225f, 90f, false, p)
                c.drawArc(RectF(26f, 42f, 74f, 90f), 225f, 90f, false, p)
                c.drawCircle(50f, 76f, 5f, fill)
            }
            PHONE -> {
                c.drawRoundRect(RectF(28f, 8f, 72f, 92f), 12f, 12f, p)
                c.drawLine(44f, 80f, 56f, 80f, p)
            }
            INFO -> {
                c.drawCircle(50f, 50f, 36f, p)
                c.drawLine(50f, 46f, 50f, 70f, p)
                c.drawCircle(50f, 32f, 2.5f, fill)
            }
            PLUS -> {
                c.drawLine(50f, 20f, 50f, 80f, p)
                c.drawLine(20f, 50f, 80f, 50f, p)
            }
            MUSIC -> {
                c.drawOval(RectF(18f, 64f, 42f, 82f), p)
                c.drawOval(RectF(58f, 56f, 82f, 74f), p)
                path.moveTo(42f, 72f); path.lineTo(42f, 22f); path.lineTo(82f, 14f); path.lineTo(82f, 64f)
                c.drawPath(path, p)
                c.drawLine(42f, 34f, 82f, 26f, p)
            }
            UNDO -> {
                path.moveTo(34f, 20f); path.lineTo(16f, 38f); path.lineTo(34f, 56f)
                c.drawPath(path, p)
                val q = Path()
                q.moveTo(16f, 38f); q.lineTo(58f, 38f)
                q.arcTo(RectF(38f, 38f, 82f, 82f), -90f, 180f, false)
                q.lineTo(40f, 82f)
                c.drawPath(q, p)
            }
        }
        c.restore()
    }

    companion object {
        /** The catalogue's `icon` field (`ghost`, `waves`, `real` = a picture, not a line icon). */
        fun of(name: String?): Glyph? = values().firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

/** A [Glyph] as a Drawable: any size, one colour, stroke width in px. */
class GlyphDrawable(
    val glyph: Glyph,
    color: Int,
    private val sizePx: Int,
    strokePx: Float,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = strokePx
        this.color = color
    }
    private val box = RectF()

    var color: Int
        get() = paint.color
        set(v) { paint.color = v; invalidateSelf() }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = minOf(b.width(), b.height()).toFloat()
        val inset = paint.strokeWidth / 2f
        box.set(b.exactCenterX() - side / 2 + inset, b.exactCenterY() - side / 2 + inset,
            b.exactCenterX() + side / 2 - inset, b.exactCenterY() + side / 2 - inset)
        glyph.draw(canvas, box, paint)
    }

    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
