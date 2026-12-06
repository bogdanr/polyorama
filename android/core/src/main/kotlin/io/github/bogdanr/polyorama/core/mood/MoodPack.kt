package io.github.bogdanr.polyorama.core.mood

import io.github.bogdanr.polyorama.core.light.ShapeLint
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One mood pack (content packs v5): a folder of small files, moved around as a `.polypack` (a
 * plain zip). `mood.json` plus at least one visual: `bg.glsl` (a background function),
 * `sprites.glsl` (instanced sprites) or `raw.glsl` (a whole fragment shader, no limits).
 * Images (`.png`, `.webp`, `.jpg`) and sound (`.ogg`, `.mp3`, `.m4a`, `.wav`) may come along.
 */
class MoodPack(val files: Map<String, ByteArray>) {
    val manifest: MoodManifest?
    val issues: List<MoodIssue>

    init {
        val list = mutableListOf<MoodIssue>()
        val m = files[MoodManifest.FILE]
        if (m == null) {
            list += MoodIssue.error(MoodManifest.FILE, "missing")
            manifest = null
        } else {
            val (mf, mi) = MoodManifest.parse(String(m, Charsets.UTF_8))
            manifest = mf
            list += mi
        }
        list += MoodLint.check(this)
        issues = list
    }

    val ok get() = manifest != null && issues.none { it.level == MoodIssue.Level.ERROR }

    fun text(name: String): String? = files[name]?.let { String(it, Charsets.UTF_8) }

    val bg get() = text(BG)
    val sprites get() = text(SPRITES)
    val raw get() = text(RAW)

    /** Same files = same hash, on every projector and in the Studio (sorted names, lengths, bytes). */
    val sha: String by lazy { sha(files) }

    fun size() = files.values.sumOf { it.size }

    /** The pack as a zip (stored, not deflated: the images are compressed already). */
    fun zip(): ByteArray {
        val bo = ByteArrayOutputStream()
        ZipOutputStream(bo).use { z ->
            for ((name, b) in files.toSortedMap()) {
                val e = ZipEntry(name)
                e.method = ZipEntry.STORED
                e.size = b.size.toLong()
                e.compressedSize = b.size.toLong()
                e.crc = CRC32().also { it.update(b) }.value
                z.putNextEntry(e)
                z.write(b)
                z.closeEntry()
            }
        }
        return bo.toByteArray()
    }

    companion object {
        const val BG = "bg.glsl"
        const val SPRITES = "sprites.glsl"
        const val RAW = "raw.glsl"
        const val MAX_FILES = 64
        const val MAX_BYTES = 24 * 1024 * 1024
        private val NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
        val TYPES = setOf("json", "glsl", "md", "txt", "png", "webp", "jpg", "jpeg", "ogg", "mp3", "m4a", "wav", "opus")

        fun nameOk(n: String) = NAME.matches(n) && !n.contains("..") && n.substringAfterLast('.', "").lowercase() in TYPES

        fun sha(files: Map<String, ByteArray>): String {
            val md = MessageDigest.getInstance("SHA-256")
            for ((n, b) in files.toSortedMap()) {
                md.update(n.toByteArray()); md.update(0); md.update(b.size.toString().toByteArray()); md.update(0); md.update(b)
            }
            return md.digest().take(12).joinToString("") { "%02x".format(it) }
        }

        /** Reads a `.polypack`; flat names only (a folder inside the zip is flattened). */
        fun unzip(bytes: ByteArray): MoodPack {
            val out = LinkedHashMap<String, ByteArray>()
            var total = 0
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val name = e.name.substringAfterLast('/')
                    if (name.startsWith(".") || name.isEmpty()) continue
                    require(nameOk(name)) { "file name not allowed: ${e.name} (letters, digits, . _ -; types ${TYPES.joinToString(",")})" }
                    val b = z.readBytes()
                    total += b.size
                    require(total <= MAX_BYTES) { "pack larger than ${MAX_BYTES / 1048576} MB" }
                    out[name] = b
                    require(out.size <= MAX_FILES) { "more than $MAX_FILES files" }
                }
            }
            return MoodPack(out)
        }

        /** From text files only (an agent's JSON call): `{"mood.json": "...", "bg.glsl": "..."}`. */
        fun ofTexts(texts: Map<String, String>): MoodPack {
            for (n in texts.keys) require(nameOk(n)) { "file name not allowed: $n" }
            return MoodPack(texts.mapValues { it.value.toByteArray(Charsets.UTF_8) })
        }
    }
}

/**
 * Advice on a pack's shaders (content packs v4: guidelines, not rules). Only what can't run is
 * an error: no visual at all, or a visual without its entry point. The real compiler on the
 * projector (and WebGL in the Studio) has the last word; the cost is measured, not guessed.
 */
