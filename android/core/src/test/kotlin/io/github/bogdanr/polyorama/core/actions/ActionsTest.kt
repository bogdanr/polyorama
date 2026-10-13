package io.github.bogdanr.polyorama.core.actions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActionsTest {
    private val awake = UnitState(standbyProblem = null, interactive = true, launcherInFront = true)

    @Test fun catalogueHasUniqueIdsAndSceneActions() {
        val ids = Actions.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val ghosts = assertNotNull(Actions.byId("scene.ghosts"))
        assertEquals(Scope.SHARED, ghosts.scope)
        assertEquals(listOf("style", "count", "boldness", "passes", "brightness", "sound"), ghosts.params.map { it.key })
        // Labels follow the launcher's string keys; numeric settings have none.
        assertEquals("set_ghosts_style", ghosts.param("style")!!.label)
        assertEquals(listOf("opt_cute", "opt_scary"), ghosts.param("style")!!.labels)
        assertEquals(List(5) { "" }, ghosts.param("count")!!.labels)
        assertEquals(listOf("display_spotlight", "display_panorama"), Actions.byId("display")!!.params[0].labels)
        // Retired in the settings cleanup v1.
        assertNull(Actions.byId("ambient"))
        assertTrue("ambient" in Actions.RETIRED)
    }

    @Test fun standbyRefusedOnlyWhenUnsafe() {
        val standby = Actions.byId(Actions.STANDBY)!!
        val a = Actions.availability(standby, awake.copy(standbyProblem = "device admin not active: adb shell dpm set-active-admin x"))
        assertEquals(Availability.State.REFUSED, a.state)
        assertTrue(a.reason.contains("dpm set-active-admin"))
        assertTrue(Actions.availability(standby, awake).ok)
        // Wake never depends on the guard (rate limits apply when it runs).
        assertTrue(Actions.availability(Actions.byId(Actions.WAKE)!!, awake.copy(standbyProblem = "no admin", interactive = false)).ok)
    }

    @Test fun effectsNeedTheLauncherOnAnAwakeWall() {
        val sweep = Actions.byId(Actions.SWEEP)!!
        assertTrue(Actions.availability(sweep, awake).ok)
        assertTrue(Actions.availability(sweep, awake.copy(interactive = false)).reason.contains("standby"))
        assertTrue(Actions.availability(sweep, awake.copy(launcherInFront = false)).reason.contains("launcher"))
        assertEquals(Availability.State.COMING, Actions.availability(Actions.byId(Actions.VIDEO)!!, awake).state)
    }

    @Test fun resolveChecksParameters() {
        val (ok, err) = Actions.resolve("display", mapOf("mode" to "spotlight"))
        assertNull(err)
        assertEquals(mapOf("mode" to "spotlight"), ok!!.values)
        // Retired Mirror still parses, as Panorama (old automations and presets).
        assertEquals("panorama", Actions.resolve("display", mapOf("mode" to "mirror")).first!!.values["mode"])
        // Index works like on the scene API.
        assertEquals("spotlight", Actions.resolve("display", mapOf("mode" to "0")).first!!.values["mode"])
        assertNotNull(Actions.resolve("display", emptyMap()).second) // required
        assertNotNull(Actions.resolve("display", mapOf("mode" to "sideways")).second)
        assertNotNull(Actions.resolve("wake", mapOf("level" to "1")).second) // takes none
        assertNull(Actions.resolve("wake", mapOf("token" to "x"), ignore = setOf("token")).second)
        assertNotNull(Actions.resolve("nope", emptyMap()).second)
    }

    @Test fun sceneParametersFallBackToStoredThenDefaults() {
        val r = Actions.resolve("scene.ghosts", mapOf("style" to "scary"), defaults = mapOf("count" to "4", "passes" to "bogus")).first!!
        assertEquals("scary", r.values["style"])
        assertEquals("4", r.values["count"]) // remembered on the unit
        assertEquals("rare", r.values["passes"]) // bad stored value -> scene default
        assertEquals("normal", r.values["brightness"])
    }

    @Test fun revisionChangesWithTheCatalogue() {
        assertEquals(8, Actions.revision.length)
        assertEquals(Actions.revision, Actions.revision)
    }
}

class PresetsTest {
    @Test fun defaultsAreValid() {
        assertNull(Presets.validate(Presets.DEFAULTS.presets))
        assertEquals(listOf("intrare", "liniste"), Presets.DEFAULTS.presets.map { it.id })
    }

    @Test fun slugIsAsciiAndStable() {
        assertEquals("liniste_de_seara", Presets.slug("Liniște de seară"))
        assertEquals("intrare", Presets.slug("  Intrare! "))
        assertEquals("preset", Presets.slug("!!!"))
    }

