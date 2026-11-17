package io.github.bogdanr.polyorama.core.video

/**
 * The ambient video player's data model (plan `2026-10-19-polyorama-curtain-shadows-v1`, Part B0).
 *
 * Everything here is pure: no Android, no GL, no file IO. The player on the unit turns these
 * numbers into uniforms; the web UI edits them; the host pipeline is only needed when a source
 * cannot be played as-is (see [needsReencode]).
 *
 * Coordinates are source-normalised (0..1) so one config works for any resolution.
 */

/** Crop rectangle in source-normalised coordinates. `x1`/`y1` are exclusive edges. */
data class Crop(
    val x0: Double = 0.0,
    val y0: Double = 0.0,
    val x1: Double = 1.0,
    val y1: Double = 1.0,
) {
    val width: Double get() = x1 - x0
    val height: Double get() = y1 - y0

    /** True when the rect is inside the frame and has a usable area. */
    val valid: Boolean get() = width > 0.02 && height > 0.02 && x0 >= 0.0 && y0 >= 0.0 && x1 <= 1.0 && y1 <= 1.0

    /** Clamp to the frame, keeping at least [MIN] of each side, so a bad edit cannot blank the wall. */
    fun clamped(): Crop {
        val a = x0.coerceIn(0.0, 1.0 - MIN)
        val b = x1.coerceIn(a + MIN, 1.0)
        val c = y0.coerceIn(0.0, 1.0 - MIN)
        val d = y1.coerceIn(c + MIN, 1.0)
        return Crop(a, c, b, d)
    }

    /** Aspect ratio of the cropped region for a source of [srcW] x [srcH]. */
    fun aspect(srcW: Int, srcH: Int): Double =
        if (srcW <= 0 || srcH <= 0) 1.0 else (width * srcW) / (height * srcH)

    companion object {
        const val MIN = 0.05
        val FULL = Crop()
    }
}

/** Where the picture sits on the wall, on top of the aspect-correct fit. */
data class Placement(
    val scale: Double = 1.0,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val mirror: Boolean = false,
) {
    fun clamped(): Placement = Placement(scale.coerceIn(0.2, 3.0), x.coerceIn(-1.0, 1.0), y.coerceIn(-1.0, 1.0), mirror)
}

/** The look applied by the player's fragment shader. Defaults are "no change". */
data class VideoLook(
    /** 0 = full colour, 1 = greyscale. */
    val desaturate: Double = 0.0,
    /** 1 = unchanged. */
    val contrast: Double = 1.0,
    /** 1 = unchanged. */
    val brightness: Double = 1.0,
    /** 1 = unchanged; < 1 lifts shadows, > 1 deepens them. */
    val gamma: Double = 1.0,
    /** -1 cool .. 0 neutral .. +1 warm. */
    val tint: Double = 0.0,
    /** 0 = off. Above 0 the luma is pushed through a soft step: this is the live silhouette matte. */
    val threshold: Double = 0.0,
    /** Invert the matte, for backlit subjects (bright background, dark figure). */
    val invert: Boolean = false,
    /** 0 = off .. 1 = strong edge falloff. Uses the same rounded-corner shape as FrameFade. */
    val vignette: Double = 0.0,
    /** Reveal fade in/out length in seconds; 0 = cut. */
    val fadeS: Double = 0.0,
) {
    fun clamped(): VideoLook = VideoLook(
        desaturate = desaturate.coerceIn(0.0, 1.0),
        contrast = contrast.coerceIn(0.2, 3.0),
        brightness = brightness.coerceIn(0.1, 2.0),
        gamma = gamma.coerceIn(0.3, 3.0),
        tint = tint.coerceIn(-1.0, 1.0),
        threshold = threshold.coerceIn(0.0, 1.0),
        invert = invert,
        vignette = vignette.coerceIn(0.0, 1.0),
        fadeS = fadeS.coerceIn(0.0, 60.0),
    )

    /** True when the shader can skip the whole look chain. */
    val neutral: Boolean
        get() = desaturate == 0.0 && contrast == 1.0 && brightness == 1.0 && gamma == 1.0 &&
            tint == 0.0 && threshold == 0.0 && !invert && vignette == 0.0
}

