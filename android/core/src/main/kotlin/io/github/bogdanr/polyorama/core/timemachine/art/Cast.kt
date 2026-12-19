package io.github.bogdanr.polyorama.core.timemachine.art

import io.github.bogdanr.polyorama.core.scene.Events
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin

/**
 * Who lives in a world and where they go (plan time-machine v1). A [Role] is one creature's part in
 * it: which puppet, how big, in which lane of the picture, how fast it goes round the room. Where it
 * is at a moment ([Stage.actors]) is f(seed, show time), so every wall sees the same herd walk by.
 */
class Role(
    val puppet: Puppet,
    val lane: Lane,
    /** How tall the puppet stands, in heights of the wall. */
    val size: Double,
    /** Heights per second along the room; negative = to the left. */
    val speed: Double,
    /** Where round the room it is at time 0, 0..1 (a creature that is always there). */
    val start: Double = 0.0,
    /** Flyers: how high (heights). Walkers stand on their lane's ground ([World.ground]). */
    val y: Double = 0.0,
    /**
     * Paint: the light on it (ARGB; the puppet's own colours times this: a silhouette's colour, or
     * near white for a painted creature), and the air in front of it.
     */
    val color: Int, val haze: Int = 0, val hazeAmount: Double = 0.0,
    /**
     * A creature that only passes now and then: once in about [every] seconds it crosses
     * [reach] heights of the room, from a place that differs each time. 0 = it is always there.
     */
    val every: Double = 0.0, val reach: Double = 0.0,
    /** Flyers: how much they rise and fall as they go (1 = a bird; a boat barely does). */
    val sway: Double = 1.0,
    /**
     * Heights added to [start] (2026-11-28, the stone age's camp): a group that stands together
     * (a fire and the people round it) keeps its spacing in any room, whatever its size.
     */
    val shift: Double = 0.0,
    /** It faces the other way (a puppet faces +x): someone sitting on the far side of a fire. */
    val flip: Boolean = false,
    /**
     * A machine that stands in its place and runs on the show's own clock (2026-12-01, the
     * laboratory): its puppet's pose gets phase = the time machine's charge (0..1, the wheels spin
     * up before a launch), t = show seconds exactly, mood = the tour's cue ([Stage.actors]).
     */
    val prop: Boolean = false,
    /** A prop whose place depends on the room: from the strip's length (heights) to where it stands (heights along it). */
    val where: ((totalH: Double) -> Double)? = null,
    /** A prop that is not always there: from the strip's length (heights) and the tour's cue to how much of it is (0..1). */
    val shown: ((totalH: Double, cue: Double) -> Double)? = null,
) {
    /** Which way it faces along the room: +1 = +x. */
    val dir: Double get() = (if (speed < 0) -1.0 else 1.0) * (if (flip) -1.0 else 1.0)
}

/** Where in the picture a creature goes: behind the grove in the sky or on the far shore, or in front of the grove. */
enum class Lane { SKY, SHORE, NEAR }

/** A creature at one moment: its feet (or middle, for a flyer) in the world (heights), its pose, how much of it is there. */
class Actor(val role: Role, val x: Double, val y: Double, val phase: Double, val t: Double, val mood: Double, val alpha: Double)

object Stage {
    private fun wrap(a: Double, b: Double) = a - b * Math.floor(a / b)

    /** How many strides a second [r]'s walker takes at its speed (0 for what does not walk). */
    fun cadence(r: Role): Double = if (r.puppet.stride <= 0) 0.0 else abs(r.speed) / (r.puppet.stride * r.size / r.puppet.height)

    /**
     * The speed (heights a second) at which [puppet], [size] heights tall, takes [strides] strides a
     * second (owner 2026-12-19: the people "don't move natural": they stepped two or three times
     * slower than anyone walks, a walk in slow motion). A stroll is about 0.75, a child beside a
     * parent more, a brisk walk 0.9, a run 1.3 to 1.5; [dir] -1 = to the left.
     */
    fun pace(puppet: Puppet, size: Double, strides: Double, dir: Int = 1): Double = dir * strides * puppet.stride * size / puppet.height

    private fun pulse(x: Double, a: Double, b: Double, c: Double, d: Double): Double {
        fun s(u: Double) = u.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
        return s((x - a) / (b - a)) * (1 - s((x - c) / (d - c)))
    }

