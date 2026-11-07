package io.github.bogdanr.polyorama.agent.scene.gfx

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import io.github.bogdanr.polyorama.agent.scene.SceneStats
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.min
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Shared GL toolkit for the scenes (plan light-fixtures v7, 1.2): the one attribute-less VAO,
 * texture loading with mipmaps, and a tileable 3D noise volume generated on the device (no APK
 * cost). Everything here runs on the GL thread.
 */
object Gfx {
    /** An empty VAO: the vertex shaders build their quad from gl_VertexID. One per drawer and context. */
    fun vao(): Int = IntArray(1).also { glGenVertexArrays(1, it, 0) }[0]

    /** A 2D texture from an asset image (PNG/WebP), mipmapped, wrapping in x (equirect maps). 0 on failure. */
    fun texture(ctx: Context, asset: String, wrapS: Int = GL_REPEAT): Int {
        val bmp = try {
            ctx.assets.open(asset).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false }) }
        } catch (e: Exception) {
            SceneStats.err("texture $asset: ${e.message}")
            null
        } ?: return 0
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bmp, 0)
        glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrapS)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        SceneHost.current.log("scene: texture $asset ${bmp.width}x${bmp.height}")
        bmp.recycle()
        return id
    }

    fun delete(tex: Int) {
        if (tex != 0) glDeleteTextures(1, intArrayOf(tex), 0)
    }

    /**
     * A 64³ RG8 volume that tiles in every direction, for surfaces computed *on the sphere* (no
     * seams, no pole pinch): R = smooth value-noise fbm (mottling, bands, clouds), G = cellular
     * noise, bright cells with dark lanes (granulation). Built once per install ([warm]), then cached.
     */
    fun noise3D(): Int {
        val data = noiseVolume
        val id = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_3D, id)
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        data.position(0)
        glTexImage3D(GL_TEXTURE_3D, 0, GL_RG8, N, N, N, 0, GL_RG, GL_UNSIGNED_BYTE, data)
        glGenerateMipmap(GL_TEXTURE_3D)
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        for (w in intArrayOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T, GL_TEXTURE_WRAP_R)) glTexParameteri(GL_TEXTURE_3D, w, GL_REPEAT)
        return id
    }

    private const val N = 64
    private const val CACHE = "noise64-v1.bin"
    @Volatile private var cacheDir: File? = null

    /**
     * Builds (or loads) the noise volume on a background thread at service start, so the GL
     * thread never computes it: it took 3.5 s on p2 (2026-10-12), a frozen frame just before p2
     * rebooted. The result is cached in the app's files: later starts read 512 KB instead.
     */
    fun warm(ctx: Context) {
        cacheDir = ctx.filesDir
        thread(name = "noise-warm", isDaemon = true, priority = Thread.MIN_PRIORITY) { noiseVolume }
    }

    private val noiseVolume: ByteBuffer by lazy {
        val size = N * N * N * 2
        val buf = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        val f = cacheDir?.let { File(it, CACHE) }
        if (f != null && f.length() == size.toLong()) {
            try {
                f.inputStream().use { s -> while (buf.hasRemaining() && s.channel.read(buf) > 0) Unit }
                if (!buf.hasRemaining()) { buf.position(0); return@lazy buf }
            } catch (e: Exception) { SceneHost.current.log("scene: noise cache unreadable: ${e.message}") }
            buf.clear()
        }
        build(buf)
        if (f != null) try {
            val tmp = File(f.path + ".tmp")
            buf.position(0)
            tmp.outputStream().use { s -> while (buf.hasRemaining()) s.channel.write(buf) }
            tmp.renameTo(f)
        } catch (e: Exception) { SceneHost.current.log("scene: noise cache not written: ${e.message}") }
        buf.position(0)
        buf
    }

    private fun build(buf: ByteBuffer) {
        val t0 = System.nanoTime()
        // Lattice values for value noise, periods 8, 16, 32 (all divide 64: tiles).
        fun h(x: Int, y: Int, z: Int, s: Int): Float {
            var k = (x * 73856093) xor (y * 19349663) xor (z * 83492791) xor (s * 2654435)
            k = (k xor (k ushr 13)) * 1274126177
            return ((k ushr 8) and 0xFFFF) / 65535f
        }
        fun value(x: Float, y: Float, z: Float, period: Int, s: Int): Float {
            val xi = floor(x).toInt(); val yi = floor(y).toInt(); val zi = floor(z).toInt()
            val fx = x - xi; val fy = y - yi; val fz = z - zi
            val ux = fx * fx * (3 - 2 * fx); val uy = fy * fy * (3 - 2 * fy); val uz = fz * fz * (3 - 2 * fz)
            fun c(i: Int, j: Int, k: Int) = h(Math.floorMod(xi + i, period), Math.floorMod(yi + j, period), Math.floorMod(zi + k, period), s)
            fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
            return lerp(
                lerp(lerp(c(0, 0, 0), c(1, 0, 0), ux), lerp(c(0, 1, 0), c(1, 1, 0), ux), uy),
                lerp(lerp(c(0, 0, 1), c(1, 0, 1), ux), lerp(c(0, 1, 1), c(1, 1, 1), ux), uy), uz)
        }
        // Cellular: one feature point per cell of a 16³ grid (cell = 4 voxels), wrapping.
        val cells = 16
        val cell = N / cells
        val fp = FloatArray(cells * cells * cells * 3) { i -> h(i, i / 3, 7, 99) }
        for (z in 0 until N) for (y in 0 until N) for (x in 0 until N) {
            var fbm = 0f; var amp = 0.5f; var norm = 0f
            for ((o, period) in intArrayOf(8, 16, 32).withIndex()) {
                val sc = period / N.toFloat()
                fbm += amp * value(x * sc, y * sc, z * sc, period, o)
                norm += amp; amp *= 0.5f
            }
            fbm /= norm
            val cx = x / cell; val cy = y / cell; val cz = z / cell
            var f1 = 9f; var f2 = 9f
            for (dz in -1..1) for (dy in -1..1) for (dx in -1..1) {
                val gx = cx + dx; val gy = cy + dy; val gz = cz + dz
                val i = (Math.floorMod(gx, cells) * cells * cells + Math.floorMod(gy, cells) * cells + Math.floorMod(gz, cells)) * 3
                val px = (gx + fp[i]) * cell; val py = (gy + fp[i + 1]) * cell; val pz = (gz + fp[i + 2]) * cell
                val d = sqrt((px - x) * (px - x) + (py - y) * (py - y) + (pz - z) * (pz - z)) / cell
                if (d < f1) { f2 = f1; f1 = d } else if (d < f2) f2 = d
            }
            // Bright cell interiors, dark narrow lanes where two cells meet.
            val gran = min(1f, (f2 - f1) * 1.6f)
            val i = ((z * N + y) * N + x) * 2
            buf.put(i, (fbm.coerceIn(0f, 1f) * 255).toInt().toByte())
            buf.put(i + 1, (gran.coerceIn(0f, 1f) * 255).toInt().toByte())
        }
        SceneHost.current.log("scene: noise volume built in ${(System.nanoTime() - t0) / 1_000_000} ms")
    }
}
