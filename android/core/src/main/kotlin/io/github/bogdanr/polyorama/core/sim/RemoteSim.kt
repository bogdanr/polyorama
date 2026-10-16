package io.github.bogdanr.polyorama.core.sim

import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Layout
import io.github.bogdanr.polyorama.core.remote.MsgCodec
import io.github.bogdanr.polyorama.core.remote.Nav
import io.github.bogdanr.polyorama.core.remote.Press
import io.github.bogdanr.polyorama.core.remote.RemoteNode
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.remote.Walls
import java.util.Locale
import java.util.PriorityQueue
import kotlin.math.ln
import kotlin.random.Random

/**
 * One IR remote, N projectors (launcher plan L5, 4.2): every press reaches a random subset of
 * the units, a little apart in time; datagrams are late, lost or duplicated; units' shared clocks
 * are a few ms apart; optionally one wall goes to sleep mid-run and comes back.
 *
 * The reference is one launcher that hears every press that at least one unit heard. The run
 * passes if every unit ends on the reference's state and the tiles were activated exactly as
 * often as in the reference.
 */
object RemoteSim {
    data class Config(
        val nodes: Int = 3,
        val presses: Int = 400,
        val seed: Long = 1,
        /** Probability that a given unit hears a given press. */
        val hearProb: Double = 0.6,
        /** IR arrival spread between units, ms (decode of the same frame). */
        val irSpreadMs: Double = 30.0,
        val clockErrMs: Double = 5.0,
        val gapMs: ClosedFloatingPointRange<Double> = 180.0..900.0,
        val holdProb: Double = 0.05,
        val lossProb: Double = 0.03,
        val latencyMs: Double = 3.0,
        val jitterMeanMs: Double = 4.0,
        val windowMs: Long = 120,
        /** Wall that sleeps for [sleepForMs] at a third of the run (-1 = none). */
        val sleepWall: Int = -1,
        val sleepForMs: Long = 20_000,
        val layout: Layout = Layout.of(apps = listOf("youtube", "plex", "system")),
    )

    data class Result(
        val config: Config,
        val pressesHeard: Int,
        val heardByNone: Int,
        val agree: Boolean,
        val matchesReference: Boolean,
        val activations: Int,
        val referenceActivations: Int,
        val duplicatesMerged: Int,
        /** Presses applied by the cluster (all walls together) and by the reference. */
        val applied: Int,
        val referenceApplied: Int,
        val walls: List<UiState>,
        val reference: UiState,
    ) {
        val ok: Boolean get() = agree && matchesReference && activations == referenceActivations

        fun summary(): String = buildString {
            val c = config
            appendLine(String.format(Locale.US,
                "remote: nodes=%d presses=%d hear=%.0f%% spread=%.0fms loss=%.0f%% sleepWall=%d seed=%d",
                c.nodes, c.presses, c.hearProb * 100, c.irSpreadMs, c.lossProb * 100, c.sleepWall, c.seed))
            appendLine("  heard=$pressesHeard none=$heardByNone merged=$duplicatesMerged activations=$activations/ref $referenceActivations applied=$applied/ref $referenceApplied")
            appendLine("  walls agree=$agree  match reference=$matchesReference  -> ${if (ok) "OK" else "FAIL"}")
            if (!ok) {
                walls.forEachIndexed { i, s -> appendLine("  wall $i: page=${s.page} focus=${s.focus} ${s.overlay} menu=${s.menu} bar=${s.bar} picker=${s.picker} target=${s.target} rev=${s.rev}") }
                appendLine("  ref   : page=${reference.page} focus=${reference.focus} ${reference.overlay} menu=${reference.menu} bar=${reference.bar} picker=${reference.picker}")
            }
        }
    }

    private class Ev(val t: Double, val order: Long, val run: () -> Unit)

