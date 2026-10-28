package io.github.bogdanr.polyorama.agent.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.photos.Salon
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Photos from the server to GL textures, RAM only (photo gallery plan v1 1.6, D9; spike 0.2′).
 *
 *  - One background thread fetches the server's preview, its faces and (optionally) its label
 *    info, and decodes it down to about one wall ([TARGET_SHORT] px on the short side: the
 *    ~1440 px preview at inSampleSize 2 = 1280x720, ~76 ms on the unit).
 *  - The GL thread calls [uploadOne] once per frame: at most one texture upload (+ mipmaps,
 *    ~7 ms) per frame, so a change never stalls the picture. The bitmap is dropped after upload.
 *  - [maxLongPx] (> 0) decodes and scales a photo down to the size it is shown at (the gallery's
 *    biggest frame, ~400 px), not to a whole wall: ~0.6 MB of texture instead of ~4.9 MB.
 *  - Nothing is written to storage (art collections bring their own [fetch], from their
 *    offline cache). Only what the scene [want]s is kept, plus [spare] recently
 *    dropped photos; everything else is freed at once (the GPU memory stays flat over hours:
 *    keeping old photos up to a big budget made it climb ~75 MB in 7 minutes on p1).
 *    [budgetBytes] is a hard ceiling on top of that.
 *  - [release] (GL thread) deletes every texture when the scene stops.
 */
