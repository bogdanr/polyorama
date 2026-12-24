package io.github.bogdanr.polyorama.agent.brand

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.bogdanr.polyorama.agent.AgentLog
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipInputStream

/**
 * The power-on logo (the picture u-boot shows before Android) becomes the splash's first frame,
 * so a wall goes from power to Polyorama without a vendor logo in between, rooted or not (owner
 * 2026-11-16: "half of my projectors don't have the static or the animated splash screen").
 *
 * Two homes, both writable without root:
 *  - H726 (HY450, HY450 Max, HY350 Max): `/oem/bootlogo.bmp` on the vendor's vfat `/oem`, rw for
 *    everyone (the provisioner's boot helper writes the same file on a first rooted boot).
 *  - H713 (HY300, HY350): `/bootlogo.bmp` in the boot-resource FAT16 partition `bootloader_a`,
 *    which Android never mounts. The whole eMMC node is rw for everyone (the provisioner relies on
 *    it), so the file is rewritten in place through it: the FAT is parsed and the logo's own
 *    clusters are the only bytes written; nothing in the partition moves (p8 by hand, 2026-11-15).
 *
 * Only the pixels change. The vendor's header stays (size, bit depth, row order, trailing bytes),
 * so u-boot reads a file of exactly the format it was built for: 24 or 32 bpp, bottom-up or
 * top-down, 720p or 1080p (p1's 1080p logo carries 2 extra bytes; p4's is 32 bpp top-down).
 * A logo that already shows our picture is left alone (a vendor logo differs on ~3.7 % of its
 * pixels, ours re-scaled elsewhere on 0.0 %). The first logo replaced is kept as
 * `/oem/polyorama/bootlogo.vendor.bmp` (or in the app's files); undo = write its pixels back.
 */
object BootLogo {
    private const val OEM_LOGO = "/oem/bootlogo.bmp"
    private const val SAVED = "/oem/polyorama/bootlogo.vendor.bmp"
    private const val BOOT_RES = "/dev/block/by-name/bootloader_a"

    /** active | applied | no logo | not a logo we know: why | no access: why | failed: why */
    @Volatile var state = "not checked"; private set

    fun run(ctx: Context) {
        state = try { apply(ctx) } catch (e: Exception) { "failed: ${e.javaClass.simpleName}: ${e.message}" }
        AgentLog.add("brand: power-on logo $state")
    }

    private fun apply(ctx: Context): String {
        val blob = (if (File(OEM_LOGO).isFile) FileBlob(File(OEM_LOGO)) else openBootResource()) ?: return "no logo"
        return blob.use { replace(ctx, it) }
    }

    // ---- the logo file's bytes, wherever they live

    private interface Blob : Closeable {
        val size: Long
        val where: String
        fun read(off: Long, n: Int): ByteArray
        fun write(off: Long, b: ByteArray)
        fun sync()
    }

    private class FileBlob(f: File) : Blob {
        private val raf = RandomAccessFile(f, "rw")
        override val size = raf.length()
        override val where = f.path
        override fun read(off: Long, n: Int) = ByteArray(n).also { raf.seek(off); raf.readFully(it) }
        override fun write(off: Long, b: ByteArray) { raf.seek(off); raf.write(b) }
        override fun sync() = raf.fd.sync()
        override fun close() = raf.close()
    }

    /** A file inside a FAT on a raw disk: [extents] are (disk offset, length) in file order. */
    private class FatBlob(private val disk: RandomAccessFile, override val size: Long,
                          private val extents: List<Pair<Long, Long>>, override val where: String) : Blob {
        private inline fun each(off: Long, n: Int, f: (disk: Long, at: Int, len: Int) -> Unit) {
            require(off >= 0 && off + n <= size) { "outside the file" }
            var fileAt = 0L; var done = 0
            for ((d, len) in extents) {
                val lo = maxOf(off + done, fileAt); val hi = minOf(off + n, fileAt + len)
                if (lo < hi) { f(d + (lo - fileAt), (lo - off).toInt(), (hi - lo).toInt()); done = (hi - off).toInt() }
                fileAt += len
                if (done == n) return
            }
            check(done == n) { "extents end early" }
        }
        override fun read(off: Long, n: Int) = ByteArray(n).also { b -> each(off, n) { d, at, len -> disk.seek(d); disk.readFully(b, at, len) } }
        override fun write(off: Long, b: ByteArray) = each(off, b.size) { d, at, len -> disk.seek(d); disk.write(b, at, len) }
        override fun sync() = disk.fd.sync()
        override fun close() = disk.close()
    }

