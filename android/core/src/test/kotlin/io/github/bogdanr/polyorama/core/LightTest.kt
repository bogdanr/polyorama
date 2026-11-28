package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.light.LightState
import io.github.bogdanr.polyorama.core.light.MaskFit
import io.github.bogdanr.polyorama.core.light.Masks
import io.github.bogdanr.polyorama.core.light.ShapeLint
import io.github.bogdanr.polyorama.core.light.Transition
import io.github.bogdanr.polyorama.core.scene.Scenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LightStateTest {
    @Test
    fun wireRoundTripsThroughTheCluster() {
        val l = LightState(
            on = true, brightness = 123, rgb = 0x3366FF, colorTempK = 0,
            mask = "aurora", fadeMs = 2500, transition = Transition.SWEEP, content = "moon",
        )
        assertEquals(l, LightState.parse(l.wire()))
    }

    @Test
    fun retiredPlanetsContentBecomesTheMoon() {
        val old = LightState(on = true, content = "planets")
        assertEquals("moon", LightState.parse(old.wire())!!.content)
        assertEquals("moon", Scenes.byId("planets")!!.id)
    }

    @Test
    fun emptyContentAndMaskUseDashOnTheWire() {
        val l = LightState(on = false, content = "", mask = Masks.DEFAULT)
        assertTrue(l.wire().contains("-")) // both mask default and content are "-" placeholders
        assertEquals("", LightState.parse(l.wire())!!.content)
    }

    @Test
    fun parseRejectsGarbage() {
        assertNull(LightState.parse(""))
        assertNull(LightState.parse("1:2:3"))
    }

    @Test
    fun normalizedClampsToTheRendererRanges() {
        val l = LightState(brightness = 999, fadeMs = 99999, mask = "nope", colorTempK = 9000)
        val n = l.normalized()
        assertEquals(255, n.brightness)
        assertEquals(Transition.MAX_FADE_MS, n.fadeMs)
        assertEquals(Masks.DEFAULT, n.mask)
        assertEquals(6500, n.colorTempK)
    }

    @Test
    fun colorUsesRgbUnlessAWhitePointIsSet() {
        assertEquals(0x112233, LightState(rgb = 0x112233, colorTempK = 0).color())
        val warm = LightState(colorTempK = 2200).color()
        val cool = LightState(colorTempK = 6500).color()
        // Warm is red-heavy; raising the white point adds blue.
        assertTrue(((warm shr 16) and 0xFF) > (warm and 0xFF))
        assertTrue((cool and 0xFF) > (warm and 0xFF))
    }

    @Test
    fun theDefaultLampIsTheMostLight() {
        val d = LightState()
        assertEquals(255, d.brightness)
        assertEquals(0xFFFFFF, d.color())
        assertEquals("flood", d.mask)
    }

    @Test
    fun theOldDefaultLampBecomesTheNewOne() {
        // An older peer's (or the stored) amber glow at 200 that nobody changed.
        val old = "1:200:${LightState.OLD_RGB}:0:glow:800:SWEEP:-"
        val l = LightState.parse(old)!!
        assertEquals(LightState(on = true, fadeMs = 800, transition = Transition.SWEEP), l)
    }

    @Test
    fun aChosenLampKeepsItsColourAndOnlyLosesTheGlow() {
        val l = LightState.parse("1:120:${0x3366FF}:0:glow:1200:FADE:-")!!
        assertEquals(120, l.brightness)
        assertEquals(0x3366FF, l.rgb)
        assertEquals("flood", l.mask)
        assertEquals("flood", LightState(mask = "glow").normalized().mask)
        // An amber chosen at another brightness is a choice too.
        assertEquals(LightState.OLD_RGB, LightState.parse("1:90:${LightState.OLD_RGB}:0:glow:1200:FADE:-")!!.rgb)
    }

    @Test
    fun driveIsInLightNotPixels() {
        assertEquals(0f, LightState.drive(0f))
        assertEquals(1f, LightState.drive(1f))
        assertEquals(1f, LightState.drive(2f)) // clamped
        // Half the light needs ~73% of the pixel level (gamma 2.2).
        assertEquals(0.73f, LightState.drive(0.5f), 0.01f)
    }

    @Test
    fun levelMapsBrightnessToZeroOne() {
        assertEquals(0f, LightState.level(0))
        assertEquals(1f, LightState.level(255))
        assertEquals(1f, LightState.level(999)) // clamped
    }
}

