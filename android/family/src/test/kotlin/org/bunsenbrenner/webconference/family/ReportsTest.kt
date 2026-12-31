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

    @Test fun masksIpv6ButNoTimes() {
        assertEquals("OK relay-only x r=<ip> sp=0", Reports.mask("OK relay-only x r=2001:db8:85a3:12:34:8a2e:370:7334 sp=0"))
        assertEquals("from <ip>, <ip>", Reports.mask("from 2001:db8::1, FE80::1:2"))
        for (line in listOf("12:34:56.789 joined", "app.js:12:34", "2026-01-01T12:34:56.789Z")) assertEquals(line, Reports.mask(line))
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
