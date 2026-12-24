package io.github.bogdanr.polyorama.core.scene.varmints

import io.github.bogdanr.polyorama.core.scene.Rnd
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/** Triangles for the wall: every vertex is x, y (design px, y down), u, v (0..1), light, alpha. */
class Mesh {
    var v = FloatArray(FLOATS * 512); private set
    var ix = ShortArray(3 * 512); private set
    var nv = 0; private set
    var ni = 0; private set

    fun clear() { nv = 0; ni = 0 }
    fun vertex(x: Double, y: Double, tu: Float, tv: Float, light: Float, alpha: Float): Int {
        if ((nv + 1) * FLOATS > v.size) v = v.copyOf(v.size * 2)
        var o = nv * FLOATS
        v[o++] = x.toFloat(); v[o++] = y.toFloat(); v[o++] = tu; v[o++] = tv; v[o++] = light; v[o] = alpha
        return nv++
    }
    fun tri(a: Int, b: Int, c: Int) {
        if (ni + 3 > ix.size) ix = ix.copyOf(ix.size * 2)
        ix[ni++] = a.toShort(); ix[ni++] = b.toShort(); ix[ni++] = c.toShort()
    }
    companion object { const val FLOATS = 6 }
}

/**
 * The body of a [Critter]: puts a [Rig]'s parts where they are now. Feet stand still on the wall while the body goes over
 * them and step when it is their turn, so at any speed and on any curve nothing slides.
 *
 * Works in design px, y up, one metre = [mpx]. Keys of the rig (`k`), metres and seconds:
 *  - `stride` metres per whole step cycle; `wave` legs per wave down the body (0 = alternate legs), `lift` (side view);
 *  - `spine` 1 = body and tail follow the way it came, `bend` most degrees between two body points, `undulate` metres;
 *  - `sway` degrees its body turns as it steps, `bob` metres it rises (side view), `gallop` 1 = bounds when it runs;
 *  - `feel` how much its feelers move (1), `look` degrees its head turns, `nod` metres its head goes ahead at every step;
 *  - `beat` wing beats a second, `fold` narrowest a wing gets (0..1), `spread` degrees a folded wing opens to fly;
 *  - `rock` metres it rocks to and fro as it goes (a mantis);
 *  - `tailwag` degrees; `breath` how much it swells (0.012); `peck` 1 = picks at the ground when it stands; `minpx` 3.
 */
class Puppet(val rig: Rig, key: Long = 0) {
    private val nl = rig.limbs.size
    private val fx = DoubleArray(nl); private val fy = DoubleArray(nl)       // where the foot is, world
    private val sx = DoubleArray(nl); private val sy = DoubleArray(nl)       // where its step began, creature space
    private val swing = BooleanArray(nl)
    private val settle = DoubleArray(nl)                                     // 0 = no, else progress of a step made standing
    private val lifted = DoubleArray(nl)
    private var ph = 0.0
    private var started = false
    private var lastH = 0.0
    private var lastFace = 1.0
    private var run = 0.0
    private var go = 0.0
    private var time = 0.0
    private var beat = 0.0
    private var headA = 0.0
    private var push = 0.0
    /** How often a foot comes down, a second (for the sound). */
    var stepsPerS = 0.0; private set
    /** Its own: two pigeons side by side do not peck in time. */
    private val seed: Double = Rnd.unit(key, rig.species.hashCode().toLong(), 5) * 40
    private val bits = (seed * 1e6).toLong()

    private val stride = rig.k("stride", if (nl == 0) 0.1 else 1.0 * rig.limbs.map { l -> hypot((l.jx.last() - l.jx[0]).toDouble(), (l.jy.last() - l.jy[0]).toDouble()) }.average())
    private val wave = rig.k("wave", 0.0)
    private val lift = rig.k("lift", 0.3 * stride)
    private val spine = rig.k("spine", 0.0) > 0
    private val bend = Math.toRadians(rig.k("bend", 14.0))
    private val undulate = rig.k("undulate", 0.0)
    private val sway = Math.toRadians(rig.k("sway", 2.0))
    private val bob = rig.k("bob", 0.0)
    private val gallop = rig.k("gallop", 0.0) > 0
    private val feel = rig.k("feel", 1.0)
    private val look = Math.toRadians(rig.k("look", 8.0))
    private val nod = rig.k("nod", 0.0)
    private val beatHz = rig.k("beat", 7.0)
    private val fold = rig.k("fold", 0.3)
    private val spread = Math.toRadians(rig.k("spread", 0.0))
    private val tailwag = Math.toRadians(rig.k("tailwag", if (rig.side) 10.0 else 5.0))
    private val breath = rig.k("breath", 0.012)
    private val peck = rig.k("peck", 0.0) > 0
    private val minPx = rig.k("minpx", 3.0)
    private val neck = rig.k("neck", 0.0)
    private val bow = Math.toRadians(rig.k("bow", 0.0))
    private val rock = rig.k("rock", 0.0)
    /** Seconds of one step made standing: a big one takes its time. */
    private val settleS = (0.10 + 1.2 * stride).coerceIn(0.13, 0.30)
    private val flat = rig.side && rig.k("flat", 0.0) > 0
    /** Seen from the side it tips about its hips, not about the ground. */
    private val hipX = if (rig.side && nl > 0) rig.limbs.map { it.jx[0].toDouble() }.average() else 0.0
    private val hipY = if (rig.side && nl > 0) rig.limbs.map { it.jy[0].toDouble() }.average() else 0.0
    private val trick = Varmints.byId(rig.species)?.trick
    /** How far it is into its trick; how far it is lifted off the ground as it bounces along, px. */
    private var act = 0.0
    private var rise = 0.0
    /** How far it has drawn into its shell, for the part that is being placed. */
    private var tuck = 0.0
    private val hind: Limb? = rig.limbs.filter { it.steps }.maxByOrNull { it.row }
    private var bowA = 0.0
    /** How far it has drawn itself back before a leap. */
    private var drawn = 0.0
    /** How it leans into a turn in the air, -1..1 (left up). */
    private var bank = 0.0
    /** How far a lifted foot hangs down: most just after it left the ground. */
    private val tipped = DoubleArray(nl)
    private val neckX: Double; private val neckY: Double