class TransitionTest {
    @Test
    fun clampKeepsFadeInTheUiRange() {
        assertEquals(0, Transition.clamp(-5))
        assertEquals(0, Transition.clamp(0))
        assertEquals(Transition.MAX_FADE_MS, Transition.clamp(60_000))
    }

    @Test
    fun byNameIsCaseInsensitive() {
        assertEquals(Transition.FADE, Transition.byName("fade"))
        assertEquals(Transition.SWEEP, Transition.byName("SWEEP"))
        assertNull(Transition.byName("zoom"))
        // Wave is retired (owner 2026-11-28): what still sends it gets the sweep.
        assertEquals(Transition.SWEEP, Transition.byName("wave"))
        assertEquals(listOf(Transition.FADE, Transition.SWEEP), Transition.values().toList())
    }
}

class MaskFitTest {
    @Test
    fun aWideImageIsPillarboxedAndNeverUpscaled() {
        val f = MaskFit.fit(2560, 720) // 2x wider than the panel
        assertEquals(1280, f.w)
        assertEquals(360, f.h)
        assertEquals(0, f.x)
        assertEquals(180, f.y) // centred vertically, black above and below
    }

    @Test
    fun aTallImageIsLetterboxed() {
        val f = MaskFit.fit(720, 2560)
        assertEquals(203, f.w)
        assertEquals(720, f.h)
        assertEquals((1280 - 203) / 2, f.x)
        assertEquals(0, f.y)
    }

    @Test
    fun aSmallImageIsCentredAtItsOwnSize() {
        val f = MaskFit.fit(320, 180)
        assertEquals(320, f.w)
        assertEquals(180, f.h)
        assertEquals((1280 - 320) / 2, f.x)
        assertEquals((720 - 180) / 2, f.y)
    }

    @Test
    fun sampleSizeHalvesUntilUnderTheCap() {
        assertEquals(1, MaskFit.sampleSize(1280, 720))
        assertEquals(2, MaskFit.sampleSize(4096, 2160))
        assertEquals(4, MaskFit.sampleSize(8192, 4320))
    }
}

class MasksTest {
    @Test
    fun byIdAndStepWrapAround() {
        assertEquals(Masks.FLOOD, Masks.byId("flood"))
        assertNull(Masks.byId("nope"))
        assertEquals(Masks.FLOOD, Masks.step(Masks.all.last().id, 1)) // wraps past the end
        assertEquals(Masks.all.last(), Masks.step("flood", -1))
    }

    /** The room light is the whole picture (owner 2026-11-28): the old pool of light is gone. */
    @Test
    fun theRetiredGlowIsTheFlood() {
        assertEquals("flood", Masks.DEFAULT)
        assertEquals(Masks.FLOOD, Masks.all.first())
        assertTrue(Masks.all.none { it.id == "glow" })
        assertEquals(Masks.FLOOD, Masks.byId("glow"))
        assertEquals("flood", Masks.canonical("glow"))
        assertEquals("wash", Masks.canonical("wash"))
        assertEquals(Masks.all[1], Masks.step("glow", 1))
    }

    /** The shapes the owner found ugly (2026-11-28) are gone; what still asks for them gets the flood. */
    @Test
    fun theUglyShapesAreRetired() {
        for (id in listOf("beam", "honeycomb", "laser", "caustics", "candle")) {
            assertTrue(Masks.all.none { it.id == id }, id)
            assertEquals(Masks.FLOOD, Masks.byId(id), id)
            assertEquals("flood", LightState(mask = id).normalized().mask, id)
        }
    }

    @Test
    fun imageMasksCarryAnAsset() {
        assertTrue(Masks.all.all { it.kind == io.github.bogdanr.polyorama.core.light.MaskDef.Kind.PROCEDURAL || it.asset.isNotEmpty() })
    }

    @Test
    fun idsAreUniqueAndShapesAnimate() {
        assertEquals(Masks.all.size, Masks.all.map { it.id }.toSet().size)
        assertTrue(Masks.SHAPES.all { it.animated && it.fps in 1..30 && it.asset == "shapes/${it.id}.glsl" })
        assertFalse(Masks.FLOOD.animated)
    }
}

