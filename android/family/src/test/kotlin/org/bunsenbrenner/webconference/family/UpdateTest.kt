package org.bunsenbrenner.webconference.family

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateTest {
    private val hash = "a".repeat(64)
    private fun json(code: Any = 6, file: String = "Familienruf-0.6.0.apk", sha: String = hash) =
        """{"versionCode":$code,"versionName":"0.6.0","file":"$file","sha256":"$sha"}"""

    @Test fun offersOnlyNewerVersions() {
        assertEquals(Update(6, "0.6.0", "Familienruf-0.6.0.apk", hash), Update.parse(json(), 5))
        assertNull(Update.parse(json(), 6))
        assertNull(Update.parse(json(), 7))
    }

    @Test fun staysInTheUpdateFolder() {
        for (file in listOf("../evil.apk", "https://evil.example/x.apk", "a/b.apk", "x.zip", "", "x.apk?y"))
            assertNull(file, Update.parse(json(file = file), 5))
    }

    @Test fun needsAHash() {
        assertNull(Update.parse(json(sha = ""), 5))
        assertNull(Update.parse(json(sha = "A".repeat(64)), 5))
        assertNull(Update.parse("<html>", 5))
        assertNull(Update.parse("{}", 5))
    }
}