/** How the clip restarts when it reaches its out-point. */
enum class LoopMode {
    /**
     * Fade to black before the out-point, jump back, fade in again ([VideoTiming.fadeAlpha]). The
     * name is from when the last frame was frozen and cross-faded into the start; the owner asked
     * for 'just a simple fade to black', and stored clips keep the name.
     */
    FREEZE,

    /** Jump straight back to the in-point. Only for clips whose ends already match. */
    CUT,

    /** Stop at the out-point and hold the last frame. */
    OFF,
}

/**
 * One clip in the playlist: which file, which part of it, how it looks, how it loops.
 *
 * [endS] of 0 means "to the end of the file". Times are seconds from the file start.
 */
data class VideoClip(
    val file: String,
    val crop: Crop = Crop.FULL,
    val startS: Double = 0.0,
    val endS: Double = 0.0,
    val loop: LoopMode = LoopMode.FREEZE,
    val placement: Placement = Placement(),
    val look: VideoLook = VideoLook(),
    /** Play the file's audio track. Off by default: the synth pad owns the sound in adult scenes. */
    val audio: Boolean = false,
    /** Display name in the picker; falls back to the file name. */
    val title: String = "",
) {
    val name: String get() = title.ifBlank { file.substringAfterLast('/') }

    /** Length of the played window, given the file's duration. */
    fun windowS(durationS: Double): Double {
        val a = startS.coerceIn(0.0, maxOf(0.0, durationS))
        val b = if (endS <= 0.0) durationS else endS.coerceIn(a, durationS)
        return maxOf(0.0, b - a)
    }

    fun clamped(durationS: Double): VideoClip {
        val a = startS.coerceIn(0.0, maxOf(0.0, durationS - 0.1))
        // An out-point at or past the end of the file means "play to the end": keep the 0 sentinel.
        val b = if (endS <= 0.0 || endS >= durationS) 0.0 else endS.coerceIn(a + 0.1, durationS)
        return copy(crop = crop.clamped(), startS = a, endS = b, placement = placement.clamped(), look = look.clamped())
    }

    /** The part of this clip that belongs to the clip itself, not to the wall it plays on. */
    fun edit(): ClipEdit = ClipEdit(crop, startS, endS, loop, look, audio, title)

    /** This playlist entry (file, placement) showing [e], the clip's shared edit. */
    fun with(e: ClipEdit): VideoClip =
        copy(crop = e.crop, startS = e.startS, endS = e.endS, loop = e.loop, look = e.look, audio = e.audio, title = e.title)

    // --- compact encoding: one line, settings/cluster friendly -------------------------------

    fun encode(): String = buildString {
        append("f=").append(esc(file))
        append(";c=").append(fmt(crop.x0)).append(',').append(fmt(crop.y0)).append(',')
            .append(fmt(crop.x1)).append(',').append(fmt(crop.y1))
        append(";t=").append(fmt(startS)).append(',').append(fmt(endS))
        append(";l=").append(loop.name.lowercase())
        append(";p=").append(fmt(placement.scale)).append(',').append(fmt(placement.x)).append(',')
            .append(fmt(placement.y)).append(',').append(if (placement.mirror) 1 else 0)
        append(";k=").append(fmt(look.desaturate)).append(',').append(fmt(look.contrast)).append(',')
            .append(fmt(look.brightness)).append(',').append(fmt(look.gamma)).append(',')
            .append(fmt(look.tint)).append(',').append(fmt(look.threshold)).append(',')
            .append(if (look.invert) 1 else 0).append(',').append(fmt(look.vignette)).append(',')
            .append(fmt(look.fadeS))
        append(";a=").append(if (audio) 1 else 0)
        if (title.isNotBlank()) append(";n=").append(esc(title))
    }

    companion object {
        fun decode(s: String): VideoClip? {
            if (s.isBlank()) return null
            val m = HashMap<String, String>()
            for (part in s.split(';')) {
                val i = part.indexOf('=')
                if (i > 0) m[part.substring(0, i)] = part.substring(i + 1)
            }
            val file = unesc(m["f"] ?: return null)
            if (file.isBlank()) return null
            val c = nums(m["c"], 4) ?: listOf(0.0, 0.0, 1.0, 1.0)
            val t = nums(m["t"], 2) ?: listOf(0.0, 0.0)
            val p = nums(m["p"], 4) ?: listOf(1.0, 0.0, 0.0, 0.0)
            val k = nums(m["k"], 9) ?: listOf(0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0)
            val loop = LoopMode.values().firstOrNull { it.name.equals(m["l"], true) } ?: LoopMode.FREEZE
            return VideoClip(
                file = file,
                crop = Crop(c[0], c[1], c[2], c[3]),
                startS = t[0],
                endS = t[1],
                loop = loop,
                placement = Placement(p[0], p[1], p[2], p[3] != 0.0),
                look = VideoLook(
                    desaturate = k[0], contrast = k[1], brightness = k[2], gamma = k[3],
                    tint = k[4], threshold = k[5], invert = k[6] != 0.0, vignette = k[7], fadeS = k[8],
                ),
                audio = m["a"] == "1",
                title = unesc(m["n"] ?: ""),
            )
        }

        private fun nums(s: String?, n: Int): List<Double>? {
            if (s == null) return null
            val v = s.split(',').mapNotNull { it.trim().toDoubleOrNull() }
            return if (v.size == n) v else null
        }

        private fun fmt(d: Double): String {
            val r = Math.round(d * 10000.0) / 10000.0
            return if (r == Math.floor(r) && !r.isInfinite()) r.toLong().toString() else r.toString()
        }

        private fun esc(s: String): String = s.replace("\\", "\\\\").replace(";", "\\s").replace("=", "\\e")

        private fun unesc(s: String): String {
            val b = StringBuilder()
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                if (ch == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        's' -> b.append(';')
                        'e' -> b.append('=')
                        '\\' -> b.append('\\')
                        else -> b.append(s[i + 1])
                    }
                    i += 2
                } else {
                    b.append(ch); i++
                }
            }
            return b.toString()
        }
    }
}