    // The way it came, as a chain of points each a [SEG] behind the one before (metres to the px of now).
    private val back = max(0.0, -rig.parts.minOf { it.px.min() }.toDouble()) * 1.1
    private val seg = max(0.004, back / 14)
    private val chain = if (spine) 16 else 0
    private val cx = DoubleArray(chain); private val cy = DoubleArray(chain)

    private var px = 0.0; private var py = 0.0; private var ch = 1.0; private var shh = 0.0
    private var mpx = Varmints.PX_PER_M
    private var c: Critter? = null
    private var pivX = 0.0; private var pivY = 0.0; private var wag = 0.0
    private var bodyA = 0.0; private var bodyY = 0.0; private var bodyX = 0.0; private var swell = 1.0
    private var headX = 0.0; private var headY = 0.0
    private var wingK1 = 1.0; private var wingK2 = 1.0; private var wingOpen = 0.0; private var wingBlur = false
    private var grow = 1.0
    private val rx = DoubleArray(64); private val ry = DoubleArray(64)
    private var ox = 0.0; private var oy = 0.0

    init {
        val h = rig.parts.firstOrNull { it.name == "head" }
        neckX = (h?.px?.first() ?: 0f).toDouble(); neckY = (h?.py?.first() ?: 0f).toDouble()
    }

    /** The bone a leg's place in the gait comes from: two of one side never lift together with their neighbours. */
    private fun offset(l: Limb): Double {
        val s = if (l.side > 0) 0 else 1
        if (wave > 0) return l.row / wave + 0.5 * s
        if (gallop && run > 0.5) return 0.5 * l.row + 0.09 * s
        return 0.5 * ((l.row + s) % 2) + (if (rig.limbs.size > 6) 0.05 * l.row else 0.0)
    }

    // ---- creature space <-> the wall --------------------------------------------------------------------------------

    private fun out(x: Double, y: Double) {
        if (rig.side) { ox = px + x * flip() * mpx; oy = py + y * mpx }
        else { ox = px + (x * ch - y * shh) * mpx * grow; oy = py + (x * shh + y * ch) * mpx * grow }
    }
    private fun flip(): Double { val f = c?.face ?: 1.0; return if (abs(f) < 0.22) 0.22 * (if (f < 0) -1 else 1) else f }

    private fun back(wx: Double, wy: Double) {
        val dx = wx - px; val dy = wy - py
        if (rig.side) { ox = dx / (flip() * mpx); oy = dy / mpx }
        else { ox = (dx * ch + dy * shh) / (mpx * grow); oy = (-dx * shh + dy * ch) / (mpx * grow) }
    }

    /** A point of the resting creature, moved with its body (sway, bob, the way it came), still in creature space. */
    private fun body(x0: Double, y0: Double) {
        var x = x0; var y = y0 * swell
        if (tuck > 0) { x = SHELL + (x - SHELL) * (1 - 0.72 * tuck); y *= 1 - 0.25 * tuck }
        if (chain > 0 && x < 0) {
            val s = -x / seg
            val i = min(s.toInt(), chain - 2); val f = s - i
            val ax = cx[i]; val ay = cy[i]; val bx = cx[i + 1]; val by = cy[i + 1]
            var tx = ax - bx; var ty = ay - by; val l = max(1e-6, hypot(tx, ty)); tx /= l; ty /= l
            // Smooth across the joints: the direction turns from one piece to the next.
            val j = if (f > 0.5) min(i + 1, chain - 2) else max(i - 1, 0)
            var ux = cx[j] - cx[j + 1]; var uy = cy[j] - cy[j + 1]; val ul = max(1e-6, hypot(ux, uy)); ux /= ul; uy /= ul
            val w = abs(f - 0.5); tx = tx * (1 - w) + ux * w; ty = ty * (1 - w) + uy * w
            val un = (undulate * sin(TAU * (ph + x / max(0.02, back) * 0.9)) * go + wag * 0.09 * back * sin(TAU * (2.6 * time + 0.8 * x / max(0.02, back)))) * min(1.0, -x / (0.35 * back + 1e-6))
            back(ax + (bx - ax) * f, ay + (by - ay) * f)
            val cxl = ox; val cyl = oy
            // The direction of the piece in creature space.
            val dlx = tx * ch + ty * shh; val dly = -tx * shh + ty * ch
            x = cxl - dly * (y + un); y = cyl + dlx * (y + un)
            ox = x; oy = y; return
        }
        if (bodyA != 0.0) { val ca = cos(bodyA); val sa = sin(bodyA); val dx = x - pivX; val dy = y - pivY; x = pivX + dx * ca - dy * sa; y = pivY + dx * sa + dy * ca }
        ox = x + bodyX; oy = y + bodyY
    }