class ShapeLintTest {
    private val ok = "vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { return vec3(uv.x); }"

    @Test
    fun aMinimalShapePasses() = assertEquals(emptyList<String>(), ShapeLint.check(ok))

    @Test
    fun everyShippedShapeFollowsTheContract() {
        val dir = java.io.File("../agent/src/main/assets/shapes")
        assertTrue(dir.isDirectory, "run from android/core")
        for (def in Masks.SHAPES) {
            val f = java.io.File(dir, "${def.id}.glsl")
            assertTrue(f.isFile, "missing ${f.path}")
            assertEquals(emptyList<String>(), ShapeLint.check(f.readText()), def.id)
        }
        assertEquals(Masks.SHAPES.map { "${it.id}.glsl" }.toSet(), dir.list()!!.toSet())
    }

    @Test
    fun refusesTheDangerousBits() {
        fun bad(src: String) = assertTrue(ShapeLint.check(src).isNotEmpty(), src)
        bad("float f() { return 1.0; }") // no entry point
        bad("$ok\n$ok") // two
        bad("#define X 1\n$ok")
        bad("uniform float u_x;\n$ok")
        bad("vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { float a = 0.0; while (a < 1.0) a += 0.1; return vec3(a); }")
        bad("vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { float a = 0.0; for (int i = 0; i < 1000; i++) a += 0.1; return vec3(a); }")
        bad("vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { float a = 0.0; for (float i = 0.0; i < 9.0; i += 1.0) a += 0.1; return vec3(a); }")
        bad("vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { float a = 0.0; for (int i = 0; i < 9; i++) { i = 0; } return vec3(a); }".replace("i++", "j++"))
        bad("vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { float a = 0.0;" +
            " for (int i = 0; i < 32; i++) { for (int j = 0; j < 32; j++) { a += 0.1; } } return vec3(a); }")
        bad("vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { discard; return vec3(0.0); }")
        bad("vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { return vec3(1.0); ") // unbalanced
        bad(ok + "// \u00e9") // non-ASCII
        bad(ok + "\n" + "//".padEnd(ShapeLint.MAX_BYTES, 'x'))
    }

    @Test
    fun commentsDontCount() {
        assertEquals(emptyList<String>(), ShapeLint.check("// while uniform #define\n/* discard\n main */\n$ok"))
        assertEquals(emptyList<String>(), ShapeLint.check(
            "vec3 shape(vec2 uv, vec2 p, vec2 w, float t) { float a = 0.0;" +
                " for (int j = -1; j <= 1; j++) { for (int i = -1; i <= 1; i++) { a += 0.1; } } return vec3(a); }"))
    }
}

class SceneLightCapabilityTest {
    @Test
    fun sunAndMoonCanBeALightTheOthersCannot() {
        assertTrue(Scenes.SUN.canBeLight)
        assertTrue(Scenes.MOON.canBeLight)
        assertFalse(Scenes.GHOSTS.canBeLight)
        assertFalse(Scenes.CEMETERY.canBeLight)
        assertEquals(listOf("sun", "moon"), Scenes.all.filter { it.canBeLight }.map { it.id })
    }
}

/** Plan light-fixtures v7, 5.1/5.2: when the lamp fades, and when it must not. */
class LampTimingTest {
    private val nav = io.github.bogdanr.polyorama.core.remote.Nav
    private val base = io.github.bogdanr.polyorama.core.remote.UiState()
    private fun on(content: String = "", b: Int = 200, rgb: Int = 0xFFB54A) =
        LightState(on = true, brightness = b, rgb = rgb, fadeMs = 2000, content = content)

    @Test
    fun switchingOnStartsTheFade() {
        val s = nav.light(base, 0, on(), 10_000)
        assertEquals(10_000L, s.lightT0)
        assertEquals(io.github.bogdanr.polyorama.core.remote.Overlay.LIGHT, s.overlay)
    }

    @Test
    fun colourOrBrightnessOnALitLampKeepsItsTimeline() {
        val s1 = nav.light(base, 0, on("sun"), 10_000)
        val s2 = nav.light(s1, 0, on("sun", b = 90, rgb = 0x3366FF), 50_000)
        assertEquals(10_000L, s2.lightT0) // no flash through black, the Sun keeps turning
    }

