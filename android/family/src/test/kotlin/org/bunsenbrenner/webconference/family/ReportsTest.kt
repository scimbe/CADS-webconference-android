package org.bunsenbrenner.webconference.family

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReportsTest {
    @Test fun namesNobodyAndKeepsKeysToItself() {
        assertEquals("call from <mail> failed", Reports.mask("call from oma.k@example.com failed"))
        assertEquals("/?grant=<key>&role=callee", Reports.mask("/?grant=abc.DEF-1&role=callee"))
        assertEquals("peer <key> at <ip>:3478", Reports.mask("peer ${"a1".repeat(32)} at 192.168.1.20:3478"))
        assertEquals("at MainActivity.onCreate(MainActivity.kt:95)", Reports.mask("at MainActivity.onCreate(MainActivity.kt:95)"))
    }

    @Test fun closingTheAppIsOnlyNewsDuringACall() {
        assertNull(Reports.kindOf(10, duringCall = false))
        assertEquals("call-cut-off", Reports.kindOf(10, duringCall = true))
        assertEquals("app-hung", Reports.kindOf(6, duringCall = false))
        assertNull("has reported itself", Reports.kindOf(4, duringCall = true))
    }

    @Test fun savesUnderHarmlessNames() {
        assertEquals("_.._etc_passwd", Saving.safeName("/../etc/passwd"))
        assertEquals("Bild (1).jpg", Saving.safeName("Bild (1).jpg"))
        assertEquals("Datei", Saving.safeName(" .."))
    }
}
