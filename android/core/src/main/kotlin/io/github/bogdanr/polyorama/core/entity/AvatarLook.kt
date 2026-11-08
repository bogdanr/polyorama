package io.github.bogdanr.polyorama.core.entity

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A drawn god's director (plan entity-v1, E5b): from the shared [EntityMotion.Pose] and the [Gaze],
 * every value its shader takes, one frame at a time ([names] in the order of the array [step] fills).
 * Its summon and dismissal are timelines of its own ([summonS], [dismissS]), not fades. Pure, so the
 * host look-dev harness renders exactly what the wall shows.
 */
interface AvatarLook {
    val avatar: EntityAvatar
    /** The body pass's shader (assets/entity/<shader>.glsl); empty: no body pass (a mesh god). */
    val shader: String
    val names: List<String>
    /** How far from its centre it can draw, design px (the scissor box), and where its centre sits. */
    val radius: Float
    val centreY: Float
    val summonS: Double
    val dismissS: Double
    /** It leaves by its own ritual ([EntityMotion.timing]); false: the stage fades and shrinks it. */
    val ritual: Boolean get() = true
    /** Textures its shader bakes once per surface (what never changes: engravings, scales). */
    val bakes: List<Bake> get() = emptyList()
    /** Ribbons and points [step] fills each frame (drawn behind and in front of the body), and the body's box; null: none. */
    val geometry: AvatarGeometry? get() = null
    /** It draws a 3D mesh: the surface needs a depth buffer. */
    val needsDepth: Boolean get() = false
    /** The credit shown with it (a model under CC BY / BY-NC), or null. */
    val credit: String? get() = null
    /** A rigged model the GPU skins ([AvatarGeometry.skin] each frame), or null. */
    val model: GodModel? get() = null
    /**
     * Compile-time switches of its model shader (`skin_*.glsl`): REVEAL (painted in behind a seam:
     * it discards, so the Mali loses early depth rejection; only for a god that needs it), UNLIT
     * (its texture is its light) or lit, CULL (a closed body: back faces culled).
     */
    val defines: List<String> get() = emptyList()
    fun step(p: EntityMotion.Pose, g: Gaze, t: Double, dt: Double, out: FloatArray)

    companion object {
        /** [packs]: a model pack by name (files the app downloaded), null when not there. */
        fun of(a: EntityAvatar, packs: (String) -> ByteArray? = { null }): AvatarLook? = when (a) {
            EntityAvatar.RED_EYE -> WatcherLook()
            // the firefly squid; without its pack, Mercury (never the old procedural jellyfish: owner 2026-11-07)
            EntityAvatar.ABYSS -> packs(a.pack!!)?.let { b -> runCatching { FireflyLook(ModelPack(b)) }.getOrNull() }
            EntityAvatar.MERCURY -> null
            // a model god without its pack (not downloaded yet): Mercury meanwhile
            EntityAvatar.ETERNAL -> packs(a.pack!!)?.let { b -> runCatching { EternalLook(GodModel(b)) }.getOrNull() }
            EntityAvatar.VISITOR -> packs(a.pack!!)?.let { b -> runCatching { VisitorLook(GodModel(b)) }.getOrNull() }
        }

        fun lin(a: Double, b: Double, x: Double) = ((x - a) / (b - a)).coerceIn(0.0, 1.0)
        fun smooth(a: Double, b: Double, x: Double) = lin(a, b, x).let { it * it * (3 - 2 * it) }
        fun ease(v: Double, to: Double, dt: Double, tau: Double) = v + (to - v) * (1 - exp(-dt / tau))
    }
}

/** A texture baked once: [shader] (assets/entity/<shader>.glsl) drawn into [w] x [h], bound as [uniform]. */
data class Bake(val shader: String, val w: Int, val h: Int, val uniform: String)

/** A damped spring (mechanical parts: overshoot, then settle). */
class Spring(private val omega: Double, private val zeta: Double) {
    var x = 0.0
    var v = 0.0
    fun step(target: Double, dt: Double): Double {
        // a few sub-steps: stable at any frame rate
        val n = max(1, (dt / 0.004).toInt()); val h = dt / n
        repeat(n) { v += (omega * omega * (target - x) - 2 * zeta * omega * v) * h; x += v * h }
        return x
    }
    fun reset() { x = 0.0; v = 0.0 }
}

/**
 * The Watcher (Red Eye): its ritual. Summon (3.2 s): the rim light finds its edge, the key comes
 * up, the glyphs ignite one by one round the ring, the iris opens with a mechanical overshoot, then
 * the core wakes and the camera has crept in. Dismiss (2.2 s): the core dies, the iris shuts, the
 * glyphs go out, the light goes, the rim last. Awake: the core is its voice; its pupil widens when
 * it hears, narrows when it thinks; the glyph ring steps a glyph at a time, quickly while it
 * thinks; the iris trembles a fraction while it thinks. When it speaks ([Delivery]) it bears down
 * on the room: the camera pushes in on it, the iris opens wide with its voice and snaps on each
 * stress, the core flares, its speech runs round the glyphs and blazes on each stress, the light on
 * the housing rises. No orbits in the eye (owner 2026-11-06).
 */