    private fun head(x: Double, y: Double) {
        val dx = x - neckX; val dy = y - neckY
        // The base of the neck stays on the body while the head goes ahead or turns: the neck between them bends.
        val r = hypot(dx, dy)
        val w = if (neck > 0) smooth(r / neck) else 1.0
        // An even bend over the neck's length: seen from its base a point has turned this much.
        val a = headA * (if (neck <= 0) 1.0 else if (r < neck) r / (2 * neck) else 1 - neck / (2 * r))
        val ca = cos(a); val sa = sin(a)
        body(neckX + dx * ca - dy * sa + headX * w, neckY + dx * sa + dy * ca + headY * w)
    }

    // ---- moving -----------------------------------------------------------------------------------------------------

    /** Moves the body on by [dt] to where [k] is, at ([x],[y]) design px (y down) heading [h]. */
    fun step(k: Critter, x: Double, y: Double, h: Double, dt: Double, metre: Double) {
        c = k; mpx = metre; time += dt
        val npx = x; val npy = -y
        val moved = if (started) hypot(npx - px, npy - py) else 0.0
        if (moved > 0.5 * mpx) started = false
        val h1 = if (started) lastH else h
        val turned = if (started) abs(Critter.wrap(h - lastH)) else 0.0
        val was0 = px; val was1 = py
        px = npx; py = npy; ch = cos(h); shh = sin(h); lastH = h
        val air = k.air
        val leapH = if (k.leap > 0) sin(PI * min(1.0, k.leap)) else 0.0
        grow = 1 + 0.16 * leapH + (if (k.flies) 0.10 * air else 0.0)
        val turnedRound = rig.side && sign(k.face) != sign(lastFace); lastFace = k.face
        if (!started) { chainReset(); home(); started = true }
        if (turnedRound) home()
        chainFollow()

        // Pushed aside by another one it steps too, that way; k.v alone would have it slide.
        val along = if (moved > 1e-6) ((npx - was0) * ch + (npy - was1) * shh) / moved else 1.0
        val across = if (moved > 1e-6) (-(npx - was0) * shh + (npy - was1) * ch) / moved else 0.0
        push += ((if (dt > 0 && air < 0.3 && k.leap == 0.0) moved / dt / mpx else 0.0) - push) * min(1.0, 12 * dt)
        val aside = push > 1.3 * k.v / mpx + 0.01
        val speed = if (aside) push else k.v / mpx
        val cr = rig.k("cruise", 0.2)
        run += ((if (speed > 2.0 * cr) 1.0 else 0.0) - run) * min(1.0, 8 * dt)
        go += (min(1.0, speed / (0.5 * cr)) - go) * min(1.0, 10 * dt)
        // One that follows its own way turns with no more steps than the way is long.
        val travel = if (rig.side || chain > 0) moved / mpx else moved / mpx + turned * 0.3 * rig.reach
        val eff = max(stride, if (dt > 0) travel / dt / MAX_STEP_HZ else 0.0)
        if (air < 0.5 && k.leap == 0.0) { ph += travel / eff; if (dt > 0) stepsPerS += (travel / eff / dt * rig.limbs.count { it.steps } - stepsPerS) * 0.3 } else stepsPerS = 0.0
        val sw = if (nl > 20) 0.3 else 0.36 + 0.12 * run

        val s1 = sin(TAU * ph); val still = 1 - go
        bodyA = if (rig.side) (if (gallop) 0.07 * run * sin(TAU * ph + 0.8) else 0.0) else sway * s1 * go
        bodyY = if (rig.side) bob * (0.5 - 0.5 * cos(TAU * ph * (if (gallop && run > 0.5) 1 else 2))) * go else 0.0
        // A walk is a push and a pause at every step; a bird's body tips a little with it.
        bodyX = if (rig.side && !gallop) 0.05 * stride * sin(2 * TAU * ph) * go else rock * sin(TAU * 1.1 * time + seed) * (0.35 * restless(0.5) + go)
        if (rig.side && !gallop) bodyA += 0.022 * sin(TAU * ph + 0.6) * go
        if (!rig.side && chain == 0) { drawn += (-0.09 * rig.length * k.crouch - drawn) * min(1.0, 16 * dt); bodyX += drawn }
        if (bow > 0) { bowA += (bow * bowing() * still - bowA) * min(1.0, 7 * dt); bodyA -= bowA }
        swell = 1 + breath * sin(TAU * 0.9 * time + seed) * (0.3 + 0.7 * still) - (if (rig.side) 0.0 else 0.05 * k.crouch)
        // The head: looks about when it stands, keeps still over the ground at every step of a bird.
        // It looks somewhere and keeps looking there, then somewhere else at once: no head swings like a pendulum.
        val restless = restless(0.9)
        val want = look * still * glance() * (if (rig.side) 0.8 else 0.4 + 0.6 * restless) +
            (if (gallop) 0.12 * look * still * restless * sin(time * 37) else 0.0) - pecking(still)
        headA += (want - headA) * min(1.0, (if (rig.side) 20 else 14) * dt)
        headX = 0.0; headY = 0.0
        if (nod > 0) { val f = frac(ph * 2); headX = nod * go * (if (f < 0.7) 0.5 - f / 0.7 else -0.5 + smooth((f - 0.7) / 0.3)) }

        // What it was asked for, and how it bounces when it was called.
        act = k.act
        pivX = hipX; pivY = hipY; wag = 0.0
        val jab = max(0.0, sin(TAU * 1.6 * time)).pow(3)
        when (trick) {
            Trick.REAR -> if (hind != null) {
                pivX += (hind.jx[0] - hipX) * act; pivY += (hind.jy[0] - hipY) * act
                bodyA += 0.82 * act; bodyY += 0.22 * hipY * act; headA += (-0.45 + 0.06 * sin(time * 31)) * act
            }
            Trick.CAW -> { val u = max(0.0, sin(TAU * 1.55 * time)); bodyA += act * (0.10 - 0.34 * u); headA += act * (0.30 + 0.12 * u); headX += 0.018 * act * u }
            Trick.BOW -> { val u = 0.5 - 0.5 * cos(TAU * 0.9 * time); bodyA -= act * 0.42 * u; headA -= act * 0.35 * u; bodyY -= 0.1 * hipY * act * u }
            Trick.STRIKE -> { bodyA -= act * (0.10 + 0.10 * jab); bodyX += 0.012 * act }
            Trick.THREAT -> { bodyX -= 0.16 * rig.length * act; grow += 0.08 * act }
            Trick.STING -> { bodyX += 0.010 * act * jab; grow += 0.04 * act }
            Trick.WAG -> { wag = act; grow += 0.05 * act * sin(TAU * 1.6 * time) }
            Trick.RING -> wag = 0.35 * act
            else -> {}
        }
        val hop = abs(sin(PI * Critter.BEAT_HZ * (if (k.v > 8) 1.7 else 1.0) * time))
        rise = if (rig.side) 0.10 * min(0.2, rig.length) * mpx * k.glee * hop else 0.0
        if (!rig.side) grow += 0.07 * k.glee * hop * (1 - air)

        // Wings.
        beat = frac(beat + dt * beatHz * (0.9 + 0.2 * sin(time * 2.1)))
        wingBlur = beatHz > 12 && air > 0.4
        wingOpen = spread * smooth(air)
        bank += ((if (dt > 0) (Critter.wrap(h - h1) / dt / 4).coerceIn(-1.0, 1.0) * air else 0.0) - bank) * min(1.0, 8 * dt)
        if (air > 0.02 && beatHz <= 12) {
            val up = cos(TAU * beat)
            wingK1 = 1 - air * (1 - fold) * (0.5 + 0.5 * up)
            wingK2 = 1 - air * (1 - fold) * (0.5 + 0.5 * cos(TAU * (beat - 0.14)))
            if (!rig.side) { bodyX = 0.0; py += 0.018 * mpx * sin(TAU * beat) * air }
        } else { val shiver = 0.05 * restless.pow(3) * (0.5 + 0.5 * sin(time * 9)); wingK1 = 1 - shiver; wingK2 = 1 - shiver }

        // Feet.
        val dirX = if (rig.side || !aside) 1.0 else along; val dirY = if (rig.side || !aside) 0.0 else across
        // In a run the legs do not reach further than this: the feet skim, which nobody sees at that speed.
        val reach = (1 - sw) * min(eff, 1.35 * stride) / 2
        var busy = settle.any { it > 0 }
        for (i in 0 until nl) {
            val l = rig.limbs[i]
            if (!l.steps) continue
            val n = l.jx.size - 1
            val hx = l.jx[n].toDouble(); val hy = l.jy[n].toDouble()
            lifted[i] = 0.0; tipped[i] = 0.0
            if (k.leap > 0 || (k.flies && air > 0.3)) {
                // In the air: a flyer's drawn in.
                val hipX = l.jx[0].toDouble(); val hipY = l.jy[0].toDouble()
                val len = hypot(hx - hipX, hy - hipY)
                if (!k.flies) { leapFoot(i, l, k.leap, hx, hy, hipX, hipY, len); swing[i] = false; settle[i] = 0.0; continue }
                val tx = hipX - (0.45 + 0.25 * l.row) * len; val ty = hipY + (hy - hipY) * 0.38
                out(hx + (tx - hx) * air, hy + (ty - hy) * air); fx[i] = ox; fy[i] = oy
                swing[i] = false; settle[i] = 0.0
                continue
            }
            if (act > 0.02 && l.row == 0 && (trick == Trick.REAR || trick == Trick.THREAT)) {
                // Off the ground: a rat's hands go up with its chest, a spider's front legs are shaken at whoever is there.
                back(fx[i], fy[i]); val gx = ox; val gy = oy
                val tx: Double; val ty: Double
                if (trick == Trick.REAR) {
                    val qx = l.jx[0] + 0.55 * (hx - l.jx[0]) + 0.10 * rig.length; val qy = l.jy[0] + 0.55 * (hy - l.jy[0]) + 0.004 * sin(time * 23 + 2 * l.side)
                    body(qx, qy); tx = ox; ty = oy
                } else {
                    // Like flags: both out to the sides, then together in front.
                    val w = sin(TAU * 1.7 * time)
                    tx = hx + rig.reach * (0.10 - 0.22 * w); ty = hy + l.side * rig.reach * (0.22 + 0.42 * w)
                }
                val a = min(1.0, 14 * dt)
                out(gx + (tx - gx) * a, gy + (ty - gy) * a); fx[i] = ox; fy[i] = oy; swing[i] = false; settle[i] = 0.0
                continue
            }
            body0(hx, hy); val bx = ox; val by = oy
            val f = frac(ph + offset(l))
            val moving = speed > 0.004 || turned > 0.002
            if (moving && f < sw) {
                if (!swing[i]) { swing[i] = true; settle[i] = 0.0; back(fx[i], fy[i]); sx[i] = ox; sy[i] = oy }
                val u = smooth(f / sw)
                val tx = bx + dirX * reach * min(1.0, speed / 0.02)
                lifted[i] = sin(PI * f / sw); tipped[i] = lifted[i] * (1 - f / sw) * 1.3
                val ty = by + dirY * reach * min(1.0, speed / 0.02)
                val lx = sx[i] + (tx - sx[i]) * u; val ly = sy[i] + (ty - sy[i]) * u
                out(lx, if (rig.side) hy + lift * lifted[i] * (0.5 + 0.5 * go) else ly); fx[i] = ox; fy[i] = oy
            } else {
                if (swing[i]) { swing[i] = false; if (rig.side) { back(fx[i], fy[i]); out(ox, hy); fy[i] = oy } }
                back(fx[i], fy[i])
                val dx = ox - bx; val dy = oy - by
                if (settle[i] > 0) {
                    settle[i] += dt / settleS
                    val u = smooth(min(1.0, settle[i]))
                    out(sx[i] + (bx - sx[i]) * u, (if (rig.side) hy + 0.5 * lift * sin(PI * min(1.0, settle[i])) else sy[i] + (by - sy[i]) * u))
                    fx[i] = ox; fy[i] = oy
                    if (settle[i] >= 1) settle[i] = 0.0
                } else if (!moving && !busy && hypot(dx, dy) > 0.22 * stride) {
                    settle[i] = 1e-6; sx[i] = ox; sy[i] = oy; busy = nl <= 20
                } else {
                    // Dragged along only when it would be torn off.
                    val far = hypot(dx, dy); val most = max(reach * 1.2, 0.6 * stride)
                    if (far > most) { out(bx + dx / far * most, if (rig.side) hy else by + dy / far * most); fx[i] = ox; fy[i] = oy }
                }
            }
        }
    }

