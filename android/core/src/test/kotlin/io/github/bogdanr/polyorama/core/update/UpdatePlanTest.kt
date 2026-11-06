package io.github.bogdanr.polyorama.core.update

import io.github.bogdanr.polyorama.core.update.UpdatePlan.Decision
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UpdatePlanTest {
    private val sha = "a".repeat(64)
    private fun rel(code: Int, published: String, hold: Boolean = false, probe: Boolean = true, minSdk: Int = 30) = """
        {"versionCode": $code, "versionName": "2026.11.06-g69f521ff", "published": "$published", "hold": $hold, "min_sdk": $minSdk,
         "apps": {"agent": {"path": "updates/beta/$code/agent.apk", "size": 4000000, "sha256": "$sha"}
                  ${if (probe) """, "probe": {"path": "updates/beta/$code/probe.apk", "size": 900000, "sha256": "$sha"}""" else ""}},
         "notes": {"en": ["Archaeology"], "ro": ["Arheologie"]}}"""

    private fun manifest(beta: String? = null, prod: String? = null) = UpdateManifest.parse(
        """{"format": "polyorama.updates", "version": 1, "channels": {${listOfNotNull(beta?.let { "\"beta\": $it" }, prod?.let { "\"prod\": $it" }).joinToString(",")}}}""")

    private val pub = "2026-11-06T12:00:00Z"
    private val t0 = Instant.parse(pub).toEpochMilli()
    private val unit = UpdatePlan.Unit("p4", 34, mapOf("agent" to 700, "probe" to 700), rooted = true, idle = true)
    private val later = t0 + UpdatePlan.DAY_MS + UpdatePlan.SPREAD_MS

    @Test fun parse() {
        val m = manifest(beta = rel(738, pub))
        val r = m.channels.getValue("beta")
        assertEquals(738, r.versionCode)
        assertEquals(t0, r.publishedMs)
        assertEquals(setOf("agent", "probe"), r.apps.keys)
        assertEquals(listOf("Arheologie"), r.notes("ro"))
        assertEquals(listOf("Archaeology"), r.notes("de"))
    }

    /** The manifest publish_update.py really wrote (updates-test, 2026-11-06): writer and reader agree. */
    @Test fun publisherOutput() {
        val text = javaClass.getResourceAsStream("/update/latest-sample.json")!!.readBytes().toString(Charsets.UTF_8)
        val m = UpdateManifest.parse(text)
        assertEquals(setOf("beta", "prod"), m.channels.keys)
        val prod = m.channels.getValue("prod")
        assertEquals(739, prod.versionCode)
        assertTrue(prod.apps.getValue("agent").path.startsWith("updates-test/prod/2026-11/739/"))
        assertEquals(setOf("agent", "probe"), prod.apps.keys)
        assertTrue(prod.notes("ro").isNotEmpty())
    }

    @Test fun badInput() {
        assertFailsWith<IllegalArgumentException> { UpdateManifest.parse("""{"format": "x", "version": 1}""") }
        assertFailsWith<IllegalArgumentException> { UpdateManifest.parse("""{"format": "polyorama.updates", "version": 9}""") }
        // A channel with a bad path / date / no agent is dropped, the rest stays.
        val bad = rel(5, pub).replace("updates/beta/5/agent.apk", "../etc/agent.apk")
        val m = manifest(beta = bad, prod = rel(6, "yesterday"))
        assertTrue(m.channels.isEmpty())
        assertEquals(setOf("beta"), manifest(beta = rel(7, pub), prod = rel(8, pub, probe = true).replace("\"sha256\": \"$sha\"}", "\"sha256\": \"xyz\"}")).channels.keys)
    }

    @Test fun waitsForAgeThenInstallsProbeFirst() {
        val m = manifest(beta = rel(738, pub))
        assertIs<Decision.Wait>(UpdatePlan.decide(m, UpdateChannel.BETA, unit, t0 + 23 * UpdatePlan.HOUR_MS))
        val go = UpdatePlan.decide(m, UpdateChannel.BETA, unit, later)
        assertIs<Decision.Go>(go)
        assertEquals(listOf("probe", "agent"), go.apps)
        assertEquals(false, go.ask)
    }

    @Test fun prodWaitsSevenDays() {
        val m = manifest(prod = rel(738, pub))
        assertIs<Decision.Wait>(UpdatePlan.decide(m, UpdateChannel.PROD, unit, t0 + 6 * UpdatePlan.DAY_MS))
        assertIs<Decision.Go>(UpdatePlan.decide(m, UpdateChannel.PROD, unit, t0 + 7 * UpdatePlan.DAY_MS + UpdatePlan.SPREAD_MS))
        // The prod unit never takes the beta.
        assertIs<Decision.None>(UpdatePlan.decide(manifest(beta = rel(738, pub)), UpdateChannel.PROD, unit, t0 + 30 * UpdatePlan.DAY_MS))
    }

    @Test fun rootWaitsForIdle() {
        val d = UpdatePlan.decide(manifest(beta = rel(738, pub)), UpdateChannel.BETA, unit.copy(idle = false), later)
        assertIs<Decision.Wait>(d)
        assertEquals(0, d.untilMs)
    }

    @Test fun noRootAsksAndSnoozes() {
        val m = manifest(beta = rel(738, pub))
        val u = unit.copy(rooted = false, idle = false)
        val d = UpdatePlan.decide(m, UpdateChannel.BETA, u, later)
        assertIs<Decision.Go>(d)
        assertTrue(d.ask)
        assertIs<Decision.Wait>(UpdatePlan.decide(m, UpdateChannel.BETA, u.copy(snoozedUntilMs = later + UpdatePlan.SNOOZE_MS), later))
    }

    @Test fun nothingToDo() {
        val m = manifest(beta = rel(738, pub))
        assertIs<Decision.None>(UpdatePlan.decide(m, UpdateChannel.OFF, unit, later))
        assertIs<Decision.None>(UpdatePlan.decide(m, UpdateChannel.BETA, unit.copy(installed = mapOf("agent" to 738)), later))
        assertIs<Decision.None>(UpdatePlan.decide(manifest(beta = rel(738, pub, hold = true)), UpdateChannel.BETA, unit, later))
        assertIs<Decision.None>(UpdatePlan.decide(manifest(beta = rel(738, pub, minSdk = 35)), UpdateChannel.BETA, unit, later))
        assertIs<Decision.None>(UpdatePlan.decide(m, UpdateChannel.BETA, unit.copy(fromPlay = true), later))
        assertIs<Decision.None>(UpdatePlan.decide(null, UpdateChannel.BETA, unit, later))
        assertIs<Decision.None>(UpdatePlan.decide(m, UpdateChannel.BETA, unit.copy(debugBuild = true), later))
        assertIs<Decision.Go>(UpdatePlan.decide(m, UpdateChannel.BETA, unit.copy(debugBuild = true, channelSetByHand = true), later))
    }

    @Test fun onlyInstalledAppsAreUpdated() {
        val d = UpdatePlan.decide(manifest(beta = rel(738, pub)), UpdateChannel.BETA, unit.copy(installed = mapOf("agent" to 700)), later)
        assertIs<Decision.Go>(d)
        assertEquals(listOf("agent"), d.apps)
    }

    @Test fun spreadAndOverride() {
        val offs = listOf("p1", "p2", "p3", "p4", "a1b2c3").map { UpdatePlan.offsetMs(it) }
        assertTrue(offs.all { it in 0 until UpdatePlan.SPREAD_MS })
        assertTrue(offs.toSet().size > 1)
        assertEquals(UpdatePlan.offsetMs("p4"), UpdatePlan.offsetMs("p4"))
        val m = manifest(beta = rel(738, pub))
        assertIs<Decision.Go>(UpdatePlan.decide(m, UpdateChannel.BETA, unit.copy(waitOverrideMs = 0), t0))
    }

    @Test fun channelIds() {
        assertEquals(UpdateChannel.PROD, UpdateChannel.of(null))
        assertEquals(UpdateChannel.BETA, UpdateChannel.of("beta"))
        assertEquals(UpdateChannel.PROD, UpdateChannel.of("junk"))
    }
}
