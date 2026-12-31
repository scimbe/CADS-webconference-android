package org.bunsenbrenner.webconference.family

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginTest {
    /** RFC 7636, appendix B: the bridge checks with the same rule. */
    @Test fun challengeIsTheHashTheBridgeExpects() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Login.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun secretStaysOutOfTheLink() {
        val secret = Login.newSecret()
        assertEquals(43, secret.length)
        assertNotEquals(secret, Login.newSecret())
        assertTrue(Login.page(secret).endsWith("?c=" + Login.challenge(secret)))
    }
}