    /**
     * A leap, [t] 0..1: the hind feet stay where they are and push until the legs are long, trail behind, and are drawn up
     * again to land; the hands are laid along the body, then reach ahead and touch down first.
     */
    private fun leapFoot(i: Int, l: Limb, t: Double, hx: Double, hy: Double, hipX: Double, hipY: Double, len: Double) {
        if (l.row > 0) {
            if (t < PUSH) { back(fx[i], fy[i]); sx[i] = ox; sy[i] = oy; return }
            val a = smooth((t - PUSH) / 0.18); val b = smooth((t - 0.52) / 0.46)
            val tx = hipX - 0.86 * chainLen(l); val ty = hipY + 0.42 * len * l.side
            val x = sx[i] + (tx - sx[i]) * a; val y = sy[i] + (ty - sy[i]) * a
            out(x + (hx - x) * b, y + (hy - y) * b)
        } else {
            if (t > 0.9) return
            if (t < 0.03) { back(fx[i], fy[i]); sx[i] = ox; sy[i] = oy }
            val a = smooth((t - 0.03) / 0.25); val b = smooth((t - 0.42) / 0.42)
            val tx = hipX - 0.45 * len; val ty = hipY + 0.55 * (hy - hipY)
            val x = sx[i] + (tx - sx[i]) * a; val y = sy[i] + (ty - sy[i]) * a
            out(x + (hx + 0.30 * len - x) * b, y + (hy * 0.95 - y) * b)
        }
        fx[i] = ox; fy[i] = oy
    }