    fun run(c: Config): Result {
        val rnd = Random(c.seed)
        val nodes = List(c.nodes) { RemoteNode(it, c.layout, c.windowMs) }
        val clockErr = List(c.nodes) { rnd.nextDouble(-c.clockErrMs, c.clockErrMs) }
        val q = PriorityQueue<Ev>(compareBy<Ev>({ it.t }, { it.order }))
        var order = 0L
        fun at(t: Double, f: () -> Unit) { q += Ev(t, order++, f) }
        fun exp(mean: Double) = -mean * ln(1 - rnd.nextDouble())
        fun now(i: Int, t: Double) = (t + clockErr[i]).toLong()
        var activations = 0

        fun deliver(from: Int, out: RemoteNode.Out, t: Double) {
            activations += out.effects.count { it is Effect.Activate || it is Effect.Start }
            for (m in out.send) {
                val wire = MsgCodec.encode(m) // through the real codec
                for (to in nodes.indices) {
                    if (to == from || rnd.nextDouble() < c.lossProb) continue
                    val arrive = t + c.latencyMs + exp(c.jitterMeanMs)
                    at(arrive) {
                        val msg = MsgCodec.decode(wire) ?: error("codec: $wire")
                        deliver(to, nodes[to].receive(msg, now(to, arrive)), arrive)
                    }
                }
            }
        }

        // Ticks: every second, each unit at its own phase.
        val endMs = c.presses * c.gapMs.endInclusive + 10_000
        for (i in nodes.indices) {
            var t = rnd.nextDouble(0.0, 1000.0)
            while (t < endMs) { val tt = t; at(tt) { deliver(i, nodes[i].tick(now(i, tt)), tt) }; t += 1000.0 }
        }

        // Presses, and the reference launcher that hears every press anyone heard.
        var ref = UiState().sanitized(c.layout)
        var refActivations = 0
        var refApplied = 0
        var heard = 0
        var none = 0
        val keys = listOf(Key.LEFT, Key.RIGHT, Key.RIGHT, Key.LEFT, Key.OK, Key.BACK, Key.HOME, Key.NEXT_WALL, Key.UP, Key.DOWN)
        var t = 2_000.0
        val sleepAt = endMs / 3
        if (c.sleepWall in nodes.indices) {
            at(sleepAt) { nodes[c.sleepWall].awake = false; deliver(c.sleepWall, nodes[c.sleepWall].tick(now(c.sleepWall, sleepAt)), sleepAt) }
            at(sleepAt + c.sleepForMs) { nodes[c.sleepWall].awake = true }
        }
        repeat(c.presses) {
            val key = keys[rnd.nextInt(keys.size)]
            val repeats = if ((key == Key.LEFT || key == Key.RIGHT) && rnd.nextDouble() < c.holdProb) 1 + rnd.nextInt(4) else 0
            for (r in 0..repeats) {
                val tp = t + r * 110.0
                val hearers = nodes.indices.filter { i ->
                    rnd.nextDouble() < c.hearProb && !(i == c.sleepWall && tp in sleepAt..(sleepAt + c.sleepForMs))
                }
                if (hearers.isEmpty()) { none++; continue }
                heard++
                // The reference is one launcher with every wall live; picks may land on another
                // wall than in the cluster (a sleeping wall), pages and focus may not differ.
                val all = nodes.indices.toList()
                val w = Walls.active(ref.target, all)
                val refOut = Nav.reduce(ref.copy(target = w), Press(-1, 0, key, r, tp.toLong()), c.layout, w, all)
                if (refOut.changed) { ref = refOut.state; refApplied++ }
                if (refOut.effect is Effect.Activate || refOut.effect is Effect.Start) refActivations++
                for (i in hearers) {
                    val ti = tp + rnd.nextDouble(0.0, c.irSpreadMs)
                    at(ti) { deliver(i, nodes[i].local(key, r, false, now(i, ti)), ti) }
                }
            }
            t += repeats * 110.0 + rnd.nextDouble(c.gapMs.start, c.gapMs.endInclusive)
        }
        while (q.isNotEmpty()) q.poll().run()

        val finals = nodes.map { it.state }
        fun same(a: UiState, b: UiState) = a.page == b.page && a.overlay == b.overlay && a.picker == b.picker &&
            a.menu == b.menu && a.bar == b.bar &&
            (0 until c.layout.pages).all { a.focusOn(it) == b.focusOn(it) }
        return Result(
            config = c,
            pressesHeard = heard,
            heardByNone = none,
            agree = finals.all { same(it, finals[0]) },
            matchesReference = same(finals[0], ref),
            activations = activations,
            referenceActivations = refActivations,
            duplicatesMerged = nodes.sumOf { it.pool.duplicates },
            applied = nodes.sumOf { it.applied },
            referenceApplied = refApplied,
            walls = finals,
            reference = ref,
        )
    }
}