    @Test
    fun aNewContentStartsOver() {
        val s1 = nav.light(base, 0, on("sun"), 10_000)
        assertEquals(50_000L, nav.light(s1, 0, on("moon"), 50_000).lightT0)
        // A retired id is the same content as its successor: no restart.
        val m = nav.light(base, 0, on("moon"), 10_000)
        assertEquals(10_000L, nav.light(m, 0, on("planets"), 50_000).lightT0)
    }

    /** Owner 2026-11-28: a click on an entrance plays it on the walls at once. */
    @Test
    fun aNewEntranceOrAReplayPlaysItAgain() {
        val s1 = nav.light(base, 0, on(), 10_000)
        assertEquals(50_000L, nav.light(s1, 0, on().copy(transition = Transition.SWEEP), 50_000).lightT0)
        assertEquals(50_000L, nav.light(s1, 0, on(), 50_000, replay = true).lightT0)
        assertEquals(10_000L, nav.light(s1, 0, on(), 50_000).lightT0)
        // A replay of a lamp that is off does nothing.
        val off = nav.light(base, 0, on().copy(on = false), 10_000, replay = true)
        assertEquals(0L, off.lightT0)
    }

    @Test
    fun switchingOffStartsTheFadeOut() {
        val s1 = nav.light(base, 0, on(), 10_000)
        val off = nav.light(s1, 0, on().copy(on = false), 60_000)
        assertEquals(60_000L, off.lightT0)
        assertEquals(io.github.bogdanr.polyorama.core.remote.Overlay.MENU, off.overlay)
        assertTrue(Transition.fadingOut(false, 2000, off.lightT0, 61_000))
        assertFalse(Transition.fadingOut(false, 2000, off.lightT0, 62_000))
        // Off again while off: nothing to fade.
        assertEquals(0L, nav.light(off, 0, on().copy(on = false), 70_000).lightT0)
    }

    @Test
    fun envelopeRampsBothWaysAndAKeyPressIsInstant() {
        assertEquals(0.0, Transition.envelope(true, 2000, 1, 0.0), 1e-9)
        assertEquals(0.5, Transition.envelope(true, 2000, 1, 1.0), 1e-9)
        assertEquals(1.0, Transition.envelope(true, 2000, 1, 5.0), 1e-9)
        assertEquals(1.0, Transition.envelope(false, 2000, 1, 0.0), 1e-9)
        assertEquals(0.0, Transition.envelope(false, 2000, 1, 2.0), 1e-9)
        assertEquals(1.0, Transition.envelope(true, 0, 1, 0.0), 1e-9)
        assertEquals(0.0, Transition.envelope(false, 2000, 0, 0.0), 1e-9) // lightT0 0: gone at once
        assertFalse(Transition.fadingOut(false, 2000, 0, 5))
    }
}

/** Owner 2026-10-12: the Sun/Moon as a lamp default to their brightest look; "tonight" is an option. */
class LampLookTest {
    private val reg = io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
    private fun defaults(k: String) = reg.byKey(k)?.default

    @Test
    fun brightestByDefault() {
        val sun = Scenes.lampParams(Scenes.SUN, ::defaults)
        assertEquals("visible", Scenes.SUN.option(sun, "style"))
        val moon = Scenes.lampParams(Scenes.MOON, ::defaults)
        assertEquals("full", Scenes.MOON.option(moon, "phase"))
        // Everything else keeps the scene's own defaults.
        assertEquals("fill", Scenes.MOON.option(moon, "size"))
    }

    @Test
    fun everyLampSettingMatchesASceneOption() {
        for (d in reg.all.filter { it.key.startsWith("lamp_") }) {
            val (scene, key) = d.key.removePrefix("lamp_").split('_', limit = 2)
            val def = Scenes.byId(scene)!!
            assertEquals(def.settings[def.index(key)].options.toSet(), d.options.toSet(), d.key)
            assertTrue(def.canBeLight)
        }
    }

    @Test
    fun chosenAndBadValues() {
        val today = Scenes.lampParams(Scenes.MOON) { if (it == "lamp_moon_phase") "today" else null }
        assertEquals("today", Scenes.MOON.option(today, "phase"))
        val junk = Scenes.lampParams(Scenes.SUN) { "nonsense" }
        assertEquals(Scenes.SUN.defaults(), junk)
    }
}