    /** Restless now and then, 0..1. */
    private fun restless(rate: Double) = max(0.0, sin(time * rate + seed)).pow(2)

    /** -1..1: where it looks. Held for a while, then changed in a tenth of a second. */
    private fun glance(): Double {
        fun hold(t: Double, salt: Long): Double {
            val n = floor(t).toLong(); val a = Rnd.unit(n - 1, bits, salt); val b = Rnd.unit(n, bits, salt)
            return (a + (b - a) * smooth((t - n) * 9 / 1.4)) * 2 - 1
        }
        return 0.65 * hold(time * 0.55 + seed, 1) + 0.35 * hold(time * 1.4 + seed, 2)
    }

    /** When it picks in this stretch of [PECK_S]: how long ago it bent down (< 0 = not yet), and how often it picks. */
    private var peckN = 0
    private fun peckT(): Double {
        val t = time / PECK_S + seed; val n = floor(t).toLong()
        peckN = if (Rnd.unit(n, bits, 3) < 0.6) 1 + (Rnd.unit(n, bits, 4) * 4).toInt() else 0
        return (t - n) * PECK_S - 0.3 - 1.2 * Rnd.unit(n, bits, 5)
    }

    private fun pecking(still: Double): Double {
        if (!peck) return 0.0
        val t = peckT() - 0.35
        if (t < 0 || t > peckN * PICK_S) return 0.0
        // Down fast, up slower, not all the way between two.
        val f = frac(t / PICK_S); val last = t > (peckN - 1) * PICK_S
        val d = if (f < 0.3) smooth(f / 0.3) else if (f < 0.42) 1.0 else 1 - smooth((f - 0.42) / 0.58)
        val floor = if (last && f > 0.42 || t < 0.3 * PICK_S) 0.0 else 0.45
        return still * Math.toRadians(rig.k("peckdeg", 55.0)) * max(d, floor)
    }

