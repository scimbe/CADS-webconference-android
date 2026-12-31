package org.bunsenbrenner.webconference.family

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Kids' mode on a tablet whose own home page (Home Assistant) stays in charge: that page starts a call or the mirror
 * with one of the two actions, and is told what is going on, e.g. to pause a story while somebody calls. The mode
 * itself is switched on in the web client (kid-store.js there), which also decides which start codes are valid.
 */
object KidTablet {
    const val CALL = "org.bunsenbrenner.webconference.family.CALL"
    const val MIRROR = "org.bunsenbrenner.webconference.family.MIRROR"
    const val CONTACT = "contact"
    private const val STATE = "org.bunsenbrenner.webconference.family.STATE"
    private const val HOME_PAGE = "io.homeassistant.companion.android"
    private const val SETTLE_MS = 400L // a ringing call that is answered must not look idle in between

    /** What the web page is doing by itself: "calling", "mirror" or "idle". */
    var page = "idle"

    private val main = Handler(Looper.getMainLooper())
    private var told = "idle"
    private var result: String? = null
    private var tell: Runnable? = null

    private val state get() = when {
        Ringing.inCall || Ringing.answered != null -> "in_call"
        Ringing.rings -> "ringing"
        else -> page
    }

    /** Never says who calls. Only the home page's app gets it. */
    fun changed(context: Context, result: String? = null) {
        val app = context.applicationContext
        if (result != null) this.result = result
        tell?.let(main::removeCallbacks)
        tell = Runnable {
            val now = state
            val why = this.result
            if (now == "idle") this.result = null
            if (now == told && (why == null || now != "idle")) return@Runnable
            if (!FamilyStore(app).rules.kid && now != "idle") return@Runnable
            told = now
            val message = Intent(STATE).setPackage(HOME_PAGE).putExtra("state", now)
            if (now == "idle" && why != null) message.putExtra("result", why)
            app.sendBroadcast(message)
        }.also { main.postDelayed(it, SETTLE_MS) }
    }
}