/**
 * What was done to a clip in the editor: the part of it that plays, its crop, look, loop and sound.
 * One per clip for the whole home (cluster document, `video.<file>`): every projector that plays
 * the clip shows the same edit, and keeps only where the picture sits on its own wall
 * ([Placement], in its playlist).
 */
data class ClipEdit(
    val crop: Crop = Crop.FULL,
    val startS: Double = 0.0,
    val endS: Double = 0.0,
    val loop: LoopMode = LoopMode.FREEZE,
    val look: VideoLook = VideoLook(),
    val audio: Boolean = false,
    val title: String = "",
) {
    /** Nothing was changed: not worth a place in the document. */
    val untouched: Boolean get() = this == NONE

    /** Kept inside the file ([durationS]; 0 = unknown: the in/out points are only put in order). */
    fun clamped(durationS: Double): ClipEdit {
        if (durationS > 0.0) return VideoClip("x").with(this).clamped(durationS).edit()
        val a = maxOf(0.0, startS)
        val b = if (endS <= 0.0) 0.0 else maxOf(endS, a + 0.1)
        return copy(crop = crop.clamped(), startS = a, endS = b, look = look.clamped())
    }

    /**
     * The same part of the picture after the clip's file was cut down to start at [cutFromS] of
     * what it was and to last [newDurationS]: the in and out points move with it.
     */
    fun afterCut(cutFromS: Double, newDurationS: Double): ClipEdit =
        copy(startS = maxOf(0.0, startS - cutFromS), endS = if (endS <= 0.0) 0.0 else maxOf(0.0, endS - cutFromS)).clamped(newDurationS)

    /** The clip line without the file and the placement groups ([VideoClip.encode]). */
    fun encode(): String = VideoClip("x").with(this).encode().split(';')
        .filter { !it.startsWith("f=") && !it.startsWith("p=") }.joinToString(";")

    companion object {
        val NONE = ClipEdit()

        /** Never null for text: a group that is missing or malformed keeps its default. */
        fun decode(s: String?): ClipEdit? = if (s == null) null else VideoClip.decode("f=x;$s")?.edit()
    }
}

/** Named one-tap looks. The player applies them; the UI offers them as buttons. */
object VideoPresets {
    /** Grey figure behind fabric: the curtain shadow look. */
    val CURTAIN = VideoLook(
        desaturate = 1.0, contrast = 1.3, brightness = 0.85, gamma = 1.1,
        threshold = 0.35, vignette = 0.55, fadeS = 8.0,
    )

    /** Dim colour, soft edges: an ambient wall. */
    val AMBIENT = VideoLook(
        desaturate = 0.0, contrast = 1.05, brightness = 0.9, gamma = 1.0,
        tint = 0.15, vignette = 0.4, fadeS = 12.0,
    )