    /** 0..1: down to the ground for as long as it picks (see [pecking]). */
    private fun bowing(): Double {
        if (!peck) return 0.0
        val t = peckT()
        return if (peckN == 0) 0.0 else smooth(t / 0.45) * (1 - smooth((t - 0.35 - peckN * PICK_S) / 0.5))
    }

    private fun chainLen(l: Limb, n: Int = l.jx.size): Double { var s = 0.0; for (i in 1 until n) s += hypot(l.jx[i] - l.jx[i - 1], l.jy[i] - l.jy[i - 1]); return s }

    /** [body] without sway and bob: where a foot would like to stand. */
    private fun body0(x: Double, y: Double) { val a = bodyA; val b = bodyY; val s = swell; bodyA = 0.0; bodyY = 0.0; swell = 1.0; if (rig.side) { ox = x; oy = y } else body(x, y); bodyA = a; bodyY = b; swell = s }

    private fun home() {
        for (i in 0 until nl) { val l = rig.limbs[i]; body0(l.jx.last().toDouble(), l.jy.last().toDouble()); out(ox, oy); fx[i] = ox; fy[i] = oy; swing[i] = false; settle[i] = 0.0 }
    }

    private fun chainReset() { for (i in 0 until chain) { cx[i] = px - ch * i * seg * mpx; cy[i] = py - shh * i * seg * mpx } }
    private fun chainFollow() {
        if (chain == 0) return
        cx[0] = px; cy[0] = py
        var dir = kotlin.math.atan2(shh, ch)
        val s = seg * mpx * grow
        for (i in 1 until chain) {
            var a = kotlin.math.atan2(cy[i - 1] - cy[i], cx[i - 1] - cx[i])
            // No sharper bend than its body allows.
            a = dir + Critter.wrap(a - dir).coerceIn(-bend, bend)
            cx[i] = cx[i - 1] - cos(a) * s; cy[i] = cy[i - 1] - sin(a) * s
            dir = a
        }
    }

    /** Where the feet are, design px, y down. */
    fun feet(): List<Pair<Double, Double>> = List(nl) { fx[it] to -fy[it] }

    // ---- drawing ----------------------------------------------------------------------------------------------------