object MoodLint {
    private val BG_ENTRY = Regex("""\bvec3\s+bg\s*\(\s*vec2\s+\w+\s*,\s*vec2\s+\w+\s*,\s*vec2\s+\w+\s*,\s*float\s+\w+\s*\)""")
    private val SPRITE_ENTRY = Regex("""\bSprite\s+sprite\s*\(\s*int\s+\w+\s*,\s*float\s+\w+\s*\)""")
    val LOOK_ENTRY = Regex("""\bvec4\s+look\s*\(\s*vec2\s+\w+\s*,\s*Sprite\s+\w+\s*\)""")
    /** sprites.glsl calls `behind(...)`: its sprites show the background through them, so it is kept in a buffer of its own. */
    val BEHIND = Regex("""\bbehind\s*\(""")
    private val MAIN = Regex("""\bvoid\s+main\s*\(\s*\)""")
    private val TEX = Regex("""\btexture\s*\(""")
    private val WHILE = Regex("""\bwhile\b""")
    /** Names the engine declares; a pack that declares them again doesn't compile. */
    private val RESERVED = listOf("u_res", "u_time", "u_place", "u_seed", "u_noise", "u_atlas", "u_grid", "u_prev", "u_back", "o_frag", "v_uv")

    fun check(p: MoodPack): List<MoodIssue> {
        val out = mutableListOf<MoodIssue>()
        val bg = p.bg
        val sp = p.sprites
        val raw = p.raw
        if (bg == null && sp == null && raw == null) {
            out += MoodIssue.error(MoodManifest.FILE, "no visual: add ${MoodPack.BG}, ${MoodPack.SPRITES} or ${MoodPack.RAW}")
        }
        if (raw != null && bg != null) out += MoodIssue.warn(MoodPack.BG, "ignored: ${MoodPack.RAW} draws the whole background")
        bg?.let { out += shader(MoodPack.BG, it, BG_ENTRY, "vec3 bg(vec2 uv, vec2 p, vec2 w, float t)") }
        sp?.let {
            out += shader(MoodPack.SPRITES, it, SPRITE_ENTRY, "Sprite sprite(int i, float t)")
            if (p.manifest != null && p.manifest.sprites == null) {
                out += MoodIssue.warn(MoodManifest.FILE, "no \"sprites\": {\"count\": N}; drawing 32")
            }
            if (bg == null && raw == null && BEHIND.containsMatchIn(ShapeLint.stripComments(it))) {
                out += MoodIssue.error(MoodPack.SPRITES, "behind() shows the background through a sprite: add ${MoodPack.BG} for it to show")
            }
        }
        raw?.let { out += shader(MoodPack.RAW, it, MAIN, "void main()") }
        val m = p.manifest
        if (m != null) {
            m.sprites?.atlas?.let { a -> if (a !in p.files) out += MoodIssue.error(MoodManifest.FILE, "sprites.atlas: no file $a in the pack") }
            m.audio?.let { a -> if (a.loop.isNotEmpty() && a.loop !in p.files) out += MoodIssue.error(MoodManifest.FILE, "audio.loop: no file ${a.loop} in the pack") }
            val big = p.files.filter { (n, b) -> n.substringAfterLast('.') in setOf("png", "webp", "jpg", "jpeg") && b.size > 2 * 1024 * 1024 }
            for (n in big.keys) out += MoodIssue.warn(n, "over 2 MB: textures cost RAM on every projector (aim for 2048 px or less)")
        }
        return out
    }

    private fun shader(file: String, src: String, entry: Regex, sig: String): List<MoodIssue> {
        val out = mutableListOf<MoodIssue>()
        val code = ShapeLint.stripComments(src)
        if (!entry.containsMatchIn(code)) out += MoodIssue.error(file, "define $sig")
        if (src.any { it.code > 126 }) out += MoodIssue.warn(file, "non-ASCII characters (replaced by spaces before compiling)")
        val bytes = src.toByteArray().size
        if (bytes > 32 * 1024) out += MoodIssue.warn(file, "$bytes bytes: long shaders compile slowly on the projector (once, at install)")
        if (WHILE.containsMatchIn(code)) out += MoodIssue.warn(file, "a while loop that never ends resets the GPU; prefer for (int i = 0; i < N; i++)")
        for (l in ShapeLint.loops(code)) out += MoodIssue.warn(file, "$l (fine if the benchmark is happy)")
        val tex = TEX.findAll(code).count()
        if (tex > 12) out += MoodIssue.warn(file, "$tex texture reads per pixel: the Mali-G31 has little bandwidth")
        for (r in RESERVED) if (Regex("""\b(uniform|in|out)\s+\w+\s+$r\b""").containsMatchIn(code)) {
            out += MoodIssue.error(file, "$r is declared by the engine already; use it, don't declare it")
        }
        return out
    }
}
