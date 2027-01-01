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

    @Test fun readsWhichGroupAMessageBelongsTo() {
        assertEquals(CallPush.Mail("mama@example.com", TAG), CallPush.decode("CQkJCQkJCQkJCQkJXKfw7c6V41uCD6pRisiP/bLCDJ4W1NWtDsMn5rAMYBejiYLtgT1HMlOR0XcjFtn2TGWspyahmHldVmD1NXIf6FxOuj29E9qU4NmoFtyN4ZM/lAY8rg58XeJsfTALIxyPrzk=", key))
    }

    @Test fun tellsOnlyOfGroupsThatMayNotify() {
        val rules = """{"contacts":[{"email":"oma@example.com","name":"Oma"}],"blocked":["eve@example.com"],"onlyContacts":%s,"kid":%s,"groups":%s}"""
        fun tells(groups: String, tag: String? = TAG, from: String = "oma@example.com", kid: Boolean = false) =
            CallRules(rules.format(kid, kid, groups)).mayTell(CallPush.Mail(from, tag))
        for (kid in listOf(false, true)) {
            assertTrue("a private message", tells("{}", tag = null, kid = kid))
            assertTrue(tells("""{"$TAG":true}""", kid = kid))
            assertFalse("muted, or not allowed for the child", tells("""{"$TAG":false}""", kid = kid))
            assertFalse(tells("""{"$TAG":true}""", from = "eve@example.com", kid = kid))
        }
        assertTrue("maybe a new group", tells("{}"))
        assertFalse("nobody has allowed it yet", tells("{}", kid = true))
        assertFalse("not a contact of the child", tells("""{"$TAG":true}""", from = "stranger@example.com", kid = true))
        assertTrue("from a web page that knows no groups", CallRules("""{"contacts":[]}""").mayTell(CallPush.Mail("oma@example.com", TAG)))
        assertTrue("damaged groups change nothing else", CallRules("""{"kid":true,"groups":[1]}""").run { kid && mayTell(CallPush.Mail("oma@example.com")) })
    }

    @Test fun onlyMamaAndPapaGetACardAndOnlyOnAChildsTablet() {
        fun card(from: String, kid: Boolean = true, tag: String? = null) = CallRules(
            """{"contacts":[{"email":"Mama@example.com","card":true},{"email":"oma@example.com"}],"onlyContacts":true,"kid":$kid,"groups":{"$TAG":true}}""",
        ).getsCard(CallPush.Mail(from, tag))
        assertTrue(card("mama@example.com"))
        assertTrue("in a group a grown-up has allowed", card("mama@example.com", tag = TAG))
        assertFalse("in any other group", card("mama@example.com", tag = "f".repeat(32)))
        assertFalse(card("oma@example.com"))
        assertFalse(card("stranger@example.com"))
        assertFalse("a grown-up's phone", card("mama@example.com", kid = false))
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

    @Test fun noticesPushesThatCameBadly() {
        val call = CallPush.Incoming("id-1", "c1", "mama@example.com")
        val mail = CallPush.Mail("mama@example.com")
        val high = 1
        val normal = 2
        assertFalse(CallPush.cameBadly(call, 800, high, high))
        assertTrue("downgraded", CallPush.cameBadly(call, 800, normal, high))
        assertTrue("downgraded", CallPush.cameBadly(mail, 800, normal, high))
        assertTrue("late", CallPush.cameBadly(call, 10_001, high, high))
        assertFalse(CallPush.cameBadly(mail, 5_000, high, high))
        assertTrue("late", CallPush.cameBadly(mail, 120_000, high, high))
        assertFalse("a phone that was off gets its messages late", CallPush.cameBadly(mail, 3_600_000, high, high))
        assertFalse("sent that way", CallPush.cameBadly(CallPush.Over("id-1"), 30_000, normal, normal))
        assertFalse("Android did not say", CallPush.cameBadly(call, 800, 0, high))
        assertFalse("wrong clock", CallPush.cameBadly(call, -90_000, high, high))
        assertFalse("wrong clock", CallPush.cameBadly(call, 3_600_000, high, high))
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

    private companion object { const val TAG = "0123456789abcdef0123456789abcdef" }

    @Test fun `a ringing phone vibrates as long as it rings, and not for ever`() {
        assertEquals(listOf(0L, 700L, 1_000L, 700L), Buzz.pattern(4_000).toList())
        assertEquals(0, Buzz.pattern(-5).size)
        assertTrue(Buzz.pattern(40_000).sum() in 30_000L..40_000L)
        assertEquals(80, Buzz.pattern(3_600_000).size)
    }

    @Test fun `a call is made louder only if it is too quiet`() {
        assertEquals(10, CallSound.louder(3, 15))
        assertEquals(null, CallSound.louder(10, 15))
    }
}
