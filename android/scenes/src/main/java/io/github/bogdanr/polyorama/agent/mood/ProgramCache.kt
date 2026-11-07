package io.github.bogdanr.polyorama.agent.mood

import io.github.bogdanr.polyorama.agent.scene.SceneHost
import android.content.Context
import android.opengl.GLES30.*
import android.os.Build
import io.github.bogdanr.polyorama.core.mood.MoodIssue
import io.github.bogdanr.polyorama.core.mood.MoodShaders
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Linked GL programs for moods (content packs v5, "no stutter"): compiled once (at install, in
 * [MoodLab]), saved with `glGetProgramBinary`, and loaded with `glProgramBinary` when a mood
 * starts: milliseconds instead of a Mali compile (hundreds of ms for a big shader).
 *
 * A binary only works with the exact driver that made it, so the file name holds a hash of the
 * GPU, the driver version, the firmware build and both sources. A rejected binary (driver
 * updated) is simply compiled again. Works in any GL context of the process (wall or lab).
 */
class ProgramCache(ctx: Context) {
    private val dir = File(ctx.cacheDir, "moodprog").apply { mkdirs() }

    class Result(val program: Int, val issues: List<MoodIssue>, val fromCache: Boolean)

    private fun key(vs: String, fs: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update((glGetString(GL_RENDERER) ?: "").toByteArray())
        md.update((glGetString(GL_VERSION) ?: "").toByteArray())
        md.update(Build.FINGERPRINT.toByteArray())
        md.update(0); md.update(vs.toByteArray()); md.update(0); md.update(fs.toByteArray())
        return md.digest().take(16).joinToString("") { "%02x".format(it) }
    }

    /** The program for these sources: from the cache, else compiled (and cached). 0 + issues on failure. */
    fun get(vs: MoodShaders.Source, fs: MoodShaders.Source): Result {
        val k = key(vs.text, fs.text)
        val f = File(dir, "$k.bin")
        if (f.exists()) {
            val p = load(f)
            if (p != 0) return Result(p, emptyList(), true)
            f.delete()
        }
        val (p, issues) = compile(vs, fs)
        if (p != 0) save(p, f)
        return Result(p, issues, false)
    }

    private fun load(f: File): Int = try {
        val b = f.readBytes()
        if (b.size < 8) 0 else {
            val fmt = ByteBuffer.wrap(b, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val data = ByteBuffer.allocateDirect(b.size - 4).order(ByteOrder.nativeOrder())
            data.put(b, 4, b.size - 4).position(0)
            val p = glCreateProgram()
            glProgramBinary(p, fmt, data, b.size - 4)
            val ok = IntArray(1).also { glGetProgramiv(p, GL_LINK_STATUS, it, 0) }
            if (ok[0] == 0) { glDeleteProgram(p); 0 } else p
        }
    } catch (e: Exception) { 0 }

    private fun save(p: Int, f: File) {
        try {
            val len = IntArray(1).also { glGetProgramiv(p, GL_PROGRAM_BINARY_LENGTH, it, 0) }[0]
            if (len <= 0) return
            val buf = ByteBuffer.allocateDirect(len).order(ByteOrder.nativeOrder())
            val outLen = IntArray(1)
            val fmt = IntArray(1)
            glGetProgramBinary(p, len, outLen, 0, fmt, 0, buf)
            val n = outLen[0]
            if (n <= 0) return
            val out = ByteArray(4 + n)
            ByteBuffer.wrap(out, 0, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(fmt[0])
            buf.position(0); buf.get(out, 4, n)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeBytes(out)
            tmp.renameTo(f)
            trim()
        } catch (e: Exception) {
            SceneHost.current.log("moods: program cache write failed: ${e.message}")
        }
    }

    /** Keeps the cache small: the newest [MAX_FILES] binaries. */
    private fun trim() {
        val files = dir.listFiles().orEmpty().filter { it.name.endsWith(".bin") }.sortedByDescending { it.lastModified() }
        files.drop(MAX_FILES).forEach { it.delete() }
    }

    fun clear() { dir.listFiles()?.forEach { it.delete() } }

    companion object {
        const val MAX_FILES = 160

        /** Compile and link, with findings on the pack's own lines. */
        fun compile(vs: MoodShaders.Source, fs: MoodShaders.Source): Pair<Int, List<MoodIssue>> {
            val issues = mutableListOf<MoodIssue>()
            fun shader(type: Int, s: MoodShaders.Source): Int {
                val id = glCreateShader(type)
                glShaderSource(id, s.text)
                glCompileShader(id)
                val ok = IntArray(1).also { glGetShaderiv(id, GL_COMPILE_STATUS, it, 0) }
                if (ok[0] == 0) {
                    val log = glGetShaderInfoLog(id).ifEmpty { "compile failed" }
                    issues += MoodShaders.issues(log, s.packFile).ifEmpty { listOf(MoodIssue.error(s.packFile ?: "engine", log)) }
                    glDeleteShader(id)
                    return 0
                }
                return id
            }
            val v = shader(GL_VERTEX_SHADER, vs)
            val f = shader(GL_FRAGMENT_SHADER, fs)
            if (v == 0 || f == 0) {
                if (v != 0) glDeleteShader(v)
                if (f != 0) glDeleteShader(f)
                return 0 to issues
            }
            val p = glCreateProgram()
            glAttachShader(p, v); glAttachShader(p, f)
            glProgramParameteri(p, GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL_TRUE)
            glLinkProgram(p)
            glDeleteShader(v); glDeleteShader(f)
            val ok = IntArray(1).also { glGetProgramiv(p, GL_LINK_STATUS, it, 0) }
            if (ok[0] == 0) {
                issues += MoodIssue.error(fs.packFile ?: vs.packFile ?: "engine", "link: " + glGetProgramInfoLog(p))
                glDeleteProgram(p)
                return 0 to issues
            }
            return p to issues
        }
    }
}