class WatcherLook : AvatarLook {
    override val avatar = EntityAvatar.RED_EYE
    override val shader = "watcher"
    override val names = listOf("uFade", "uVeil", "uZoom", "uT", "uLight", "uRim", "uGazeX", "uGazeY", "uGlyphs", "uOpen",
        "uCore", "uLevel", "uPupil", "uRing", "uThink", "uTool", "uWave", "uSpeak")
    override val radius = 296f
    override val centreY = 318f
    override val summonS = 3.2
    override val dismissS = 2.2
    override val bakes = listOf(Bake("watcher_atlas", 2048, 64, "uAtlas"))

    private val iris = Spring(11.0, 0.5)
    // the glyph ring turns in detents: a step of one glyph, a settle (a mechanism, not a spin)
    private val ringSpring = Spring(14.0, 0.55)
    private var ringTarget = 0.0
    private var nextDetent = 0.0
    private var core = 0.0
    private var pupil = 1.0
    private var wave = 0.0
    private var speak = 0.0
    private var level = 0.0
    private val delivery = Delivery()

    override fun step(p: EntityMotion.Pose, g: Gaze, t: Double, dt: Double, out: FloatArray) {
        val s = p.state
        delivery.step(p, dt)
        val d = delivery
        var rim = 1.0; var light = 1.0; var glyphs = 1.0; var coreTo = 1.0; var openTo = OPEN
        var zoom = 1.0
        when (s) {
            EntityState.HIDDEN -> { rim = 0.0; light = 0.0; glyphs = 0.0; coreTo = 0.0; openTo = 0.0; iris.reset(); core = 0.0 }
            EntityState.SUMMON -> {
                val u = p.age / summonS
                // the veil is down first; then the rim light finds the edge, then the key comes up
                rim = AvatarLook.smooth(0.12, 0.32, u); light = AvatarLook.smooth(0.24, 0.55, u)
                glyphs = AvatarLook.lin(0.26, 0.66, u)
                openTo = if (u > 0.55) OPEN else 0.0
                coreTo = AvatarLook.smooth(0.7, 0.95, u)
                zoom = 0.955 + 0.045 * AvatarLook.smooth(0.0, 1.0, u)
            }
            EntityState.DISMISS -> {
                val u = p.age / dismissS
                coreTo = 0.0
                openTo = if (u > 0.1) 0.0 else OPEN
                glyphs = 1 - AvatarLook.lin(0.22, 0.55, u)
                light = 1 - AvatarLook.smooth(0.4, 0.75, u)
                rim = 1 - AvatarLook.smooth(0.55, 0.9, u)
                zoom = 1 - 0.015 * u
            }
            else -> {}
        }
        val trembling = if (s == EntityState.THINK) p.think * 0.012 * sin(t * 37.0) * sin(t * 5.3) else 0.0
        // it speaks: the aperture opens with its voice and snaps wider on each stress; the camera
        // pushes in on it; the light on the housing rises
        if (s == EntityState.SPEAK) openTo += 0.1 * d.energy + 0.07 * d.accent
        zoom *= 1 + 0.03 * d.rise + 0.012 * d.swell
        light *= 1 + 0.25 * d.rise + 0.15 * d.accent
        rim *= 1 + 0.5 * d.accent
        val open = iris.step(openTo, dt) + trembling
        // the core: wakes in a breath, dies faster
        core = if (s == EntityState.SUMMON) coreTo else AvatarLook.ease(core, coreTo, dt, if (coreTo > core) 0.25 else 0.22)
        val pupilTo = when {
            s == EntityState.LISTEN && p.heard > 0.05 -> 1.25
            s == EntityState.SPEAK -> 1.1 + 0.25 * d.energy
            s == EntityState.THINK -> 0.8
            else -> 1.0
        }
        pupil = AvatarLook.ease(pupil, pupilTo, dt, 0.35)
        if (t >= nextDetent) {
            ringTarget += DETENT
            nextDetent = t + if (s == EntityState.THINK) DETENT_THINK_S else DETENT_IDLE_S
        }
        val ring = ringSpring.step(ringTarget, dt) % (2 * Math.PI)
        speak = AvatarLook.ease(speak, if (s == EntityState.SPEAK) 0.45 + 0.55 * d.energy + 0.6 * d.accent else 0.0, dt, 0.16)
        wave = (wave + dt * (2.2 + 4.0 * d.energy + 6.0 * d.accent)) % (2 * Math.PI)
        // its voice: the core's level, with a slow breath of its own underneath
        val breath = 0.5 + 0.5 * sin(t * 2 * Math.PI / 7.5)
        level = AvatarLook.ease(level, min(1.0, 0.15 + 0.08 * breath + 0.75 * p.breath + 0.35 * p.pulse + 0.3 * d.accent), dt, 0.05)
        var i = 0
        fun put(v: Double) { out[i++] = v.toFloat() }
        // a deeper dark than the stage's own (owner 2026-11-06: text behind must not be readable)
        put(p.presence.toDouble()); put(min(1.0, p.veil * VEIL / EntityMotion.VEIL)); put(zoom); put(t % 3600)
        put(light); put(rim); put(g.x); put(g.y); put(glyphs); put(max(0.0, open))
        put(core); put(level); put(pupil); put(ring); put(p.think); put(p.tool); put(wave); put(speak)
    }

    companion object {
        const val OPEN = 0.82
        const val VEIL = 0.97
        const val DETENT = 2 * Math.PI / 44
        const val DETENT_IDLE_S = 3.5
        const val DETENT_THINK_S = 0.32
    }
}
