package org.bunsenbrenner.webconference.family

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

/** App-private settings (backup is off in the manifest). */
class FamilyStore(context: Context) {
    private val prefs = context.getSharedPreferences("family", Context.MODE_PRIVATE)

    /** Encrypts the bridge's pushes to this device. Created on first use. */
    val pushKey get() = secret("key")

    /** Marks an intent as this app's own: [MainActivity] is exported, and before Android 13 any app can send it anything. */
    fun sign(intent: Intent): Intent = intent.putExtra(OWN, secret(OWN))

    fun signed(intent: Intent) = intent.getStringExtra(OWN) == secret(OWN)

    private fun secret(name: String): String = prefs.getString(name, null) ?: Base64.getEncoder()
        .encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
        .also { prefs.edit().putString(name, it).apply() }

    var rulesJson: String?
        get() = prefs.getString("rules", null)
        set(value) = prefs.edit().putString("rules", value).apply()

    val rules get() = CallRules(rulesJson)

    var askedForCallScreen: Boolean
        get() = prefs.getBoolean("askedForCallScreen", false)
        set(value) = prefs.edit().putBoolean("askedForCallScreen", value).apply()

    var askedForOverlay: Boolean
        get() = prefs.getBoolean("askedForOverlay", false)
        set(value) = prefs.edit().putBoolean("askedForOverlay", value).apply()

    var lookedForUpdate: Long
        get() = prefs.getLong("lookedForUpdate", 0)
        set(value) = prefs.edit().putLong("lookedForUpdate", value).apply()

    /** The version Android does not install without somebody's yes. It waits for a grown-up, see [Updates]. */
    var updateNeedsYes: Int
        get() = prefs.getInt("updateNeedsYes", 0)
        set(value) = prefs.edit().putInt("updateNeedsYes", value).apply()

    /** The version whose failed installation has been reported, so that every try does not send another report. */
    var updateReported: Int
        get() = prefs.getInt("updateReported", 0)
        set(value) = prefs.edit().putInt("updateReported", value).apply()

    /** When somebody last said "not now", so that opening the app does not ask every time. */
    var updateDeclined: Long
        get() = prefs.getLong("updateDeclined", 0)
        set(value) = prefs.edit().putLong("updateDeclined", value).apply()

    /** Missed calls nobody has seen yet, see [Missed]: address to time. */
    var missed: Map<String, Long>
        get() = runCatching { JSONObject(prefs.getString("missed", null) ?: "{}").run { keys().asSequence().associateWith(::getLong) } }.getOrDefault(emptyMap())
        set(value) = prefs.edit().putString("missed", JSONObject(value).toString()).apply()

    /** Start of the running call, 0 outside one. Still set at the next start if the app was gone in the middle, see [Reports]. */
    var callSince: Long
        get() = prefs.getLong("callSince", 0)
        set(value) = prefs.edit().putLong("callSince", value).apply()

    var sawExitsUntil: Long
        get() = prefs.getLong("sawExitsUntil", 0)
        set(value) = prefs.edit().putLong("sawExitsUntil", value).apply()

    var pushLateReported: Long
        get() = prefs.getLong("pushLateReported", 0)
        set(value) = prefs.edit().putLong("pushLateReported", value).apply()

    /** Kids' mode: something from Mama or Papa has not been shown yet, see [Cards]. */
    var cardWaits: Boolean
        get() = prefs.getBoolean("cardWaits", false)
        set(value) = prefs.edit().putBoolean("cardWaits", value).apply()

    /** Alarm volume from before the ringing, see [KidRing]; -1: nothing to put back. */
    var volumeBefore: Int
        get() = prefs.getInt("volumeBefore", -1)
        set(value) = prefs.edit().putInt("volumeBefore", value).apply()

    /** Between opening the browser to sign in and its answer, which may find the app restarted. */
    var loginSecret: String?
        get() = prefs.getString("loginSecret", null)
        set(value) = prefs.edit().putString("loginSecret", value).apply()

    /** On sign-out: the next account gets a new key, so late pushes for this one can no longer be read. */
    fun forgetAccount() = prefs.edit().remove("key").remove("rules").remove("missed").remove("cardWaits").apply()

    private companion object { const val OWN = "own" }
}
