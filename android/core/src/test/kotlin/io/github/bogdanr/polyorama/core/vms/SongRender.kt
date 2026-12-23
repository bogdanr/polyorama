package io.github.bogdanr.polyorama.core.vms

import io.github.bogdanr.polyorama.core.sampler.SamplerStore
import io.github.bogdanr.polyorama.core.sampler.Wav
import java.io.File

/**
 * What a song sends to the sound engine, written down (tools/vms/songs.py plays it on this computer): the instrument itself runs
 * here on a clock that is only counted, so what is heard is what a wall would play.
 *
 *     SongRender <song.json> <kits dir> <out dir> <arrangement>
 *
 * Kits dir: `<kit>/kit.json` + `NN.wav` as tools/sampler/kits.py makes them. The arrangement: `bars:drums,bass,sampler` separated by
 * spaces, patterns counted from 1, 0 = that machine is silent ("4:1,0,1 8:2,2,2").
 */
object SongRender {
    private class Port(private val out: File) : SynthPort {
        var clock = 100L
        private val rows = ArrayList<String>()
        private var presets = 1000
        override fun send(wire: String) = sendAt(clock, wire)
        @Synchronized override fun sendAt(atMs: Long, wire: String) { rows += "$atMs\t$wire" }
        override fun nowMs() = clock
        override fun tapsRead(stage: Int, dst: FloatArray, frames: Int, end: LongArray) = 0
        override fun tapsSelect(bus: Int) {}
        override val sampleRate = 48000
        @Synchronized override fun loadSample(pcm: ShortArray, frames: Int, channels: Int, rate: Int, loopEnd: Int): Int {
            val n = presets++
            File(out, "$n.pcm").outputStream().buffered().use { o -> for (i in 0 until frames * channels) { val v = pcm[i].toInt(); o.write(v and 255); o.write(v shr 8 and 255) } }
            rows += "$clock\tLOAD $n $frames $channels $rate $loopEnd ${File(out, "$n.pcm").path}"
            return n
        }
        @Synchronized fun write(f: File) = f.writeText(rows.joinToString("\n", postfix = "\n"))
    }

    /** The kit [name] of [kits] put into a store, as kits.py puts it on a wall. */
    fun kit(store: SamplerStore, dir: File, name: String) {
        val rows = io.github.bogdanr.polyorama.core.mood.MiniJson.parse(File(dir, "kit.json").readText()) as List<*>
        val quiet = rows.minOf { ((it as Map<*, *>)["loud_dbfs"] as Number).toDouble() }.coerceAtLeast(-16.0)
        store.current = name
        val e = io.github.bogdanr.polyorama.core.sampler.SamplerEngine(Port(dir)).also { it.open(store); it.openKit(name) }
        for (r in rows) {
            val m = r as Map<*, *>; val k = (m["pad"] as Number).toInt() - 1; val cell = (3 - k / 4) * 4 + k % 4
            val w = Wav.read(File(dir, "%02d.wav".format(k + 1)).readBytes()) ?: error("no sound: $dir pad ${k + 1}")
            e.put(cell, store.put(w.pcm, w.channels, w.rate), m["label"] as String)
            e.level(cell, ((m["level"] as? Number)?.toFloat() ?: Math.pow(10.0, (quiet - (m["loud_dbfs"] as Number).toDouble()) / 20).toFloat()).coerceAtMost(1f))
            val mode = m["mode"] as? String
            e.cut(cell, e.pads[cell].cut.copy(normalise = false, mode = when (mode) { "held" -> io.github.bogdanr.polyorama.core.sampler.PadMode.HELD; "loop" -> io.github.bogdanr.polyorama.core.sampler.PadMode.LOOP; else -> io.github.bogdanr.polyorama.core.sampler.PadMode.ONCE }))
        }
        e.settle(60_000)
    }

    @JvmStatic fun main(a: Array<String>) {
        val text = File(a[0]).readText(); val out = File(a[2]).also { it.deleteRecursively(); it.mkdirs() }
        val loaded = VmsSession.read(text) ?: error("not a session: ${a[0]}")
        val store = SamplerStore(File(out, "store"))
        val name = loaded.kit ?: "home"
        File(a[1], name).takeIf { it.isDirectory }?.let { kit(store, it, name) }
        val port = Port(out)
        val v = VmsInstrument(port)
        v.sampler.open(store); v.init(); check(v.sampler.settle(60_000))
        VmsSession.load(v, text); check(v.sampler.settle(60_000))
        port.clock += 200
        // every bar's patterns; what is 0 is switched off
        val bars = a[3].trim().split(Regex("\\s+")).flatMap { w -> val (n, p) = w.split(':'); List(n.toInt()) { p.split(',').map { x -> x.toInt() } } }
        fun set(bar: List<Int>, first: Boolean) = VmsMachine.values().forEachIndexed { i, m ->
            if (v.machineMuted(m) != (bar[i] == 0)) v.muteMachine(m)
            if (bar[i] > 0 && v.slotsOf(m).slot != bar[i] - 1) v.pickSlot(m, bar[i] - 1)
        }
        set(bars[0], true)
        v.play(true)
        val begin = port.clock + VmsClock.START_MS
        val barMs = v.clock.stepMs * 16
        var asked = 0
        val end = begin + (bars.size * barMs).toLong()
        while (port.clock < end) {
            // (asked for in the middle of the bar before, as a hand does)
            val next = ((port.clock - begin) / barMs + 0.5).toInt()
            if (next != asked && next < bars.size) { asked = next; set(bars[next], false) }
            v.pump(); port.clock += 5
        }
        v.play(false); port.send("#end")
        port.write(File(out, "events.tsv"))
        println("${bars.size} bars, ${end - begin} ms")
    }
}
