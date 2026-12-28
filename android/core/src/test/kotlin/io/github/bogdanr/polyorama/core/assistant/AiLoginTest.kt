package io.github.bogdanr.polyorama.core.assistant

import io.github.bogdanr.polyorama.core.setup.Qr
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiLoginTest {
    private val l = AiLogin.new(SecureRandom(), 1000)

    @Test fun theChallengeIsTheStandardsOwnExample() =
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", AiLogin.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))

    @Test fun theVerifierIsInNothingTheBrowserSees() {
        val v = Regex("code_verifier\":\"([^\"]+)").find(l.exchange("abcdefgh"))!!.groupValues[1]
        assertEquals(43, v.length)
        assertFalse(v in l.page("192.168.0.97", 8400)); assertFalse(v in l.path)
        assertTrue(AiLogin.challenge(v) in l.page("192.168.0.97", 8400))
    }

    @Test fun theAddressFitsTheCodeOnTheWall() { Qr.encode("http://192.168.100.200:8400${l.path}") }

    @Test fun theReturnAddressIsOursAndTheStateIsSafe() {
        val p = l.page("192.168.0.97", 8400)
        assertTrue("callback_url=https%3A%2F%2Fpolyorama.vpn.cafe%2Fai%2Fconnect.html&" in p, p)
        assertTrue(Regex("&state=[A-Za-z0-9_-]{16}(%7E|~)192\\.168\\.0\\.97(%7E|~)8400$").containsMatchIn(p), p)
    }

    @Test fun onlyACodeIsACode() {
        assertEquals("auth_code_0123-abc", AiLogin.code(" auth_code_0123-abc "))
        for (bad in listOf(null, "", "short", "with\"quote1234", "with space 1234", "x".repeat(300))) assertNull(AiLogin.code(bad))
    }

    @Test fun itEnds() { assertFalse(l.old(1000 + AiLogin.KEEP_MS)); assertTrue(l.old(1001 + AiLogin.KEEP_MS)) }
}
