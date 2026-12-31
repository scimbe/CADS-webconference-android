package org.bunsenbrenner.webconference.family

import java.net.URI

/** Decides which pages stay inside the app and which one may use camera and microphone. */
object Origins {
    const val APP_ORIGIN = "https://webconference.bunsenbrenner.org"
    const val START_URL = "$APP_ORIGIN/"

    /** Everything else opens in the browser. */
    fun staysInApp(url: String): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme == "https" && uri.host?.lowercase() == "webconference.bunsenbrenner.org" && uri.port in setOf(-1, 443)
    }

    /** Where the web client's login button leads; the app signs in its own way instead, see [Login]. */
    fun isLogin(url: String): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme == "https" && uri.host == "bunsenbrenner.org" && uri.path == "/gate/start"
    }

    /** What the browser or the mail app may show. In kids' mode nothing: there a grown-up may be signed in to anything. */
    fun mayOpenOutside(url: String, kid: Boolean) = !kid && url.substringBefore(':').lowercase() in setOf("https", "http", "mailto")

    /** The web client's call screen: it reloads itself with the channel grant in the query (contacts.js). */
    fun isCall(url: String): Boolean {
        val query = parse(url)?.rawQuery ?: return false
        return mayUseCamera(url) && query.split('&').any { it.startsWith("grant=") }
    }

    fun mayUseCamera(origin: String) = staysInApp(origin)

    private fun parse(url: String) = runCatching { URI(url) }.getOrNull()
}
