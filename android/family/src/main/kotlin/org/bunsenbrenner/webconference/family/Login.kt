package org.bunsenbrenner.webconference.family

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Signing in happens in the real browser: Google refuses it inside an app's WebView, and there the saved passwords are.
 * The browser hands back a short-lived code that only this app can turn into the device pass, because only this app
 * knows [FamilyStore.loginSecret]; its hash went out with the login page (bridge/server.js, /api/device/ in the web repo).
 */
object Login {
    fun newSecret(): String = encode(ByteArray(32).also(SecureRandom()::nextBytes))

    fun page(secret: String) = "${Origins.APP_ORIGIN}/api/device/app-login?c=${challenge(secret)}"

    fun challenge(secret: String): String = encode(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()))

    /** The code in familienruf://login?code=..., the only link this app reacts to. */
    fun codeIn(link: Uri?) = link?.takeIf { it.scheme == "familienruf" && it.host == "login" }?.getQueryParameter("code")

    /** Stores the pass as a cookie of the web client, which neither its scripts nor this app ever look at. */
    fun redeem(code: String, secret: String, userAgent: String, done: (Boolean) -> Unit) {
        val old = CookieManager.getInstance().getCookie(Origins.START_URL)
        thread {
            val cookies = runCatching {
                val http = URL("${Origins.APP_ORIGIN}/api/device/redeem").openConnection() as HttpURLConnection
                try {
                    http.instanceFollowRedirects = false
                    http.connectTimeout = 10_000
                    http.readTimeout = 10_000
                    http.doOutput = true
                    http.setRequestProperty("Content-Type", "application/json")
                    http.setRequestProperty("User-Agent", userAgent)
                    old?.let { http.setRequestProperty("Cookie", it) }
                    http.outputStream.use {
                        it.write(JSONObject().put("code", code).put("verifier", secret).toString().toByteArray())
                    }
                    if (http.responseCode == 200) http.headerFields["Set-Cookie"].orEmpty() else emptyList()
                } finally {
                    http.disconnect()
                }
            }.getOrDefault(emptyList())
            Handler(Looper.getMainLooper()).post {
                cookies.forEach { CookieManager.getInstance().setCookie(Origins.START_URL, it) }
                CookieManager.getInstance().flush()
                done(cookies.isNotEmpty())
            }
        }
    }

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
