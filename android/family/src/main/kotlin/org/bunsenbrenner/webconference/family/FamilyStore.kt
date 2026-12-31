package org.bunsenbrenner.webconference.family

import android.content.Context
import java.security.SecureRandom
import java.util.Base64

/** App-private settings (backup is off in the manifest). */
class FamilyStore(context: Context) {
    private val prefs = context.getSharedPreferences("family", Context.MODE_PRIVATE)

    /** Encrypts the bridge's pushes to this device. Created on first use. */
    val pushKey: String
        get() = prefs.getString("key", null) ?: Base64.getEncoder()
            .encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
            .also { prefs.edit().putString("key", it).apply() }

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

    /** Between opening the browser to sign in and its answer, which may find the app restarted. */
    var loginSecret: String?
        get() = prefs.getString("loginSecret", null)
        set(value) = prefs.edit().putString("loginSecret", value).apply()

    /** On sign-out: the next account gets a new key, so late pushes for this one can no longer be read. */
    fun forgetAccount() = prefs.edit().remove("key").remove("rules").apply()
}
