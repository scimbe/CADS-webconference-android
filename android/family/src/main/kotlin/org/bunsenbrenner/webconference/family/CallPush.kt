package org.bunsenbrenner.webconference.family

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** What the bridge sends when somebody calls (bridge/push.js in CADS-webconference-demo). */
sealed interface CallPush {
    data class Incoming(val callId: String, val channel: String, val from: String) : CallPush
    /** [missedFrom] is set if nobody answered: neither taken nor turned down. */
    data class Over(val callId: String, val missedFrom: String? = null, val at: Long = 0) : CallPush
    /** [tag] stands for the group the message belongs to, see [CallRules.mayTell]; null in a private chat. */
    data class Mail(val from: String, val tag: String? = null) : CallPush

    companion object {
        private const val IV_BYTES = 12
        private const val RING_MS = 40_000L
        private const val CALL_LIFETIME_MS = 60_000L
        private const val TIME_TO_JOIN_MS = 10_000L
        private const val LATE_MS = 10_000L
        private val MAIL_LATE_MS = 30_000L..20 * 60_000L // later than that, the phone was off or without a network
        private const val PRIORITY_HIGH = 1
        private const val PRIORITY_NORMAL = 2

        /** Null for anything this device's key did not encrypt, e.g. a push still under way for a previous account. */
        fun decode(blob: String?, key: String): CallPush? = runCatching {
            val raw = Base64.getDecoder().decode(blob)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, SecretKeySpec(Base64.getDecoder().decode(key), "AES"),
                GCMParameterSpec(128, raw, 0, IV_BYTES),
            )
            val json = JSONObject(String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES)))
            when (json.getString("type")) {
                "call" -> Incoming(json.getString("callId"), json.getString("channel"), json.getString("from"))
                "mail" -> Mail(json.getString("from"), json.optString("tag").ifEmpty { null })
                "end" ->
                    if (json.optBoolean("missed")) Over(json.getString("callId"), json.getString("from"), json.getLong("at"))
                    else Over(json.getString("callId"))
                else -> null
            }
        }.getOrNull()

        /**
         * Whether a push came worse than the bridge sent it: with less priority, or later than it should. The
         * priorities are those of RemoteMessage. An impossible age says nothing, see [ringMillis].
         */
        fun cameBadly(push: CallPush, ageMs: Long, priority: Int, original: Int): Boolean =
            (original == PRIORITY_HIGH && priority == PRIORITY_NORMAL) ||
                (push is Incoming && ageMs in LATE_MS + 1..CALL_LIFETIME_MS) ||
                (push is Mail && ageMs in MAIL_LATE_MS)

        /**
         * How long to ring for a push of the given age. The bridge drops a call after 60 s, and answering takes a few
         * seconds of loading. An impossible age means the device clock is wrong and says nothing.
         */
        fun ringMillis(ageMs: Long): Long =
            if (ageMs !in 0..CALL_LIFETIME_MS) RING_MS
            else (CALL_LIFETIME_MS - TIME_TO_JOIN_MS - ageMs).coerceIn(0, RING_MS)
    }
}

/** Copy of the web client's contact settings, needed because the app rings before that client is running. */
class CallRules(json: String?) {
    private val names = HashMap<String, String>()
    private val blocked = HashSet<String>()
    private val photos = HashMap<String, String>()
    /** Tag of a group to whether it may notify: not if it is muted, or not allowed on a child's tablet. */
    private val groups = HashMap<String, Boolean>()
    /** Whose messages come up large on a child's tablet, see [Cards]. */
    private val cards = HashSet<String>()
    private var onlyContacts = false
    /** Kids' mode, see [KidTablet]. */
    var kid = false
        private set

    init {
        runCatching {
            val rules = JSONObject(json ?: "{}")
            rules.optJSONArray("contacts").each { contacts, i ->
                contacts.getJSONObject(i).let {
                    val email = it.getString("email").lowercase()
                    names[email] = it.optString("name")
                    if (it.optBoolean("card")) cards += email
                    it.optString("photo").takeIf(String::isNotEmpty)?.let { photo -> photos[email] = photo }
                }
            }
            rules.optJSONArray("blocked").each { list, i -> blocked += list.getString(i).lowercase() }
            onlyContacts = rules.optBoolean("onlyContacts")
            kid = rules.optBoolean("kid")
            rules.optJSONObject("groups")?.let { list -> list.keys().forEach { groups[it] = list.optBoolean(it) } }
        }
    }

    fun mayRing(email: String) = email.lowercase().let { it !in blocked && (!onlyContacts || it in names) }

    /** A group this device has not heard of yet may be new. A child only hears of groups a grown-up has allowed. */
    fun mayTell(push: CallPush.Mail) = mayRing(push.from) && (push.tag == null || groups[push.tag] ?: !kid)

    fun getsCard(push: CallPush.Mail) = kid && push.from.lowercase() in cards && mayTell(push)

    fun nameOf(email: String) = names[email.lowercase()].orEmpty().ifBlank { email }

    /** The picture's bytes, from the web client's data: URL. */
    fun photoOf(email: String): ByteArray? = photos[email.lowercase()]?.substringAfter("base64,", "")
        ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }?.takeIf { it.isNotEmpty() }

    private fun JSONArray?.each(use: (JSONArray, Int) -> Unit) {
        if (this != null) for (i in 0 until length()) use(this, i)
    }
}
