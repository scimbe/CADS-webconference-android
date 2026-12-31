package org.bunsenbrenner.webconference.family

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPushTest {
    // Encrypted with Node's crypto exactly as bridge/push.js does it: key 32 x 0x07, IV 12 x 0x09.
    private val key = "BwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwc="
    private val blob = "CQkJCQkJCQkJCQkJXKfw7c6V41uCAapUisiP/bfRD599itX6Tccii+RWLViwjYatjDdGMkWRxnUnV4C3Hzf993H3zS0GDGL0NXUZ7Q8c623qRY/Au4OqF9yK55Z+iqh1yGSn3h7cNeU85G4BYBK38Ko+6GpBorUkSoE+eMYsN1rw9KOJF7eniyB2LJOu+3AGVdeYlVY2J5BFjQHDZVojhAzZ"

    @Test fun readsWhatTheBridgeEncrypted() {
        assertEquals(CallPush.Incoming("id-1", "c".repeat(64), "mama@example.com"), CallPush.decode(blob, key))
    }

    @Test fun readsThatAMessageArrived() {
        assertEquals(CallPush.Mail("mama@example.com"), CallPush.decode("CQkJCQkJCQkJCQkJXKfw7c6V41uCD6pRisiP/bLCDJ4W1NWtDsMn5rAMYBejiYLtgT1HMgKydmiCT06IBp8R6/2WYDPB", key))
    }

    @Test fun tellsMissedCallsFromEndedOnes() {
        assertEquals(
            CallPush.Over("id-1", "mama@example.com", 1767200000000),
            CallPush.decode("CQkJCQkJCQkJCQkJXKfw7c6V41uCB6VcxMaBvLXcD7pQzM3iBsprl/dYIxe6lpSmhnAQZA3GwDpmUpG7EXaktn/1wy8lCnn2O2YW60Ic52OrCs7CrMLzRYjfs8ct2fsmmzf0jQDdfLJIzOODKSZTACqOFnsA", key),
        )
        assertEquals(CallPush.Over("id-1"), CallPush.decode("CQkJCQkJCQkJCQkJXKfw7c6V41uCB6VcxMaBvLXcD7pQzM3iBsprl/cJsBJBf+YYMIoRCFHN1jw7hA==", key))
    }

    @Test fun takesOnlyPicturesAndVideosFromOtherApps() {
        assertTrue(Shared.mayBeShared("content", "image/jpeg"))
        assertTrue(Shared.mayBeShared("content", "video/mp4"))
        assertFalse("a path could name this app's own files", Shared.mayBeShared("file", "image/jpeg"))
        assertFalse(Shared.mayBeShared("content", "text/html"))
        assertFalse(Shared.mayBeShared("content", null))
    }

    @Test fun ignoresForeignAndDamagedPushes() {
        assertNull(CallPush.decode(blob, "CAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAg="))
        assertNull(CallPush.decode("A" + blob.drop(1), key))
        assertNull(CallPush.decode("CQkJ", key))
        assertNull(CallPush.decode("not base64!", key))
        assertNull(CallPush.decode(null, key))
    }

    @Test fun neverRingsForACallThatIsGone() {
        assertEquals(40_000, CallPush.ringMillis(500))
        assertEquals(20_000, CallPush.ringMillis(30_000))
        assertEquals(0, CallPush.ringMillis(55_000))
        assertEquals("a wrong clock must not silence calls", 40_000, CallPush.ringMillis(-90_000))
        assertEquals(40_000, CallPush.ringMillis(3_600_000))
    }

    @Test fun ringsOnlyForPeopleTheUserAllows() {
        val rules = """{"contacts":[{"email":"Mama@example.com","name":"Mama"},{"email":"opa@example.com","name":""}],
            "blocked":["eve@example.com"],"onlyContacts":%s}"""
        val open = CallRules(rules.format("false"))
        assertTrue(open.mayRing("stranger@example.com"))
        assertFalse(open.mayRing("EVE@example.com"))
        val strict = CallRules(rules.format("true"))
        assertTrue(strict.mayRing("mama@example.com"))
        assertFalse(strict.mayRing("stranger@example.com"))
        assertEquals("Mama", strict.nameOf("mama@example.com"))
        assertEquals("opa@example.com", strict.nameOf("opa@example.com"))
        assertTrue("nothing stored yet", CallRules(null).mayRing("mama@example.com"))
    }

    @Test fun onlyACallNobodyTurnedDownCountsAsMissed() {
        val call = RingingCall("id-1", "c1", "Mama", 0)
        assertEquals("""{"channel":"c1"}""", call.declined(unanswered = false).toString())
        assertTrue(call.declined(unanswered = true).getBoolean("unanswered"))
        assertEquals("c1", call.declined(unanswered = true).getString("channel"))
    }

    @Test fun ringsAloudButNotIntoAChildsEars() {
        assertEquals(15, KidRing.level(15, onTheEars = false))
        assertEquals(6, KidRing.level(15, onTheEars = true))
        assertEquals(1, KidRing.level(1, onTheEars = true))
    }

    @Test fun knowsKidsModeAndPhotos() {
        val rules = CallRules("""{"contacts":[{"email":"Oma@example.com","name":"Oma","photo":"data:image/jpeg;base64,AQID"},
            {"email":"opa@example.com","name":"Opa","photo":"data:image/jpeg;base64,%%"}],"onlyContacts":true,"kid":true}""")
        assertTrue(rules.kid)
        assertArrayEquals(byteArrayOf(1, 2, 3), rules.photoOf("oma@example.com"))
        assertNull(rules.photoOf("opa@example.com"))
        assertNull(rules.photoOf("mama@example.com"))
        assertFalse(CallRules(null).kid)
    }
}
