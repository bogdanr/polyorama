package io.github.bogdanr.polyorama.agent.scene

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.bogdanr.polyorama.core.light.MaskDef
import io.github.bogdanr.polyorama.core.light.MaskFit
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes a mask asset to a single-channel (ALPHA_8) field the size of the panel (plan
 * light-fixtures v3). A mask carries no colour: white = full light, black = none.
 *
 * Any resolution is accepted: the image is downscaled to fit 1280x720, centred, and the rest is
 * left black (letterbox/pillarbox); it is never upscaled. Oversized inputs are sampled down while
 * decoding, so a 4K asset never allocates a 4K bitmap. The result is cached per asset.
 */
object MaskLoader {
    private val cache = HashMap<String, ByteBuffer?>()

    /** The panel-sized alpha field for [def], or null if it can't be read. */
    fun load(ctx: Context, def: MaskDef, panelW: Int, panelH: Int): ByteBuffer? {
        if (def.kind != MaskDef.Kind.IMAGE || def.asset.isEmpty()) return null
        val key = "${def.asset}@${panelW}x$panelH"
        if (cache.containsKey(key)) return cache[key]
        val buf = try { decode(ctx, def.asset, panelW, panelH) } catch (e: Throwable) { null }
        cache[key] = buf
        return buf
    }

    private fun decode(ctx: Context, asset: String, panelW: Int, panelH: Int): ByteBuffer? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.assets.open(asset).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = MaskFit.sampleSize(bounds.outWidth, bounds.outHeight)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val src = ctx.assets.open(asset).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val fit = MaskFit.fit(src.width, src.height, panelW, panelH)
        val scaled = Bitmap.createScaledBitmap(src, fit.w, fit.h, true).extractAlpha()
        if (scaled !== src) src.recycle()
        // ALPHA_8: one byte per pixel, the mask value.
        val alpha = ByteBuffer.allocateDirect(fit.w * fit.h).order(ByteOrder.nativeOrder())
        scaled.copyPixelsToBuffer(alpha)
        scaled.recycle()
        alpha.rewind()
        val bytes = ByteArray(fit.w * fit.h)
        alpha.get(bytes)
        // Panel-sized, zero-filled (black margins), the mask placed at the centred rect.
        val out = ByteBuffer.allocateDirect(panelW * panelH).order(ByteOrder.nativeOrder())
        out.clear()
        for (y in 0 until fit.h) {
            out.position((fit.y + y) * panelW + fit.x)
            out.put(bytes, y * fit.w, fit.w)
        }
        out.rewind()
        return out
    }
}
