package org.bunsenbrenner.webconference.family

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTokenTest {
    private val device = DeviceToken()
    private fun told(token: String) = device.message(token) { "key-1" }

    @Test fun tellsThePageAgainWhenTheTokenChanges() {
        device.hello()
        for (token in listOf("token-1", "token-2")) {
            val message = told(token)!!
            assertEquals(setOf("type", "token", "key"), message.keySet())
            assertEquals(listOf("device", token, "key-1"), listOf("type", "token", "key").map(message::getString))
        }
    }

    @Test fun isMissingFromHelloUntilTheFirstToken() {
        assertFalse("no page yet", device.missing)
        device.hello()
        assertTrue(device.missing)
        told("token-1")
        assertFalse(device.missing)
        device.hello()
        assertTrue("a new page knows nothing", device.missing)
    }

    @Test fun tellsNobodyBeforeHelloOrAfterSignOut() {
        val noKey = { throw AssertionError("a key would be created for nobody") }
        assertNull(device.message("token-1", noKey))
        device.hello()
        device.stop()
        assertFalse("nothing to try again", device.missing)
        assertNull(device.message("token-2", noKey))
        device.hello()
        assertEquals("token-3", told("token-3")!!.getString("token"))
    }
}
