package org.bunsenbrenner.webconference.family

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings

/**
 * Kids' mode: what Mama or Papa have sent comes up once as a large card (kid-post.js in the web client), also over the
 * tablet's home page. Only the web page can read a message, so the app comes to the front for it and goes back
 * afterwards. Never over a call, the mirror, a running camera or a dark screen: then it waits for the next good moment,
 * which the home page may also name, see [CardReceiver]. Main thread only.
 */
object Cards {
    const val SHOW = "showCard"
    private const val CAMERAS_SAY_MS = 300L
    private const val AGAIN_MS = 1_500L // the page that was on the screen before is back
    private const val AFTER_FAILURE_MS = 10 * 60_000L
    private val main = Handler(Looper.getMainLooper())
    private var looking = false
    private var failedAt: Long? = null

    /** Whether the message gets a card. [otherwise] runs if it has to wait, or gets none. */
    fun arrived(context: Context, push: CallPush.Mail, rules: CallRules, otherwise: () -> Unit) {
        if (!rules.getsCard(push)) { otherwise(); return }
        FamilyStore(context).cardWaits = true
        look(context, otherwise)
    }

    /** From the page, which knows what the child has put away. */
    fun waiting(context: Context, waits: Boolean) {
        FamilyStore(context).cardWaits = waits
        if (waits) look(context)
    }

    fun lookSoon(context: Context) {
        val app = context.applicationContext
        main.postDelayed({ look(app) }, AGAIN_MS)
    }

    /** The page is gone again. A card that is still waiting could not be shown: not again and again every few seconds. */
    fun left(context: Context) { failedAt = if (FamilyStore(context).cardWaits) SystemClock.elapsedRealtime() else null }

    fun look(context: Context, otherwise: () -> Unit = {}) {
        if (looking || !fits(context)) { otherwise(); return }
        looking = true
        // Android tells at once which cameras are in use, but only to a callback.
        var busy = false
        val cameras = context.getSystemService(CameraManager::class.java)
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) { busy = true }
        }
        runCatching { cameras.registerAvailabilityCallback(callback, main) }
        main.postDelayed({
            looking = false
            runCatching { cameras.unregisterAvailabilityCallback(callback) }
            if (busy || !fits(context) || !show(context)) otherwise()
        }, CAMERAS_SAY_MS)
    }

    private fun fits(context: Context): Boolean {
        val store = FamilyStore(context)
        val network = context.getSystemService(ConnectivityManager::class.java).run { getNetworkCapabilities(activeNetwork) }
        return store.cardWaits && store.rules.kid && !Ringing.pageVisible && Ringing.quiet &&
            failedAt.let { it == null || SystemClock.elapsedRealtime() - it > AFTER_FAILURE_MS } &&
            network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true &&
            context.getSystemService(PowerManager::class.java).isInteractive &&
            !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            context.getSystemService(AudioManager::class.java).mode == AudioManager.MODE_NORMAL &&
            Settings.canDrawOverlays(context) // without it Android does not let the app come to the front
    }

    private fun show(context: Context) = runCatching {
        context.startActivity(
            FamilyStore(context).sign(Intent(context, MainActivity::class.java)).putExtra(SHOW, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
        )
    }.isSuccess
}

/**
 * The tablet's home page says that a card would not disturb now, e.g. after filming or when the screen comes on. Any app
 * may say so: all it can cause is that a waiting card is shown.
 */
class CardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (FamilyStore(context).cardWaits) Cards.lookSoon(context)
    }
}