    /**
     * Everyone of [world]'s cast who is somewhere in the room at show second [t]. x is given
     * within one turn of the room (0..totalH); the caller draws a creature near each of its walls.
     */
    fun actors(world: World, seed: Long, t: Double, s: Slice, charge: Double = 0.0, cue: Double = -1.0): List<Actor> {
        val out = ArrayList<Actor>()
        for ((i, r) in world.cast.withIndex()) {
            val scale = r.size / r.puppet.height
            val walks = r.puppet.stride > 0
            if (r.prop) {
                val x = wrap(r.where?.invoke(s.totalH) ?: (r.start * s.totalH + r.shift), s.totalH)
                out += Actor(r, x, if (r.y != 0.0) r.y else world.ground(r.lane, s, x), charge, t, cue, r.shown?.invoke(s.totalH, cue) ?: 1.0)
            } else if (r.every <= 0) {
                val travelled = r.speed * t
                val x = wrap(r.start * s.totalH + r.shift + travelled, s.totalH)
                if (walks) {
                    // now and then it stops walking to look around (the phase rests with it: no sliding feet)
                    out += Actor(r, x, world.ground(r.lane, s, x), abs(travelled) / (r.puppet.stride * scale), t + i * 7.3,
                        0.5 + 0.5 * sin(t * 0.07 + i * 2.1).let { it * it * it }, 1.0)
                } else {
                    // a flyer: slow rises and falls, a few wingbeats every so often
                    val beat = pulse(wrap(t + i * 5.7, 11.0 + i * 1.3), 0.0, 0.8, 3.2, 4.4)
                    out += Actor(r, x, r.y + r.sway * (0.035 * sin(t * 0.13 + i * 1.9) + 0.012 * sin(t * 0.41 + i)), t * (0.55 + 0.06 * i) + i * 0.37, t + i * 3.1, beat, 1.0)
                }
            } else {
                val dur = r.reach / abs(r.speed)
                val e = Events.active(seed, 40 + i, r.every, dur, t) ?: continue
                val u = t - e.startS
                val x = wrap(e.r1 * s.totalH + r.speed * u, s.totalH)
                // it comes out of the dusk and goes back into it; half way it stops caring about anything and roars
                val alpha = pulse(u, 0.0, 3.0, dur - 3.0, dur)
                if (walks) out += Actor(r, x, world.ground(r.lane, s, x), abs(r.speed * u) / (r.puppet.stride * scale), t, pulse(u, dur * 0.42, dur * 0.47, dur * 0.52, dur * 0.60), alpha)
                // a flyer that only passes: it beats its wings all the way
                else out += Actor(r, x, r.y + r.sway * 0.05 * sin(u * 0.35), u * 0.5, t, 1.0, alpha)
            }
        }
        return out
    }
}

/**
 * The sheet a wall paints its puppets' parts into, once: each part at the size it will be seen
 * at most, with a margin so its edge stays soft. [paint] fills it in white; the wall tints it.
 */
class Sheet(puppets: List<Pair<Puppet, Double>>, val width: Int = 1024) {
    /** A part's place on the sheet (px) and where its pivot is inside that place; [scale] = px per puppet unit. */
    class Cell(val x: Int, val y: Int, val w: Int, val h: Int, val ox: Float, val oy: Float, val scale: Float)

    val cells = HashMap<Puppet, List<Cell>>()
    val height: Int
    /** No part is wider than the sheet. */
    val fits: Boolean

    init {
        // Every part once (benches of one make share their table and their lamp: the same Part in several
        // puppets has one place), the tallest first, in rows: parts of a height lie together and little is wasted.
        class Slot(val part: Puppet.Part, val scale: Float, val w: Int, val h: Int) { var cell: Cell? = null }
        val slots = LinkedHashMap<Pair<Puppet.Part, Float>, Slot>()
        for ((p, pxPerUnit) in puppets) {
            val s = pxPerUnit.toFloat()
            for (part in p.parts) slots.getOrPut(part to s) {
                val b = part.box
                Slot(part, s, ceil((b[2] - b[0]) * s).toInt() + 2 * PAD, ceil((b[3] - b[1]) * s).toInt() + 2 * PAD)
            }
        }
        var x = 0; var y = 0; var row = 0
        for (sl in slots.values.sortedByDescending { it.h }) {
            if (x + sl.w > width) { x = 0; y += row; row = 0 }
            val b = sl.part.box
            sl.cell = Cell(x, y, sl.w, sl.h, PAD - b[0] * sl.scale, PAD + b[3] * sl.scale, sl.scale)
            x += sl.w; row = maxOf(row, sl.h)
        }
        for ((p, pxPerUnit) in puppets) cells[p] = p.parts.map { slots.getValue(it to pxPerUnit.toFloat()).cell!! }
        height = y + row
        fits = cells.values.all { list -> list.all { it.x + it.w <= width } }
    }

    /** Paints every part in its colours (premultiplied by the wall's bitmap), each into its cell (once, however many puppets share it). */
    fun paint(p: Painter) {
        val done = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Cell, Boolean>())
        for ((puppet, list) in cells) for ((i, c) in list.withIndex()) {
            if (!done.add(c)) continue
            // puppet units (y up) -> sheet pixels (y down), kept to the cell
            val cell = Shape().polygon(c.x.toFloat(), c.y.toFloat(), (c.x + c.w).toFloat(), c.y.toFloat(), (c.x + c.w).toFloat(), (c.y + c.h).toFloat(), c.x.toFloat(), (c.y + c.h).toFloat())
            p.clip(cell) { puppet.parts[i].paint(MappedPainter(p, c.scale, 0f, 0f, -c.scale, c.x + c.ox, c.y + c.oy)) }
        }
    }

    companion object {
        const val PAD = 3
        /** The tallest sheet a wall's GPU takes as one texture (and the widest). */
        const val MAX = 4096

        /**
         * A sheet for [puppets] (each with its pixels per unit) that fits a texture (2026-12-01: the
         * laboratory's benches needed more than 4096 rows of a 1024 wide sheet; the wall cut the
         * sheet off there and then took every part from the wrong place). First a wider sheet, then
         * every part a little smaller, until it fits.
         */
        fun fit(puppets: List<Pair<Puppet, Double>>): Sheet {
            Sheet(puppets, 1024).let { if (it.height <= MAX && it.fits) return it }
            // (a wide sheet no taller than it is wide: 16 MB at most, what a small projector can still hold)
            var k = 1.0
            while (true) {
                val s = Sheet(puppets.map { it.first to it.second * k }, 2048)
                if (s.height <= 2048 && s.fits || k < 0.2) return s
                k *= 0.92
            }
        }
    }
}
