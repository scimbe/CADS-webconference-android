package org.bunsenbrenner.webconference.family

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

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

    private val REPEAT = Any()
    private val main = Handler(Looper.getMainLooper())
    private const val START_MS = 2_000L // a push that started the app gets its chance to ring first
    private const val REPEAT_MS = 60_000L

    /** Null until this process has said something: the home page may still believe what the last one said. */
    private var told: String? = null
    private var result: String? = null
    private var tell: Runnable? = null

    private val state get() = when {
        Ringing.inCall || Ringing.answered != null -> "in_call"
        Ringing.rings -> "ringing"
        else -> page
    }

    fun started(context: Context) = tellIn(START_MS, context.applicationContext)

    /** Never says who calls. Only the home page's app gets it. */
    fun changed(context: Context, result: String? = null) {
        Ringing.page?.keepAwake()
        val app = context.applicationContext
        if (result != null) this.result = result
        tellIn(SETTLE_MS, app)
    }

    private fun tellIn(delay: Long, app: Context) {
        tell?.let(main::removeCallbacks)
        tell = Runnable {
            val now = state
            val why = this.result
            if (now == "idle") this.result = null
            if (now == told && (why == null || now != "idle")) return@Runnable
            // Without kids' mode the home page only hears that what it was told before is over.
            if (!FamilyStore(app).rules.kid && (now != "idle" || told == null || told == "idle")) return@Runnable
            told = now
            say(app, now, why)
            main.removeCallbacksAndMessages(REPEAT)
            if (now != "idle") repeat(app, now)
        }.also { main.postDelayed(it, delay) }
    }

    /** Every minute, so that the home page can tell a long call from an app that is gone. */
    private fun repeat(app: Context, last: String) {
        main.postAtTime({
            if (state == last && told == last) { say(app, last, null); repeat(app, last) }
        }, REPEAT, SystemClock.uptimeMillis() + REPEAT_MS)
    }

    private fun say(app: Context, now: String, why: String?) {
        val message = Intent(STATE).setPackage(HOME_PAGE).putExtra("state", now)
        if (now == "idle" && why != null) message.putExtra("result", why)
        app.sendBroadcast(message)
    }
}
