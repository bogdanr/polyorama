package io.github.bogdanr.polyorama.core.api

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiPolicyTest {
    // --- PowerPolicy -----------------------------------------------------------------------

    @Test fun standbyRefusedOnlyWhenUnsafeForEveryone() {
        val p = PowerPolicy()
        val d = p.standby(0, interactive = true, problem = "device admin not active: adb shell dpm set-active-admin x", awakeForMs = 600_000, exempt = true)
        assertFalse(d.ok); assertFalse(d.run)
        assertTrue(d.reason.contains("dpm set-active-admin"), "the refusal names the fix")
        // Already asleep: harmless no-op whatever the problem.
        assertTrue(p.standby(0, false, "no admin", 0, false).ok)
        assertTrue(p.standby(0, true, null, 600_000, exempt = true).run)
    }

    @Test fun standbyMinimumOnTimeForExternalCallers() {
        val p = PowerPolicy(minOnMs = 120_000)
        assertFalse(p.standby(0, true, null, 30_000, exempt = false).ok)
        assertTrue(p.standby(0, true, null, 30_000, exempt = true).run) // remote key via a peer
        assertTrue(p.standby(0, true, null, 120_000, exempt = false).run)
        assertTrue(p.standby(0, true, null, -1, exempt = false).run) // wake time unknown
    }

    @Test fun chatteringPirCannotCycleTheLamp() {
        val p = PowerPolicy(minWakeGapMs = 60_000)
        assertTrue(p.wake(0, interactive = false, exempt = false).run)
        assertTrue(p.wake(5_000, interactive = true, exempt = false).ok) // awake: no-op
        assertFalse(p.wake(30_000, interactive = false, exempt = false).ok)
        assertTrue(p.wake(30_000, interactive = false, exempt = true).run)
        assertTrue(p.wake(91_000, interactive = false, exempt = false).run)
    }

    // --- Credentials -----------------------------------------------------------------------

    @Test fun tokensAreHashedVerifiedAndRevocable() {
        val c = Credentials(Random(1))
        val (secret, t) = c.issue("Home Assistant", 42)
        assertTrue(secret.startsWith("pol_"))
        assertFalse(c.toText().contains(secret))
        assertEquals(t, c.verify(secret))
        assertNull(c.verify(secret + "x"))
        val copy = Credentials().apply { load(c.toText()) }
        assertEquals(t, copy.verify(secret))
        assertTrue(copy.revoke(t.id))
        assertNull(copy.verify(secret))
    }

    @Test fun pinRules() {
        val c = Credentials(Random(2))
        assertFalse(c.pinSet)
        assertFalse(c.checkPin("1234"))
        assertFalse(c.setPin("12"))
        assertFalse(c.setPin("12ab"))
        assertTrue(c.setPin("2468"))
        assertTrue(c.checkPin("2468"))
        assertFalse(c.checkPin("2469"))
        assertFalse(c.toText().contains("2468"))
        val copy = Credentials().apply { load(c.toText()) }
        assertTrue(copy.checkPin("2468"))
        assertTrue(copy.setPin(null))
        assertFalse(copy.pinSet)
    }

    @Test fun namesCannotBreakTheFile() {
        val c = Credentials(Random(3))
        val (s, _) = c.issue("evil:\nname", 0)
        val copy = Credentials().apply { load(c.toText()) }
        assertNotNull(copy.verify(s))
        assertEquals("evilname", copy.list().single().name)
    }

    // --- Pairing / FailLimiter -------------------------------------------------------------

    @Test fun pairingCodeIsSingleUseAndExpires() {
        val p = Pairing(Random(4), ttlMs = 60_000, maxAttempts = 3)
        assertEquals(Pairing.Check.NONE, p.check(0, "000000"))
        val code = p.start(0)
        assertEquals(6, code.length)
        assertEquals(Pairing.Check.OK, p.check(1_000, code))
        assertEquals(Pairing.Check.NONE, p.check(1_000, code))
        val c2 = p.start(10_000)
        assertEquals(Pairing.Check.EXPIRED, p.check(71_000, c2))
    }

    @Test fun pairingLocksAfterWrongTries() {
        val p = Pairing(Random(5), maxAttempts = 3)
        val code = p.start(0)
        val wrong = if (code == "111111") "222222" else "111111"
        assertEquals(Pairing.Check.WRONG, p.check(0, wrong))
        assertEquals(Pairing.Check.WRONG, p.check(0, wrong))
        assertEquals(Pairing.Check.LOCKED, p.check(0, wrong))
        assertEquals(Pairing.Check.NONE, p.check(0, code)) // burnt
    }

    @Test fun pinFailuresLockForAWhile() {
        val l = FailLimiter(maxFails = 3, lockMs = 60_000)
        repeat(3) { l.record(0, success = false) }
        assertTrue(l.locked(1))
        assertFalse(l.locked(60_001))
        l.record(60_001, false); l.record(60_002, true); l.record(60_003, false); l.record(60_004, false)
        assertFalse(l.locked(60_005))
    }
}