class PhotoLoader(
    private val client: ImmichClient,
    private val budgetBytes: Long = 48L * 1024 * 1024,
    private val withInfo: Boolean = false,
    private val spare: Int = 2,
    /** What to fetch for an id (Constelația's side layer uses the small kinds, no faces). */
    private val source: Source = Source.PREVIEW,
    /** Fetches an id's image instead of Immich (art collections: the offline cache); no faces, no info. */
    private val fetch: ((String) -> ByteArray)? = null,
) {
    enum class Source { PREVIEW, THUMBNAIL, PERSON }

    /** Longest side to decode to (0 = about one wall, [TARGET_SHORT] on the short side). */
    @Volatile var maxLongPx = 0
    companion object {
        const val TARGET_SHORT = 720
    }

    /** A loaded photo. [tex] is 0 until uploaded; [faces]/[info] as fetched (may be empty/null). */
    class Photo(
        val id: String,
        val width: Int,
        val height: Int,
        val faces: List<Salon.Box>,
        val info: ImmichClient.Info?,
        val fetchMs: Long,
        val decodeMs: Long,
    ) {
        @Volatile var tex = 0
            internal set
        /** Mean and 95th-percentile luma (0..1, sRGB), measured at decode: the art gallery's tone. */
        var lumaMean = 0.4f
            internal set
        var lumaP95 = 0.9f
            internal set
        @Volatile internal var bitmap: Bitmap? = null
        val aspect get() = width.toFloat() / height
        val bytes get() = width.toLong() * height * 4 * 4 / 3 // RGBA + mipmaps
    }

    private val queue = LinkedBlockingDeque<String>()
    private val photos = LinkedHashMap<String, Photo>(16, 0.75f, true) // access order = LRU
    private val failed = HashMap<String, Long>()
    @Volatile private var wanted: Set<String> = emptySet()
    @Volatile private var running = true
    @Volatile var lastError: String? = null
        private set

    private val worker = Thread({ loop() }, "photo-loader").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }

    init { worker.start() }

    /**
     * The photos the scene needs, most urgent first: missing ones are queued in this order,
     * loaded ones outside the set become evictable.
     */
    fun want(ids: List<String>) {
        wanted = ids.toHashSet()
        synchronized(this) {
            evict()
            queue.clear()
            val now = SystemClock.elapsedRealtime()
            for (id in ids) if (id !in photos && (failed[id]?.let { now - it > 60_000 } != false)) queue.addLast(id)
        }
    }

    /** Load [id] ahead of everything else (the next frame to change). */
    fun urgent(id: String) = synchronized(this) {
        if (id !in photos) { queue.remove(id); queue.addFirst(id) }
    }

    /** The photo if loaded (decoded or uploaded). */
    fun get(id: String): Photo? = synchronized(this) { photos[id] }

    /** Uploaded and ready to draw. */
    fun ready(id: String): Boolean = get(id)?.tex?.let { it != 0 } == true

    val loadedCount: Int get() = synchronized(this) { photos.size }
    val usedBytes: Long get() = synchronized(this) { photos.values.sumOf { it.bytes } }

    private fun loop() {
        while (running) {
            val id = try { queue.pollFirst(1, TimeUnit.SECONDS) } catch (e: InterruptedException) { null } ?: continue
            if (synchronized(this) { id in photos }) continue
            try {
                val p = load(id)
                synchronized(this) {
                    photos[id] = p
                    failed.remove(id)
                    evict()
                }
                lastError = null
            } catch (e: Exception) {
                synchronized(this) { failed[id] = SystemClock.elapsedRealtime() }
                lastError = e.message ?: e.javaClass.simpleName
                if (e is ImmichClient.ApiError && e.code <= 0) {
                    // No server: wait instead of spinning through the queue.
                    try { Thread.sleep(maxOf(2000L, client.backoffMs())) } catch (_: InterruptedException) {}
                }
            }
        }
    }

    private fun load(id: String): Photo {
        val t0 = SystemClock.elapsedRealtime()
        val own = fetch
        val jpeg = if (own != null) own(id) else when (source) {
            Source.PREVIEW -> client.preview(id)
            Source.THUMBNAIL -> client.thumbnail(id)
            Source.PERSON -> client.personThumbnail(id)
        }
        val faces = if (own != null || source != Source.PREVIEW) emptyList() else try { client.faces(id) } catch (e: ImmichClient.ApiError) { emptyList() }
        val info = if (own == null && withInfo) try { client.info(id) } catch (e: ImmichClient.ApiError) { null } else null
        val t1 = SystemClock.elapsedRealtime()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalStateException("not an image")
        val maxLong = maxLongPx
        var sample = 1
        if (maxLong > 0) {
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxLong) sample *= 2
        } else {
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TARGET_SHORT) sample *= 2
        }
        var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: throw IllegalStateException("decode failed")
        val long = maxOf(bmp.width, bmp.height)
        if (maxLong > 0 && long > maxLong * 5 / 4) {
            val k = maxLong.toFloat() / long
            val scaled = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * k).toInt()), maxOf(1, (bmp.height * k).toInt()), true)
            if (scaled !== bmp) { bmp.recycle(); bmp = scaled }
        }
        val t2 = SystemClock.elapsedRealtime()
        val (mean, p95) = luma(bmp)
        return Photo(id, bmp.width, bmp.height, faces, info, t1 - t0, t2 - t1).also { it.bitmap = bmp; it.lumaMean = mean; it.lumaP95 = p95 }
    }

    /** Mean and 95th-percentile luma of [bmp], from a 32 x 32 thumbnail (a few ms). */
    private fun luma(bmp: Bitmap): Pair<Float, Float> {
        val s = Bitmap.createScaledBitmap(bmp, 32, 32, true)
        val px = IntArray(32 * 32)
        s.getPixels(px, 0, 32, 0, 0, 32, 32)
        if (s !== bmp) s.recycle()
        val l = FloatArray(px.size) { i ->
            val c = px[i]
            (0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)) / 255f
        }
        val mean = l.average().toFloat()
        l.sort()
        return mean to l[(l.size * 0.95f).toInt().coerceAtMost(l.size - 1)]
    }

    /**
     * Drop what the scene no longer wants, oldest first, keeping at most [spare] of them, then
     * (least recently used, unwanted first) until under [budgetBytes]. Caller holds the lock.
     */
    private fun evict() {
        val w = wanted
        var extra = photos.keys.count { it !in w } - spare
        var used = photos.values.sumOf { it.bytes }
        val it = photos.entries.iterator()
        while (it.hasNext() && (extra > 0 || used > budgetBytes)) {
            val e = it.next()
            val unwanted = e.key !in w
            if (!unwanted && extra > 0) continue // first the unwanted ones
            if (!unwanted && used <= budgetBytes) continue
            drop(e.value)
            used -= e.value.bytes
            if (unwanted) extra--
            it.remove()
        }
    }

    private fun drop(p: Photo) {
        p.bitmap?.recycle(); p.bitmap = null
        if (p.tex != 0) { pendingDelete += p.tex; p.tex = 0 }
    }

    private val pendingDelete = ArrayList<Int>()

    /**
     * GL thread, once per frame: delete evicted textures, then upload at most one decoded photo
     * (wanted ones first). Returns the id uploaded, or null.
     */
    fun uploadOne(): String? {
        val (dead, next) = synchronized(this) {
            val d = pendingDelete.toIntArray().also { pendingDelete.clear() }
            d to (photos.values.firstOrNull { it.tex == 0 && it.bitmap != null && it.id in wanted }
                ?: photos.values.firstOrNull { it.tex == 0 && it.bitmap != null })
        }
        if (dead.isNotEmpty()) GLES20.glDeleteTextures(dead.size, dead, 0)
        val p = next ?: return null
        val bmp = p.bitmap ?: return null
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        synchronized(this) {
            if (photos[p.id] === p) { p.tex = ids[0]; p.bitmap = null } else GLES20.glDeleteTextures(1, ids, 0)
        }
        bmp.recycle()
        return p.id
    }

    /**
     * GL thread: delete every texture and forget every photo (scene stopped or GL context lost).
     * Without a current context ([glAlive] false) the names are returned instead, for the caller
     * to delete once its context is current again (or to drop with a new context).
     */
    fun release(glAlive: Boolean = true): IntArray {
        val texes = synchronized(this) {
            val t = photos.values.map { it.tex }.filter { it != 0 } + pendingDelete
            for (p in photos.values) { p.bitmap?.recycle(); p.bitmap = null }
            photos.clear(); pendingDelete.clear(); queue.clear()
            t.toIntArray()
        }
        if (!glAlive) return texes
        if (texes.isNotEmpty()) GLES20.glDeleteTextures(texes.size, texes, 0)
        return IntArray(0)
    }

    /** Stop the worker (after [release]). */
    fun close() {
        running = false
        worker.interrupt()
        AgentLog.add("photos: loader closed")
    }

    /**
     * Diagnostics without GL (`POST /api/immich/selftest`): fetch + decode [ids] one by one on the
     * calling thread, nothing kept. Per photo: (fetch ms, decode ms, decoded w x h).
     */
    fun probe(ids: List<String>): List<Triple<Long, Long, String>> = ids.map { id ->
        val p = load(id)
        p.bitmap?.recycle()
        Triple(p.fetchMs, p.decodeMs, "${p.width}x${p.height}")
    }
}