    @Test fun validationRefusesBadPresets() {
        val ok = Preset("p", "P", listOf(Step(Actions.WAKE)))
        assertNull(Presets.validate(ok))
        assertNotNull(Presets.validate(ok.copy(id = "Bad Id")))
        assertNotNull(Presets.validate(ok.copy(name = " ")))
        assertNotNull(Presets.validate(ok.copy(steps = emptyList())))
        assertNotNull(Presets.validate(ok.copy(steps = listOf(Step("nope")))))
        assertNotNull(Presets.validate(ok.copy(steps = listOf(Step(Actions.VIDEO))))) // coming soon
        assertNotNull(Presets.validate(ok.copy(steps = listOf(Step(Actions.DISPLAY))))) // mode required
        assertNotNull(Presets.validate(ok.copy(steps = listOf(Step(Actions.WAKE, delayMs = -1)))))
        assertNotNull(Presets.validate(ok.copy(steps = listOf(Step(Actions.WAKE, walls = listOf(7))))))
        assertNotNull(Presets.validate(listOf(ok, ok)))
    }

    @Test fun planRunsWallStepsEverywhereAndSharedOnlyOnTheLead() {
        val p = Preset("x", "X", listOf(
            Step(Actions.WAKE),
            Step("scene.ghosts", delayMs = 3000),
            Step(Actions.FLASH, walls = listOf(0, 2), delayMs = 1000),
            Step(Actions.IDLE, mapOf("mode" to "clock"), walls = listOf(1), delayMs = 1000),
        ))
        val lead = Presets.plan(p, wall = 1, startMs = 10_000, lead = true)
        assertEquals(listOf(Actions.WAKE, Actions.IDLE, "scene.ghosts"), lead.map { it.step.action })
        assertEquals(listOf(10_000L, 11_000L, 13_000L), lead.map { it.atMs })
        val other = Presets.plan(p, wall = 2, startMs = 10_000, lead = false)
        assertEquals(listOf(Actions.WAKE, Actions.FLASH), other.map { it.step.action })
    }

    @Test fun codecRoundTripsAndRejectsGarbage() {
        val b = PresetBook(7, "0123456789abcdef", listOf(
            Preset("seara", "Seară & liniște", listOf(
                Step(Actions.IDLE, mapOf("mode" to "black"), listOf(0, 2), 1500),
                Step(Actions.STANDBY, delayMs = 60_000),
            )),
        ) + Presets.DEFAULTS.presets)
        assertEquals(b, Presets.decode(Presets.encode(b)))
        assertEquals(Presets.DEFAULTS, Presets.decode(Presets.encode(Presets.DEFAULTS)))
        assertNull(Presets.decode("garbage"))
        assertNull(Presets.decode("book 1 -\nstep wake 0 - -\n")) // step before any preset
        assertNull(Presets.decode("book 1 -\npreset p P\nstep nope 0 - -\n")) // invalid action
    }

    /** A book written before the ambient action was retired still loads, without those steps. */
    @Test fun retiredStepsAreDroppedOnRead() {
        val old = PresetBook(3, "0123456789abcdef", listOf(
            Preset("intrare", "Intrare", listOf(Step(Actions.WAKE), Step("ambient", mapOf("level" to "normal")), Step(Actions.SWEEP, delayMs = 4000))),
            Preset("doar", "Doar ambient", listOf(Step("ambient", mapOf("level" to "low")))),
        ))
        val b = assertNotNull(Presets.decode(Presets.encode(old)))
        assertEquals(listOf("intrare"), b.presets.map { it.id })
        assertEquals(listOf(Actions.WAKE, Actions.SWEEP), b.presets[0].steps.map { it.action })
    }

    @Test fun lastWriterWins() {
        val a = Presets.DEFAULTS.edit("aaaa", emptyList())
        val b = Presets.DEFAULTS.edit("bbbb", emptyList())
        assertTrue(b.newerThan(a))
        assertFalse(a.newerThan(b))
        assertTrue(a.edit("aaaa", Presets.DEFAULTS.presets).newerThan(b))
    }

    @Test fun clusterIdConvergesOnTheSmallest() {
        val a = "0123456789abcdef"
        val b = "fedcba9876543210"
        assertEquals(a, ClusterId.merge(b, a))
        assertEquals(a, ClusterId.merge(a, b))
        assertEquals(a, ClusterId.merge(a, "not-an-id"))
        assertEquals(a, ClusterId.merge("", a))
        assertEquals(a, ClusterId.merge(a, null))
    }
}
