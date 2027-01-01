package org.bunsenbrenner.webconference.family

import org.json.JSONObject

/**
 * Whether the open page may and must still hear where the bridge can wake this device. Only a page that said hello is
 * told: after a sign-out a new token would register this device again. Main thread only.
 */
class DeviceToken {
    private var listening = false
    /** The page said hello but has no token yet, for example because Google could not be asked. */
    var missing = false
        private set

    fun hello() { listening = true; missing = true }

    /** Another page loads, or somebody signed out: nothing more until the next hello. */
    fun stop() { listening = false; missing = false }

    /** Null if nobody may be told. [key] is only read otherwise, because reading it creates one. */
    fun message(token: String, key: () -> String): JSONObject? {
        if (!listening) return null
        missing = false
        return JSONObject().put("type", "device").put("token", token).put("key", key())
    }
}
