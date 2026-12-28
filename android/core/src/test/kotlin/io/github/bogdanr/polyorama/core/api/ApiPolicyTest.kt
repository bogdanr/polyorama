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
        val d = p.standby(0, interactive = true, problem = "device admin not active: adb shell dpm set-active-admin x", exempt = true)
        assertFalse(d.ok); assertFalse(d.run)
        assertTrue(d.reason.contains("dpm set-active-admin"), "the refusal names the fix")
        // Already asleep: harmless no-op whatever the problem.
        assertTrue(p.standby(0, false, "no admin", false).ok)
        assertTrue(p.standby(0, true, null, exempt = true).run)
    }

    @Test fun noMinimumOnTime() {
        // Owner 2026-12-12: an off right after a wake is fine (it was refused for 30 s).
        val p = PowerPolicy()
        assertTrue(p.wake(0, interactive = false, exempt = false).run)
        assertTrue(p.standby(1_000, true, null, exempt = false).run)
        assertTrue(p.wake(2_000, interactive = false, exempt = false).run)
    }

    @Test fun loopingAutomationCannotCycleTheLamp() {
        val p = PowerPolicy() // 6 switches in 2 min
        for (i in 0 until 6) assertTrue(p.standby(i * 1_000L, true, null, exempt = false).run, "switch $i")
        val r = p.wake(6_000, interactive = false, exempt = false)
        assertFalse(r.ok); assertTrue(r.reason.contains("loop"))
        assertTrue(p.wake(6_000, interactive = true, exempt = false).ok) // awake: no-op
        assertTrue(p.wake(6_000, interactive = false, exempt = true).run) // a key through a peer
        assertTrue(p.wake(120_000, interactive = false, exempt = false).run) // the first switch aged out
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

    // --- Token scopes (phone-remote plan v2, S1.6) ------------------------------------------

    @Test fun aPhoneTokenKeepsItsScopeThroughBothFormats() {
        val c = Credentials(Random(5))
        val (phone, pt) = c.issue("Pixel", 7, Credentials.SCOPE_REMOTE)
        val (ha, ht) = c.issue("Home Assistant", 8)
        assertEquals(Credentials.SCOPE_REMOTE, pt.scope)
        assertEquals(Credentials.SCOPE_FULL, ht.scope)
        // The text file and the cluster document both round-trip the scope.
        val fromText = Credentials().apply { load(c.toText()) }
        assertEquals(Credentials.SCOPE_REMOTE, fromText.verify(phone)!!.scope)
        assertEquals(Credentials.SCOPE_FULL, fromText.verify(ha)!!.scope)
        val fromDoc = Credentials().apply { loadEntries(null, c.toEntries().mapNotNull { (k, v) -> v?.let { k.removePrefix("auth.token.") to it } }.toMap()) }
        assertEquals(Credentials.SCOPE_REMOTE, fromDoc.verify(phone)!!.scope)
        assertEquals(Credentials.SCOPE_FULL, fromDoc.verify(ha)!!.scope)
    }

    @Test fun oldTokensAndJunkScopesStayFull() {
        // A document written before scopes existed: three fields, no scope.
        val c = Credentials().apply { loadEntries(null, mapOf("abcd" to "1:hash:Home Assistant")) }
        assertEquals(Credentials.SCOPE_FULL, c.list().single().scope)
        // An unknown scope is not a way to invent a new one.
        val d = Credentials().apply { loadEntries(null, mapOf("abcd" to "1:hash:Phone:admin")) }
        assertEquals(Credentials.SCOPE_FULL, d.list().single().scope)
        assertEquals(Credentials.SCOPE_FULL, Credentials.cleanScope(null))
        assertEquals(Credentials.SCOPE_REMOTE, Credentials.cleanScope("remote"))
    }

    // --- PhonePolicy (phone-remote plan v2, S1.6) -------------------------------------------

    @Test fun aPhoneDrivesTheWallsButCannotChangeTheRoom() {
        // The controls the phone's four tabs need.
        for (p in listOf("/api/remote/key", "/api/catalog/start", "/api/catalog/step", "/api/apps/launch",
            "/api/media", "/api/power", "/api/light", "/api/music/play", "/api/presets/run")) {
            assertTrue(PhonePolicy.may("POST", p), "phone may POST $p")
        }
        for (p in listOf("/api/catalog", "/api/remote/room", "/api/media", "/api/launcher", "/api/status")) {
            assertTrue(PhonePolicy.may("GET", p), "phone may GET $p")
        }
        // What a lost phone must never be able to do.
        for (p in listOf("/api/settings", "/api/cluster", "/api/cluster/join", "/api/cluster/rekey",
            "/api/room", "/api/room/setup", "/api/auth/pin", "/api/auth/revoke", "/api/admin/remove",
            "/api/pair/start", "/api/actions/run", "/api/presets", "/api/launcher")) {
            assertFalse(PhonePolicy.may("POST", p), "phone may not POST $p")
        }
        for (p in listOf("/api/settings", "/api/cluster", "/api/log", "/api/crashes", "/api/auth")) {
            assertFalse(PhonePolicy.may("GET", p), "phone may not GET $p")
        }
        // An unknown method, and a new endpoint nobody listed: closed.
        assertFalse(PhonePolicy.may("DELETE", "/api/catalog"))
        assertFalse(PhonePolicy.may("POST", "/api/something/new"))
    }

    @Test fun aPhoneReadsWhatItPlaysButNotTheArtSearch() {
        for (p in listOf("/api/favourites", "/api/art", "/api/art/7", "/api/art/img/met-123", "/api/video/file", "/api/moods/pack", "/api/music/file"))
            assertTrue(PhonePolicy.may("GET", p), "phone may GET $p")
        for (p in listOf("/api/art/search", "/api/art/resolve", "/api/art/7/edit", "/api/art/"))
            assertFalse(PhonePolicy.may("GET", p), "phone may not GET $p")
        assertTrue(PhonePolicy.may(Credentials.SCOPE_MANAGE, "GET", "/api/art/img/x"))
        assertTrue(PhonePolicy.may("POST", "/api/favourites"))
    }

    @Test fun aRelayedCallIsJudgedByTheCallTheOtherWallGets() {
        assertTrue(PhonePolicy.may("POST", "/api/u/8c30c7daa17f277e/api/remote/key"))
        assertTrue(PhonePolicy.may("POST", "/api/u/8c30c7daa17f277e/api/entity/talk"))
        assertTrue(PhonePolicy.may("GET", "/api/u/8c30c7daa17f277e/api/entity"))
        assertFalse(PhonePolicy.may("POST", "/api/u/8c30c7daa17f277e/api/settings"))
        assertFalse(PhonePolicy.may("POST", "/api/u/8c30c7daa17f277e/api/entity/key"))
        assertFalse(PhonePolicy.may(Credentials.SCOPE_REMOTE, "POST", "/api/u/x/api/cluster/leave"))
    }

    @Test fun onlyAPhoneTokenIsLimited() {
        assertTrue(PhonePolicy.may(null, "POST", "/api/settings"))
        assertTrue(PhonePolicy.may(Credentials.SCOPE_FULL, "POST", "/api/settings"))
        assertFalse(PhonePolicy.may(Credentials.SCOPE_REMOTE, "POST", "/api/settings"))
        assertTrue(PhonePolicy.may(Credentials.SCOPE_REMOTE, "POST", "/api/catalog/start"))
    }

    // --- Pairing / FailLimiter -------------------------------------------------------------

    @Test fun pairingCodeIsSingleUseAndExpires() {
        val p = Pairing(Random(4), ttlMs = 60_000, maxAttempts = 3)
        assertEquals(Pairing.Check.NONE, p.check(0, "000000"))
        val code = p.start(0)
        assertEquals(4, code.length)
        assertEquals(Pairing.Check.OK, p.check(1_000, code))
        assertEquals(Pairing.Check.NONE, p.check(1_000, code))
        val c2 = p.start(10_000)
        assertEquals(Pairing.Check.EXPIRED, p.check(71_000, c2))
    }

    @Test fun pairingLocksAfterWrongTries() {
        val p = Pairing(Random(5), maxAttempts = 3)
        val code = p.start(0)
        val wrong = if (code == "1111") "2222" else "1111"
        assertEquals(Pairing.Check.WRONG, p.check(0, wrong))
        assertEquals(Pairing.Check.WRONG, p.check(0, wrong))
        assertEquals(Pairing.Check.LOCKED, p.check(0, wrong))
        assertEquals(Pairing.Check.LOCKED, p.check(0, code)) // burnt
        assertEquals(Pairing.Check.LOCKED, p.check(59_999, p.start(30_000)), "a new code doesn't end the wait")
        assertEquals(Pairing.Check.OK, p.check(60_000, p.start(60_000)))
    }

    @Test fun wrongTriesCountAcrossCodes() {
        val p = Pairing(Random(6), maxAttempts = 3)
        fun wrong(t: Long) = p.check(t, if (p.start(t) == "1111") "2222" else "1111")
        assertEquals(listOf(Pairing.Check.WRONG, Pairing.Check.WRONG, Pairing.Check.LOCKED), listOf(wrong(0), wrong(10), wrong(20)))
        // Slips a while apart are only slips.
        for (i in 1..9) assertEquals(Pairing.Check.WRONG, wrong(100_000L * i))
    }

    @Test fun aManagingPhoneFitsAProjectorButNeverMovesItBetweenRooms() {
        val m = Credentials.SCOPE_MANAGE
        for (p in listOf("/api/align/auto", "/api/align/compare", "/api/focus/auto", "/api/kinect/calibrate")) {
            assertTrue(PhonePolicy.may(m, "GET", p) && PhonePolicy.may(m, "POST", p) && PhonePolicy.may(m, "POST", "/api/u/8c30c7daa17f277e$p"), p)
            assertFalse(PhonePolicy.may(Credentials.SCOPE_REMOTE, "POST", p), p)
        }
        assertTrue(PhonePolicy.mayRooms(m, "wall"))
        for (op in listOf("create", "delete", "move", "rename", "")) assertFalse(PhonePolicy.mayRooms(m, op), op)
        assertFalse(PhonePolicy.mayRooms(Credentials.SCOPE_REMOTE, "wall"))
        assertTrue(PhonePolicy.mayRooms(Credentials.SCOPE_FULL, "create") && PhonePolicy.mayRooms(null, "create"))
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
