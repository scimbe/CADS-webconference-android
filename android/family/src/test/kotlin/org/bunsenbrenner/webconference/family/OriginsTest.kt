package org.bunsenbrenner.webconference.family

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginsTest {
    @Test fun onlyTheWebClientStaysInside() {
        assertTrue(Origins.staysInApp("https://webconference.bunsenbrenner.org/?role=caller"))
        assertFalse(Origins.staysInApp("https://bunsenbrenner.org/portal/logout"))
        assertFalse(Origins.staysInApp("https://auth.bunsenbrenner.org/realms/ct-demo/"))
    }

    @Test fun everythingElseLeaves() {
        assertFalse(Origins.staysInApp("http://webconference.bunsenbrenner.org/"))
        assertFalse(Origins.staysInApp("https://webconference.bunsenbrenner.org.evil.example/"))
        assertFalse(Origins.staysInApp("https://webconference.bunsenbrenner.org@evil.example/"))
        assertFalse(Origins.staysInApp("https://github.com/scimbe"))
        assertFalse(Origins.staysInApp("intent://x#Intent;end"))
    }

    @Test fun aChildNeverGetsToTheBrowser() {
        for (url in listOf("https://github.com/scimbe", "http://example.org/", "mailto:oma@example.org")) {
            assertTrue(url, Origins.mayOpenOutside(url, kid = false))
            assertFalse(url, Origins.mayOpenOutside(url, kid = true))
        }
        assertFalse(Origins.mayOpenOutside("intent://x#Intent;end", kid = false))
        assertFalse(Origins.mayOpenOutside("tel:123", kid = false))
    }

    @Test fun tellsTheCallScreenFromTheRest() {
        assertTrue(Origins.isCall("https://webconference.bunsenbrenner.org/?ws=wss%3A%2F%2Fx&grant=ab&role=callee"))
        assertFalse(Origins.isCall("https://webconference.bunsenbrenner.org/"))
        assertFalse(Origins.isCall("https://bunsenbrenner.org/?grant=ab"))
        assertTrue(Origins.isLogin("https://bunsenbrenner.org/gate/start?host=x&return=%2F"))
        assertFalse(Origins.isLogin("https://bunsenbrenner.org.evil.example/gate/start"))
    }

    @Test fun onlyTheAppGetsTheCamera() {
        assertTrue(Origins.mayUseCamera("https://webconference.bunsenbrenner.org/"))
        assertFalse(Origins.mayUseCamera("https://bunsenbrenner.org/"))
        assertFalse(Origins.mayUseCamera("http://webconference.bunsenbrenner.org/"))
    }
}