    /** Untouched, for checking a clip before styling it. */
    val PLAIN = VideoLook()

    fun byName(n: String): VideoLook? = when (n.lowercase()) {
        "curtain" -> CURTAIN
        "ambient" -> AMBIENT
        "plain" -> PLAIN
        else -> null
    }
}

/**
 * Geometry: fit a cropped source into the wall without stretching, then apply [Placement].
 *
 * Returns the quad's centre and half-size in wall-normalised coordinates (-1..1 on the short
 * axis, so the caller can multiply by the wall's half-extents).
 */
object VideoFit {
    /** @param cropAspect width/height of the cropped source. @param wallAspect width/height of the wall. */
    fun quad(cropAspect: Double, wallAspect: Double, p: Placement): Quad {
        val a = if (cropAspect <= 0.0) 1.0 else cropAspect
        val w = if (wallAspect <= 0.0) 16.0 / 9.0 else wallAspect
        // Fit inside the wall: if the picture is wider than the wall, match width, else match height.
        var halfW: Double
        var halfH: Double
        if (a >= w) {
            halfW = 1.0
            halfH = w / a
        } else {
            halfH = 1.0
            halfW = a / w
        }
        val s = p.scale.coerceIn(0.2, 3.0)
        halfW *= s
        halfH *= s
        return Quad(cx = p.x.coerceIn(-1.0, 1.0), cy = p.y.coerceIn(-1.0, 1.0), halfW = halfW, halfH = halfH)
    }

    data class Quad(val cx: Double, val cy: Double, val halfW: Double, val halfH: Double)
}

/**
 * Playback timing. Pure functions so the loop and the reveal fade can be tested without a decoder.
 */
object VideoTiming {
    /**
     * Where in the file we should be, [elapsedS] seconds after the clip started.
     *
     * For [LoopMode.OFF] the result is clamped to the out-point.
     */
    fun positionS(elapsedS: Double, clip: VideoClip, durationS: Double): Double {
        val start = clip.startS.coerceIn(0.0, maxOf(0.0, durationS))
        val len = clip.windowS(durationS)
        if (len <= 0.0) return start
        val e = maxOf(0.0, elapsedS)
        return when (clip.loop) {
            LoopMode.OFF -> start + e.coerceAtMost(len)
            LoopMode.CUT, LoopMode.FREEZE -> start + (e % len)
        }
    }

    /** Seconds since the current loop iteration began. */
    fun sinceLoopS(elapsedS: Double, clip: VideoClip, durationS: Double): Double {
        val len = clip.windowS(durationS)
        if (len <= 0.0) return 0.0
        return maxOf(0.0, elapsedS) % len
    }

    /**
     * How much of the picture shows at [positionS] of the file: up from black after the in-point
     * and down to black before the out-point, over the clip's fade (a third of the kept part at
     * most, so a short clip is never all fade). 1.0 with no fade, and for [LoopMode.CUT], which
     * jumps back with nothing in between.
     */
    fun fadeAlpha(positionS: Double, clip: VideoClip, durationS: Double): Double {
        val fade = clip.look.fadeS
        if (fade <= 0.0 || clip.loop == LoopMode.CUT) return 1.0
        val len = clip.windowS(durationS)
        if (len <= 0.0) return 1.0
        val f = minOf(fade, len / 3.0)
        val t = (positionS - clip.startS.coerceIn(0.0, maxOf(0.0, durationS))).coerceIn(0.0, len)
        return minOf(t / f, (len - t) / f).coerceIn(0.0, 1.0)
    }

    /**
     * Reveal alpha for the whole clip: 0 at the start, 1 after [fadeS], and back down to 0 in the
     * last [fadeS] before the out-point. 1.0 when the fade is off.
     */
    fun revealAlpha(elapsedS: Double, clip: VideoClip, durationS: Double): Double {
        val f = clip.look.fadeS
        if (f <= 0.0) return 1.0
        val len = clip.windowS(durationS)
        if (len <= 0.0) return 1.0
        val e = maxOf(0.0, elapsedS)
        val inA = (e / f).coerceIn(0.0, 1.0)
        if (clip.loop != LoopMode.OFF) return inA
        val outA = ((len - e) / f).coerceIn(0.0, 1.0)
        return minOf(inA, outA)
    }
}
