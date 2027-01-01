package org.bunsenbrenner.webconference.family

import android.app.ActivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Receives the bridge's wake-ups, also while the app is closed. A page that is open hears of a changed device token at
 * once, any other registers the current one when it loads.
 */
class CallPushService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val store = FamilyStore(this)
        val push = CallPush.decode(message.data["e"], store.pushKey) ?: return
        val ageMs = System.currentTimeMillis() - message.sentTime
        // The process may be frozen as soon as this method returns, so wait until the main thread is done.
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                when (push) {
                    is CallPush.Mail -> Mail.arrived(applicationContext, push, store.rules)
                    is CallPush.Over -> {
                        Ringing.pushOver(applicationContext, push.callId)
                        push.missedFrom?.let { Missed.arrived(applicationContext, it, push.at, store.rules) }
                    }
                    is CallPush.Incoming -> ring(push, store.rules, ageMs)
                }
            } finally {
                done.countDown()
            }
        }
        done.await(8, TimeUnit.SECONDS)
        if (CallPush.cameBadly(push, ageMs, message.priority, message.originalPriority)) reportLate(store, push, ageMs, message)
    }

    override fun onNewToken(token: String) {
        Handler(Looper.getMainLooper()).post { Ringing.page?.sendDevice(token) }
    }

    /** Once a day at most: enough to see that Android or the maker of the phone holds this app back. */
    private fun reportLate(store: FamilyStore, push: CallPush, ageMs: Long, message: RemoteMessage) {
        val now = System.currentTimeMillis()
        if (now - store.pushLateReported in 0 until DAY_MS) return
        store.pushLateReported = now
        val restricted = Build.VERSION.SDK_INT >= 28 && getSystemService(ActivityManager::class.java).isBackgroundRestricted
        val type = when (push) {
            is CallPush.Incoming -> "call"
            is CallPush.Mail -> "mail"
            is CallPush.Over -> "end"
        }
        Reports.add("push-late", "$type after $ageMs ms, priority ${message.priority} instead of ${message.originalPriority}, restricted $restricted")
    }

    private fun ring(push: CallPush.Incoming, rules: CallRules, ageMs: Long) {
        val call = RingingCall(
            push.callId, push.channel, rules.nameOf(push.from), SystemClock.elapsedRealtime() + CallPush.ringMillis(ageMs), push.from,
        )
        if (rules.mayRing(push.from)) Ringing.push(applicationContext, call) else Ringing.decline(call)
    }

    private companion object { const val DAY_MS = 24 * 3600 * 1000L }
}
