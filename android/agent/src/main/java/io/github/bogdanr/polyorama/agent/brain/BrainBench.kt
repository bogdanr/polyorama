package io.github.bogdanr.polyorama.agent.brain

import android.content.Context
import android.os.Debug
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.update.Updater
import io.github.bogdanr.polyorama.brain.Brain
import org.json.JSONObject
import java.io.File
import java.util.Random
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * `GET /api/dev/brain/bench?size=tiny|small&prec=f32|int8&runs=10&threads=2` (dev builds only; plan
 * muse-lab-v1 UB3/UB5b): the Universal Brain encoder's cost on this wall. Fetches the pack named in
 * R2's `brain/catalog.json` into `files/brain/<id>/` on first use (size + sha256 checked), maps it,
 * encodes one 8 s window of fixed noise `runs` times on `threads` threads after a warm-up and reports
 * elapsed ms (mean, p50, p95, min, max), the CPU time of all the encoder's threads, the stages, load
 * time, native heap and the agent's resident memory. One bench at a time.
 */
object BrainBench {
    const val CATALOG = "${Updater.BASE}/brain/catalog.json"
    private val lock = Any()

    fun run(ctx: Context, size: String, prec: String, runs: Int, threads: Int): Pair<Int, String> {
        if (size !in setOf("tiny", "small") || prec !in setOf("f32", "int8"))
            return 400 to Json.of("error" to "size must be tiny or small, prec f32 or int8")
        val id = "ubm-$size-$prec"
        synchronized(lock) {
            val t0 = System.nanoTime()
            val (file, pack) = try { fetch(ctx, id) } catch (e: Exception) {
                return 502 to Json.of("error" to "pack $id: ${e.message}")
            }
            val fetchMs = (System.nanoTime() - t0) / 1e6
            val heap0 = Debug.getNativeHeapAllocatedSize()
            val rss0 = rssKb()
            val t1 = System.nanoTime()
            val brain = try { Brain.load(file.path, threads.coerceIn(1, 8)) } catch (e: Exception) {
                return 500 to Json.of("error" to "load $id: ${e.message}")
            }
            brain.use { b ->
                val loadMs = (System.nanoTime() - t1) / 1e6
                val heapMb = (Debug.getNativeHeapAllocatedSize() - heap0) / 1048576.0
                val n = b.maxSamples
                val rnd = Random(1)
                val x = FloatArray(Brain.CHANNELS * n) { rnd.nextGaussian().toFloat().coerceIn(-20f, 20f) }
                val tokens = FloatArray(b.tokenCount(n) * b.dim)
                val regs = FloatArray(b.registers * b.dim)
                b.encode(x, n, tokens, regs) // warm-up (also faults the mapped weights in)
                val k = runs.coerceIn(1, 50)
                val wall = DoubleArray(k)
                var cpu = 0.0
                val stages = DoubleArray(Brain.STAGE_NAMES.size)
                for (i in 0 until k) {
                    val w = System.nanoTime()
                    b.encode(x, n, tokens, regs)
                    wall[i] = (System.nanoTime() - w) / 1e6
                    val s = b.lastStats()
                    cpu += s.cpuMs
                    for (q in stages.indices) stages[q] += s.stageMs[q] / k
                }
                val rss1 = rssKb()
                val sorted = wall.sorted()
                val mean = wall.average()
                val out = Json.of(
                    "id" to id, "version" to pack.optString("version"), "bytes" to file.length(),
                    "license" to pack.optString("license"), "credit" to pack.optString("credit"),
                    "dim" to b.dim, "depth" to b.depth, "heads" to b.heads, "int8" to b.int8, "neon" to Brain.neon,
                    "window_s" to n / 200.0, "tokens" to b.tokenCount(n), "threads" to b.threads, "threads_asked" to threads,
                    "fetch_ms" to r1(fetchMs), "load_ms" to r1(loadMs), "native_heap_mb" to r1(heapMb),
                    "rss_mb_before" to r1(rss0[0] / 1024.0), "rss_mb_after" to r1(rss1[0] / 1024.0), "rss_peak_mb" to r1(rss1[1] / 1024.0),
                    "runs" to k, "mean_ms" to r1(mean), "p50_ms" to r1(sorted[k / 2]),
                    "p95_ms" to r1(sorted[(ceil(0.95 * k).toInt() - 1).coerceIn(0, k - 1)]),
                    "min_ms" to r1(sorted.first()), "max_ms" to r1(sorted.last()),
                    "cpu_ms" to r1(cpu / k), "cpu_pct_of_elapsed" to r1(100 * cpu / wall.sum()),
                    "stages_ms" to Brain.STAGE_NAMES.zip(stages.map { r1(it) }).toMap(),
                    "tokens_rms" to rms(tokens), "registers_rms" to rms(regs),
                )
                AgentLog.add("brain bench: $id ${b.threads} threads ${r1(mean)} ms per 8 s window ($k runs)")
                return 200 to out
            }
        }
    }

    /** The pack file of [id] (downloaded and checked when missing or stale) and its catalog entry. */
    fun fetch(ctx: Context, id: String): Pair<File, JSONObject> {
        val cat = JSONObject(String(Updater.get(CATALOG, 1 shl 18)))
        val packs = cat.getJSONArray("packs")
        val pack = (0 until packs.length()).map { packs.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
            ?: throw IllegalStateException("not in the catalog")
        val dir = File(ctx.filesDir, "brain/$id").apply { mkdirs() }
        val f = File(dir, "${pack.getString("version")}-model.ubm")
        val size = pack.getLong("size")
        val sha = pack.getString("sha256")
        if (f.length() == size && Updater.sha256(f) == sha) return f to pack
        dir.listFiles()?.forEach { it.delete() } // one version per pack
        val part = File(dir, f.name + ".part")
        Updater.fetchTo("${Updater.BASE}/brain/${pack.getString("path")}", part)
        if (part.length() != size) { part.delete(); throw IllegalStateException("${part.length()} bytes, expected $size") }
        if (Updater.sha256(part) != sha) { part.delete(); throw IllegalStateException("sha256 mismatch") }
        part.renameTo(f)
        AgentLog.add("brain: downloaded $id (${size / 1024} KB)")
        return f to pack
    }

    /** [VmRSS, VmHWM] of this process, kB. */
    fun rssKb(): LongArray {
        val out = LongArray(2)
        try {
            File("/proc/self/status").forEachLine { l ->
                if (l.startsWith("VmRSS:")) out[0] = l.split(Regex("\\s+"))[1].toLong()
                if (l.startsWith("VmHWM:")) out[1] = l.split(Regex("\\s+"))[1].toLong()
            }
        } catch (_: Exception) {}
        return out
    }

    private fun rms(a: FloatArray): Double = Math.round(sqrt(a.sumOf { it.toDouble() * it } / a.size) * 1000) / 1000.0

    fun r1(v: Double) = Math.round(v * 10) / 10.0
}