    /** `/bootlogo.bmp` in the boot-resource FAT16 (H713), through the whole-disk node. */
    private fun openBootResource(): Blob? {
        val link = File(BOOT_RES)
        if (!link.exists()) return null
        val part = link.canonicalFile.name                         // mmcblk0p1
        val sys = File("/sys/class/block/$part")
        val start = File(sys, "start").readText().trim().toLong() * 512
        val psize = File(sys, "size").readText().trim().toLong() * 512
        val diskName = sys.canonicalFile.parentFile?.name ?: return null
        require(Regex("mmcblk\\d+").matches(diskName) && part.startsWith(diskName + "p")) { "unexpected disk $diskName/$part" }
        val disk = try { RandomAccessFile("/dev/block/$diskName", "rw") } catch (e: Exception) {
            throw IllegalStateException("no access: /dev/block/$diskName ${e.message}")
        }
        try {
            fun rd(off: Long, n: Int): ByteArray {
                require(off >= 0 && off + n <= psize) { "outside $part" }
                return ByteArray(n).also { disk.seek(start + off); disk.readFully(it) }
            }
            val bs = rd(0, 512)
            fun u8(b: ByteArray, o: Int) = b[o].toInt() and 0xFF
            fun u16(b: ByteArray, o: Int) = u8(b, o) or (u8(b, o + 1) shl 8)
            fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16))
            val bps = u16(bs, 11); val spc = u8(bs, 13); val res = u16(bs, 14); val nf = u8(bs, 16)
            val rootEnt = u16(bs, 17); val spf = u16(bs, 22)
            require(u8(bs, 510) == 0x55 && u8(bs, 511) == 0xAA) { "$part: no boot sector" }
            require(String(bs, 54, 5, Charsets.US_ASCII) == "FAT16") { "$part: not FAT16" }
            require(bps in listOf(512, 1024, 2048, 4096) && spc in listOf(1, 2, 4, 8, 16, 32, 64) &&
                res >= 1 && nf in 1..2 && rootEnt in 16..4096 && spf >= 1) { "$part: odd FAT geometry" }
            val fatOff = res.toLong() * bps
            val rootOff = (res + nf.toLong() * spf) * bps
            val dataOff = rootOff + ((rootEnt * 32L + bps - 1) / bps) * bps
            val cs = spc.toLong() * bps
            val root = rd(rootOff, rootEnt * 32)
            var first = -1; var fsize = 0L
            for (i in 0 until rootEnt) {
                val o = i * 32
                if (u8(root, o) == 0) break
                if (u8(root, o) == 0xE5 || (u8(root, o + 11) and 0x18) != 0 || u8(root, o + 11) == 0x0F) continue
                if (String(root, o, 11, Charsets.US_ASCII) == "BOOTLOGOBMP") { first = u16(root, o + 26); fsize = u32(root, o + 28); break }
            }
            require(first >= 2 && fsize in 1024..(64L shl 20)) { "$part: no bootlogo.bmp" }
            val fat = rd(fatOff, spf * bps)
            val want = ((fsize + cs - 1) / cs).toInt()
            val chain = ArrayList<Int>(want)
            var c = first
            while (c in 2..0xFFEF) {
                require(chain.size < want && 2 * c + 1 < fat.size) { "$part: broken cluster chain" }
                chain += c; c = u16(fat, 2 * c)
            }
            require(chain.size == want && c >= 0xFFF8) { "$part: chain ${chain.size} clusters, want $want" }
            val extents = ArrayList<Pair<Long, Long>>()
            var left = fsize
            for (cl in chain) {
                val off = dataOff + (cl - 2L) * cs
                val len = minOf(cs, left)
                require(off >= dataOff && off + len <= psize) { "$part: cluster $cl outside the partition" }
                val last = extents.lastOrNull()
                if (last != null && last.first + last.second == start + off) extents[extents.size - 1] = last.first to last.second + len
                else extents += (start + off) to len
                left -= len
            }
            return FatBlob(disk, fsize, extents, "$part:/bootlogo.bmp")
        } catch (e: Exception) { disk.close(); throw e }
    }

    // ---- the picture

    private fun replace(ctx: Context, blob: Blob): String {
        val h = blob.read(0, 54)
        fun u16(o: Int) = (h[o].toInt() and 0xFF) or ((h[o + 1].toInt() and 0xFF) shl 8)
        fun i32(o: Int) = u16(o) or (u16(o + 2) shl 16)
        val bfSize = i32(2).toLong() and 0xFFFFFFFFL
        val offBits = i32(10); val biSize = i32(14); val w = i32(18); val hh = i32(22)
        val bpp = u16(28); val comp = i32(30)
        val rows = Math.abs(hh)
        val why = when {
            h[0] != 'B'.code.toByte() || h[1] != 'M'.code.toByte() -> "no BM"
            bfSize != blob.size -> "size $bfSize, file ${blob.size}"
            biSize < 40 || u16(26) != 1 || comp != 0 -> "header $biSize/${u16(26)}/$comp"
            bpp != 24 && bpp != 32 -> "$bpp bpp"
            w !in 320..4096 || rows !in 200..4096 -> "${w}x$hh"
            else -> null
        }
        if (why != null) return "not a logo we know: $why"
        val stride = ((w * bpp / 8) + 3) and 3.inv()
        val len = stride.toLong() * rows
        if (offBits < 54 || offBits + len > blob.size) return "not a logo we know: pixels past the end"

        val ours = pixels(picture(ctx, w, rows), w, rows, hh > 0, bpp, stride)
        val now = blob.read(offBits.toLong(), ours.size)
        if (now.contentEquals(ours)) return "active"
        if (differs(now, ours, w, rows, bpp, stride) < 0.005) return "active (our picture, ${w}x$rows)"

        // A vendor logo: keep it once, then put ours over its pixels.
        // Where the app may not write /oem (p10's firmware mounts it for root only) it is kept with the app.
        val saved = File(SAVED).let { s -> if (s.exists() || s.parentFile!!.run { isDirectory || mkdirs() } && s.parentFile!!.canWrite()) s else File(ctx.filesDir, "bootlogo.vendor.bmp") }
        if (!saved.exists()) {
            val tmp = File(saved.path + ".tmp")
            tmp.outputStream().use { o -> var at = 0L; while (at < blob.size) { val n = minOf(1L shl 20, blob.size - at).toInt(); o.write(blob.read(at, n)); at += n }; o.fd.sync() }
            check(tmp.renameTo(saved)) { "cannot keep the vendor logo" }
        }
        blob.write(offBits.toLong(), ours)
        blob.sync()
        check(blob.read(offBits.toLong(), ours.size).contentEquals(ours)) { "read-back differs" }
        AgentLog.add("brand: Polyorama power-on logo written to ${blob.where} (${w}x$hh, $bpp bpp; vendor's kept in ${saved.path})")
        return "applied"
    }

    /** The splash's first frame at w x h: the 720p animation's own frame when it fits, else scaled. */
    private fun picture(ctx: Context, w: Int, h: Int): IntArray {
        val asset = if (w == 1280 && h == 720) BootAnim.ASSET_720 else BootAnim.ASSET_1080
        val src = ZipInputStream(ctx.assets.open(asset)).use { z ->
            generateSequence { z.nextEntry }.firstOrNull { it.name == "part0/0000.png" } ?: error("no first frame in $asset")
            BitmapFactory.decodeStream(z) ?: error("cannot decode the first frame")
        }
        val bm = if (src.width == w && src.height == h) src else Bitmap.createScaledBitmap(src, w, h, true).also { src.recycle() }
        return IntArray(w * h).also { bm.getPixels(it, 0, w, 0, 0, w, h); bm.recycle() }
    }

    private fun pixels(px: IntArray, w: Int, rows: Int, bottomUp: Boolean, bpp: Int, stride: Int): ByteArray {
        val out = ByteArray(stride * rows)
        val bytes = bpp / 8
        for (r in 0 until rows) {
            val y = if (bottomUp) rows - 1 - r else r
            var o = r * stride
            for (x in 0 until w) {
                val c = px[y * w + x]
                out[o] = c.toByte(); out[o + 1] = (c shr 8).toByte(); out[o + 2] = (c shr 16).toByte()
                if (bytes == 4) out[o + 3] = 0xFF.toByte()
                o += bytes
            }
        }
        return out
    }

    /** Share of pixels where any colour channel differs by more than 64. */
    private fun differs(a: ByteArray, b: ByteArray, w: Int, rows: Int, bpp: Int, stride: Int): Double {
        val bytes = bpp / 8
        var n = 0L
        for (r in 0 until rows) for (x in 0 until w) {
            val o = r * stride + x * bytes
            for (k in 0..2) if (Math.abs((a[o + k].toInt() and 0xFF) - (b[o + k].toInt() and 0xFF)) > 64) { n++; break }
        }
        return n.toDouble() / (w.toLong() * rows)
    }
}