    /** Adds the creature to [m], x measured from [left]. */
    fun draw(m: Mesh, left: Double, light: Double, alpha: Double) {
        limbAt.fill(-1)
        for (i in 0 until nl) { val l = rig.limbs[i]; for (j in l.bones.indices) limbAt[l.bones[j]] = i * 64 + j }
        for (pi in rig.parts.indices) {
            val p = rig.parts[pi]
            val onHead = p.name.startsWith(Rig.ON_HEAD) || p.name == "head"
            val name = p.name.removePrefix(Rig.ON_HEAD)
            tuck = if (trick == Trick.HIDE && name != "shell") act else 0.0
            var a = alpha
            val li = limbAt[pi]
            if (li >= 0) {
                val l = rig.limbs[li / 64]; joints(li / 64, l, onHead)
                val j = li % 64
                rx[0] = qx[j]; ry[0] = qy[j]; rx[1] = qx[j + 1]; ry[1] = qy[j + 1]
                strip(m, p, 2, left, light, a)
                continue
            }
            val n = p.n
            when {
                name.startsWith("wing") -> {
                    val side = if (p.py.last() >= p.py.first()) 1 else -1
                    val hx = p.px[0].toDouble(); val hy = p.py[0].toDouble()
                    if (wingBlur) {
                        // Too fast to see: a soft fan of faint wings, never twice at the same place.
                        for (q in 0 until GHOSTS) {
                            val an = side * (wingOpen + 0.075 * (q - (GHOSTS - 1) / 2.0) + 0.03 * sin(time * 71))
                            for (i in 0 until n) { turned(p.px[i] - hx, p.py[i] - hy, an); body(hx + ox, hy + oy * 0.9); out(ox, oy); rx[i] = ox; ry[i] = oy }
                            strip(m, p, n, left, light, a * 0.36 * (1 - 0.7 * abs(q / (GHOSTS - 1.0) - 0.5) * 2).pow(0.8) * 0.34)
                        }
                        continue
                    }
                    for (i in 0 until n) {
                        turned(p.px[i] - hx, p.py[i] - hy, side * wingOpen)
                        val wy = hy + oy; val wx = hx + ox
                        // The inner half and the outer half fold one after the other.
                        val mid = 0.45 * rig.reach; val ay = abs(wy)
                        val y = sign(wy) * (min(ay, mid) * wingK1 + max(0.0, ay - mid) * wingK2) * (1 - 0.22 * max(0.0, bank * side))
                        body(wx, y); out(ox, oy); rx[i] = ox; ry[i] = oy
                    }
                    strip(m, p, n, left, light * (0.72 + 0.28 * wingK2), a)
                }
                name.startsWith("ant") || (name.startsWith("tail") && !spine) -> {
                    val tail = name.startsWith("tail")
                    val side = if (name.contains(".r")) -1.0 else 1.0
                    val burst = max(0.0, sin(time * 1.3 + seed + side)).pow(2)
                    val still = 1 - go
                    var ax = 0.0
                    var x = p.px[0].toDouble(); var y = p.py[0].toDouble()
                    place(x, y, onHead); rx[0] = ox; ry[0] = oy
                    for (i in 1 until n) {
                        val f = i / (n - 1.0)
                        ax += if (tail) tailwag / (n - 1) * 2.2 * (sin(time * (1.4 + 5 * go) + seed - 4.2 * f) * (0.35 + 0.65 * go))
                        else feel / (n - 1) * (side * 0.28 * sin(time * 1.7 + seed + 1.9 * side) * (0.4 + 0.6 * still) +
                            0.42 * still * burst * sin(time * 7.3 + side * 1.4 - 1.5 * f) + 0.10 * go * sin(time * 13 + side - 2 * f))
                        turned(p.px[i] - p.px[i - 1], p.py[i] - p.py[i - 1], ax)
                        x += ox; y += oy
                        place(x, y, onHead); rx[i] = ox; ry[i] = oy
                        if (tail && act > 0 && trick == Trick.STING) {
                            // Up over its back, seen from above: out behind, then forward again to the sting.
                            val stab = max(0.0, sin(TAU * 1.6 * time)).pow(3)
                            place(p.px[0] - 0.024 * sin(PI * min(1.0, 1.15 * f)) + (0.068 + 0.022 * stab) * f * f, 0.25 * y, false)
                            rx[i] += (ox - rx[i]) * act; ry[i] += (oy - ry[i]) * act
                        } else if (tail && act > 0 && rig.side) {
                            // It stays on the ground when the rest of the animal goes up.
                            val gx = rx[0] + (x - p.px[0]) * flip() * mpx
                            val gy = min(ry[0], py + mpx * max(p.py[i].toDouble(), (1 - 2.2 * f) * (ry[0] - py) / mpx))
                            rx[i] += (gx - rx[i]) * act; ry[i] += (gy - ry[i]) * act
                        }
                    }
                    strip(m, p, n, left, light, a)
                }
                else -> { for (i in 0 until n) { place(p.px[i].toDouble(), p.py[i].toDouble(), onHead); rx[i] = ox; ry[i] = oy }; strip(m, p, n, left, light, a) }
            }
        }
    }
    private val limbAt = IntArray(rig.parts.size)

    private fun place(x: Double, y: Double, onHead: Boolean) { if (onHead) head(x, y) else body(x, y); out(ox, oy) }
    private fun turned(x: Float, y: Float, a: Double) = turned(x.toDouble(), y.toDouble(), a)
    private fun turned(x: Double, y: Double, a: Double) { val ca = cos(a); val sa = sin(a); ox = x * ca - y * sa; oy = x * sa + y * ca }

    private val qx = DoubleArray(12); private val qy = DoubleArray(12)

