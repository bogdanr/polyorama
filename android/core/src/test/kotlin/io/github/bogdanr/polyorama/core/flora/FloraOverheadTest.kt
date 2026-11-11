package io.github.bogdanr.polyorama.core.flora

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FloraOverheadTest {
    private fun sprite(id: String, species: String, aspect: Float = 1f, baseY: Float = 0.99f) =
        Sprite(id, species, "far", 1000, (1000 / aspect).toInt(), aspect, 10f, 0.5f, baseY, "$id.webp", "CC-BY")

    private val sprites = listOf(
        sprite("canopy_a", "canopy", 1.09f), sprite("palm_a", "palm", 0.67f), sprite("trunk_a", "trunk", 1.1f),
        sprite("fern_male_a", "fern_male", 2.0f, 0.95f), sprite("alocasia_a", "alocasia"),
    )
    private val w = 1280; private val h = 720

    /** Where the sprite's top ends up after its turn. */
    private fun tip(r: FloraOverhead.Radial): Pair<Float, Float> {
        val up = r.placed.height * r.placed.sprite.baseY
        return (r.placed.cx + sin(r.angle) * up) to (r.placed.baseY - cos(r.angle) * up)
    }

    @Test
    fun canopyRisesFromBeyondTheEdgesAndLeavesTheSkyOpen() {
        val c = FloraOverhead.canopy(sprites, 42L, w, h, FloraMix.JUNGLE.trees)
        assertTrue(c.size >= 4)
        // Only the stand's trees, never the understory.
        assertTrue(c.all { it.placed.sprite.species in FloraMix.JUNGLE.trees })
        for (r in c) {
            val p = r.placed
            // Foot outside the frame...
            assertTrue(p.cx < 0f || p.cx > w || p.baseY < 0f || p.baseY > h, "foot ${p.cx},${p.baseY} inside")
            // ...top towards the middle, but short of it: the sky stays open.
            val (tx, ty) = tip(r)
            val d = hypot(tx - w / 2f, ty - h / 2f)
            assertTrue(d >= h / 2f * FloraOverhead.SKY_MIN * 0.98f, "crown reaches the centre ($d)")
            assertTrue(d < hypot(p.cx - w / 2f, p.baseY - h / 2f), "top not nearer the centre than the foot")
        }
        // The same seed gives the same canopy on every wall that draws it.
        assertEquals(c, FloraOverhead.canopy(sprites, 42L, w, h, FloraMix.JUNGLE.trees))
    }

    @Test
    fun groundIsFernRosettesInsideTheFrame() {
        val g = FloraOverhead.ground(sprites, 7L, w, h, FloraMix.JUNGLE.ground)
        assertTrue(g.isNotEmpty())
        assertTrue(g.all { it.placed.sprite.species == "fern_male" })
        val roots = g.map { it.placed.cx to it.placed.baseY }.distinct()
        assertTrue(roots.size in 1..FloraOverhead.ROSETTES)
        assertTrue(roots.all { (x, y) -> x in 0f..w.toFloat() && y in 0f..h.toFloat() })
        // Fronds of one rosette spread all round its root.
        val first = g.filter { it.placed.cx to it.placed.baseY == roots[0] }
        assertTrue(first.size >= FloraOverhead.FRONDS_MIN)
        val spread = first.map { ((it.angle % (2 * Math.PI.toFloat())) + 2 * Math.PI.toFloat()) % (2 * Math.PI.toFloat()) }.sorted()
        val gaps = spread.zipWithNext { a, b -> b - a } + (spread.first() + 2 * Math.PI.toFloat() - spread.last())
        assertTrue(gaps.max() < Math.PI.toFloat(), "fronds all on one side")
    }

    @Test
    fun angleToPointsTheSpriteUpAtTheTarget() {
        // Straight up on the wall (y down): no turn.
        assertEquals(0f, FloraOverhead.angleTo(100f, 100f, 100f, 0f), 1e-5f)
        // Towards the right: a quarter turn clockwise.
        assertEquals((Math.PI / 2).toFloat(), FloraOverhead.angleTo(0f, 0f, 10f, 0f), 1e-5f)
    }

    @Test
    fun nothingWithoutSpritesOrAFrame() {
        assertTrue(FloraOverhead.canopy(emptyList(), 1L, w, h, FloraMix.JUNGLE.trees).isEmpty())
        assertTrue(FloraOverhead.ground(sprites, 1L, 0, h, FloraMix.JUNGLE.ground).isEmpty())
    }
}