    /** The joints of a leg between its hip on the body and its foot on the wall: bent as at rest, more when they are near. */
    private fun joints(i: Int, l: Limb, onHead: Boolean) {
        val n = l.jx.size
        place(l.jx[0].toDouble(), l.jy[0].toDouble(), onHead); val hx = ox; val hy = oy
        if (!l.steps) {
            val w = 0.05 * sin(time * 1.6 + l.side + seed) + 0.03 * sin(time * 4.1 + 2 * l.side)
            qx[0] = hx; qy[0] = hy
            var x = l.jx[0].toDouble(); var y = l.jy[0].toDouble()
            val stab = max(0.0, sin(TAU * 1.6 * time - 0.5 * l.side)).pow(2)
            for (j in 1 until n) {
                var a = w * j
                if (act > 0 && trick == Trick.STRIKE) a += act * (0.6 + 0.4 * stab) * Critter.wrap(REACH[min(j, 4) - 1] - kotlin.math.atan2((l.jy[j] - l.jy[j - 1]).toDouble(), (l.jx[j] - l.jx[j - 1]).toDouble()))
                else if (act > 0 && trick == Trick.STING) a += act * l.side * (0.42 - 0.10 * j)
                turned(l.jx[j] - l.jx[j - 1], l.jy[j] - l.jy[j - 1], a); x += ox; y += oy; place(x, y, onHead); qx[j] = ox; qy[j] = oy }
            return
        }
        val s = mpx * grow
        // A foot of its own (hip, knee, heel, toe): it stays flat while it stands, tips down as it is lifted, and its heel
        // comes up when the body has gone too far ahead for the leg.
        val foot = flat && n >= 4
        val last = if (foot) n - 1 else n
        var gx = fx[i]; var gy = fy[i]
        if (foot) {
            val ax = (l.jx[n - 2] - l.jx[n - 1]).toDouble(); val ay = (l.jy[n - 2] - l.jy[n - 1]).toDouble()
            val most = 0.985 * chainLen(l, last) * s
            var tip = 0.9 * tipped[i]
            while (true) {
                turned(ax, ay, -tip); gx = fx[i] + ox * flip() * s; gy = fy[i] + oy * s
                if (tip > 1.1 || (gx - hx) * flip() > 0 || hypot(gx - hx, gy - hy) <= most) break
                tip += 0.05
            }
            qx[n - 1] = fx[i]; qy[n - 1] = fy[i]
        }
        // At rest: along the line hip -> foot, and beside it.
        val bx = (l.jx[last - 1] - l.jx[0]).toDouble(); val by = (l.jy[last - 1] - l.jy[0]).toDouble()
        val l0 = max(1e-6, hypot(bx, by))
        val mir = if (rig.side) sign(flip()) else 1.0
        var dx = gx - hx; var dy = gy - hy
        val want = chainLen(l, last)
        // Never longer than its bones.
        val pull = hypot(dx, dy) / (s * want * 0.985); if (pull > 1) { dx /= pull; dy /= pull }
        val d = max(1e-6, hypot(dx, dy))
        val along = d / s / l0
        // How far beside the line the knees go so that the bones keep their length.
        var lo = 0.0; var hi = 4.0
        repeat(9) { val q = (lo + hi) / 2; var len = 0.0
            for (j in 1 until last) { val ux = l.jx[j] - l.jx[j - 1]; val uy = l.jy[j] - l.jy[j - 1]
                len += hypot((ux * bx + uy * by) / l0 * along, (-ux * by + uy * bx) / l0 * q) }
            if (len < want) lo = q else hi = q }
        val side = min((lo + hi) / 2, 2.2)
        for (j in 0 until last) {
            val ux = l.jx[j] - l.jx[0]; val uy = l.jy[j] - l.jy[0]
            val al = (ux * bx + uy * by) / l0 * along * s; val be = (-ux * by + uy * bx) / l0 * side * s * mir
            qx[j] = hx + (dx * al - dy * be) / d; qy[j] = hy + (dy * al + dx * be) / d
        }
    }

    /** One strip along rx, ry (world px): its picture laid over it, a hair-thin one made wide enough to see. */
    private fun strip(m: Mesh, p: Part, n: Int, left: Double, light: Double, alpha: Double) {
        val s = mpx * grow
        val wide = 2 * p.ink * s
        // Feelers may be finer than legs.
        val least = if (p.name.removePrefix(Rig.ON_HEAD).startsWith("ant")) 0.6 * minPx else minPx
        val hw = p.hw * s * (if (wide < least) min(MAX_THICK, least / wide) else 1.0)
        val total = p.capA + p.len + p.capB
        val li = (light * p.shade).toFloat(); val al = alpha.toFloat()
        val u0 = p.u / rig.atlasW.toFloat(); val du = p.uw / rig.atlasW.toFloat()
        val v0 = p.v / rig.atlasH.toFloat(); val dv = p.vh / rig.atlasH.toFloat()
        // Seen from the side and facing left the picture is mirrored; a mirrored part is the other way up once more.
        val up = (if (rig.side && flip() < 0) -1 else 1) * (if (p.mirror) -1 else 1)
        val vL = if (up > 0) v0 else v0 + dv; val vR = if (up > 0) v0 + dv else v0
        var prev = -1
        var run = 0f
        for (i in -1..n) {
            val a = i.coerceIn(0, n - 1)
            val b0 = max(0, a - 1); val b1 = min(n - 1, a + 1)
            var tx = rx[b1] - rx[b0]; var ty = ry[b1] - ry[b0]; val l = max(1e-6, hypot(tx, ty)); tx /= l; ty /= l
            if (i in 1 until n) run += hypot(p.px[i] - p.px[i - 1], p.py[i] - p.py[i - 1])
            val cap = when (i) { -1 -> -p.capA * s; n -> p.capB * s; else -> 0.0 }
            val x = rx[a] + tx * cap - left; val y = ry[a] + ty * cap
            val t = when (i) { -1 -> 0f; n -> 1f; else -> (p.capA + run) / total }
            val q = m.vertex(x - ty * hw, -(y + rise + tx * hw), u0 + du * t, vL, li, al)
            m.vertex(x + ty * hw, -(y + rise - tx * hw), u0 + du * t, vR, li, al)
            if (prev >= 0) { m.tri(prev, prev + 1, q); m.tri(prev + 1, q + 1, q) }
            prev = q
        }
    }

    private companion object {
        const val TAU = 2 * PI
        /** Faster steps than this flicker at 30 frames a second. */
        const val MAX_STEP_HZ = 5.0
        const val MAX_THICK = 2.4
        /** How many faint wings make a buzzing one. */
        const val GHOSTS = 15
        const val PECK_S = 6.2
        /** The part of a leap its hind feet still push. */
        const val PUSH = 0.24
        const val PICK_S = 0.46
        /** The middle of a snail's shell. */
        const val SHELL = -0.027
        /** The way each piece of a mantis' arm points when it strikes. */
        val REACH = doubleArrayOf(-0.10, 0.22, -0.12, -0.35)
        fun frac(a: Double) = a - floor(a)
        fun smooth(a: Double): Double { val t = a.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
    }
}
