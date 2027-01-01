package org.bunsenbrenner.webconference.family

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import org.json.JSONObject

/** A call this device is ringing for. [channel] is null if only the web page reported it. */
data class RingingCall(val id: String, val channel: String?, val name: String, val until: Long, val from: String = "") {
    val remaining get() = until - SystemClock.elapsedRealtime()

    /** For the bridge. [unanswered]: nobody turned it down, so it counts as a missed call. */
    fun declined(unanswered: Boolean): JSONObject =
        JSONObject().put("channel", channel).apply { if (unanswered) put("unanswered", true) }

    fun into(intent: Intent): Intent =
        intent.putExtra("id", id).putExtra("channel", channel).putExtra("name", name).putExtra("until", until)
            .putExtra("from", from)

    companion object {
        const val FROM_PAGE = "page"

        fun from(intent: Intent): RingingCall? {
            val id = intent.getStringExtra("id") ?: return null
            return RingingCall(
                id, intent.getStringExtra("channel"), intent.getStringExtra("name").orEmpty(), intent.getLongExtra("until", 0),
                intent.getStringExtra("from").orEmpty(),
            )
        }
    }
}

/** The open web page, as far as ringing is concerned. Implemented by [MainActivity]. */
interface CallPage {
    fun send(message: JSONObject)
    fun sendDevice(token: String)
    fun click(buttonId: String)
    fun leaveCall()
    fun showOverLockScreen()
    fun keepAwake()
}

/**
 * Decides whether, where and how long this device rings. A call can arrive twice: as a push and as the web page's own
 * ringing card. The page rings itself while it is on screen; in every other case the call notification does, which
 * the system turns into [IncomingCallActivity] on a locked device. Main thread only.
 */
object Ringing {
    /** Marks that the answered call covers something else, which kids' mode returns to afterwards. */
    const val FROM_ELSEWHERE = "fromElsewhere"
    private const val CHANNEL = "incoming_calls_ring"
    private const val NOTIFICATION = 1
    private const val PAGE_HEAD_START_MS = 4_000L
    private const val PAGE_CARD_MS = 45_000L // INCOMING_CARD_TIMEOUT_MS in the web client's dialer.js
    private const val SAME_PERSON_MS = 15_000L
    private const val ANSWER_VALID_MS = 60_000L
    private const val REMEMBERED_CALLS = 20

    var page: CallPage? = null
    var inCall = false
        set(value) {
            if (value != field) { callStart = SystemClock.elapsedRealtime(); callWith = "" }
            field = value
        }
    /** Who the running call is with, as far as the page has said, and since when it runs. */
    var callWith = ""
    private var callStart = 0L
    /** Closes the call screen when the ringing stops. */
    var onOver: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val over = ArrayDeque<String>()
    private var shown: RingingCall? = null
    private var player: MediaPlayer? = null
    var pageVisible = false
        private set
    /** What the page's own ringing card shows. */
    private var pageCall: RingingCall? = null
    private val pageRinging get() = pageCall != null
    private var answer: RingingCall? = null
    private var answerUntil = 0L

    val rings get() = shown != null || pageRinging

    /** Nothing that an update would interrupt. */
    val quiet get() = !inCall && !rings && answered == null && KidTablet.page == "idle"

    /** The call the user just answered and the page has not joined yet. */
    val answered get() = answer?.takeIf { SystemClock.elapsedRealtime() < answerUntil }

    fun push(context: Context, call: RingingCall, pageHadItsChance: Boolean = false) {
        if (call.id in over || call.remaining <= 0 || answered?.channel == call.channel) return
        // Harmless if this is a late push for the very call we are in: the bridge ignores declines after the answer.
        if (inCall && call.from.isNotEmpty() && call.from.equals(callWith, ignoreCase = true) &&
            SystemClock.elapsedRealtime() - callStart > SAME_PERSON_MS
        ) {
            // Whoever is calling is no longer in this call, only this device has not noticed yet.
            Reports.add("call-replaced", "the same person calls again after ${(SystemClock.elapsedRealtime() - callStart) / 1000} s")
            inCall = false
            page?.leaveCall()
        }
        if (inCall) { decline(call, unanswered = true); return }
        if (pageVisible) {
            if (pageRinging) return
            if (!pageHadItsChance) {
                main.postDelayed({ push(context, call, true) }, PAGE_HEAD_START_MS)
                return
            }
        }
        show(context, call)
    }

    fun pushOver(context: Context, callId: String) {
        remember(callId)
        if (shown?.id == callId) { hide(context); return }
        // Android may have ended the process that rang; its notification, volume and call screen are still there.
        NotificationManagerCompat.from(context).cancel(callId, NOTIFICATION)
        if (!rings && ringing(context).none { it.tag != callId }) { KidRing.restore(context); onOver?.invoke() }
    }

    fun pageRings(context: Context, name: String, from: String) {
        if (answered != null) return // the page is about to accept it by itself
        val call = RingingCall(RingingCall.FROM_PAGE, null, name, SystemClock.elapsedRealtime() + PAGE_CARD_MS, from)
        pageCall = call
        if (pageVisible) {
            hide(context)
            ringInApp(context)
        } else if (shown == null) {
            show(context, call)
        }
        KidTablet.changed(context)
    }

    /** The page's card closed: answered, declined, cancelled or timed out. */
    fun pageStopped(context: Context) {
        if (!pageRinging) return
        pageCall = null
        hide(context)
    }

    /** The page is (re)loading. That says nothing about a call that only a push has announced so far. */
    fun pageLeft(context: Context) {
        pageCall = null
        silence(context)
        if (shown?.id == RingingCall.FROM_PAGE) hide(context)
    }

    fun pageVisible(context: Context, visible: Boolean) {
        pageVisible = visible
        val call = pageCall ?: return
        if (visible) { hide(context); ringInApp(context) }
        // Left while it rings: the page's buttons are out of reach. If nothing can be shown, the tone at least goes on.
        else if (call.remaining > 0 && mayShow(context)) { silence(context); show(context, call) }
    }

    fun accept(context: Context, call: RingingCall) {
        remember(call.id)
        page?.showOverLockScreen()
        if (call.id == RingingCall.FROM_PAGE) page?.click("btn-accept")
        else {
            answer = call
            answerUntil = SystemClock.elapsedRealtime() + ANSWER_VALID_MS
            sendAnswer()
        }
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(FROM_ELSEWHERE, !pageVisible),
        )
        hide(context)
    }

    /** Also when the page says hello: it may have loaded, or signed in again, only after the user answered. */
    fun sendAnswer() {
        answered?.let { page?.send(JSONObject().put("type", "accept").put("channel", it.channel)) }
    }

    fun answerDone() { answer = null }

    fun reject(context: Context, call: RingingCall, done: () -> Unit = {}) {
        remember(call.id)
        hide(context)
        if (call.id == RingingCall.FROM_PAGE) { page?.click("btn-decline"); done(); return }
        page?.send(JSONObject().put("type", "dismiss").put("channel", call.channel))
        decline(call, done = done)
    }

    /** Tells the caller right away. With an expired login this fails and the caller rings until the call times out. */
    fun decline(call: RingingCall, unanswered: Boolean = false, done: () -> Unit = {}) {
        val cookie = CookieManager.getInstance().getCookie(Origins.START_URL)
        thread {
            runCatching {
                val http = URL("${Origins.APP_ORIGIN}/api/decline").openConnection() as HttpURLConnection
                http.instanceFollowRedirects = false
                http.connectTimeout = 4_000
                http.readTimeout = 4_000
                http.doOutput = true
                http.setRequestProperty("Content-Type", "application/json")
                http.setRequestProperty("Cookie", cookie.orEmpty())
                http.outputStream.use { it.write(call.declined(unanswered).toString().toByteArray()) }
                http.responseCode
                http.disconnect()
            }
            done()
        }
    }

    private fun remember(callId: String) {
        if (callId == RingingCall.FROM_PAGE) return
        over.addLast(callId)
        if (over.size > REMEMBERED_CALLS) over.removeAt(0)
    }

    /** Also those of an earlier process. The tag is the call's id. */
    private fun ringing(context: Context) =
        context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.id == NOTIFICATION }

    private fun clear(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        shown?.let { manager.cancel(it.id, NOTIFICATION) } // one just posted may not be listed yet
        ringing(context).forEach { manager.cancel(it.tag, NOTIFICATION) }
    }

    /** Not if notifications, or only those for calls, are switched off. */
    fun mayShow(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        val channel = manager.getNotificationChannel(if (FamilyStore(context).rules.kid) KidRing.CHANNEL else CHANNEL)
        return manager.areNotificationsEnabled() && channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun hide(context: Context) {
        clear(context)
        shown = null
        silence(context)
        onOver?.invoke()
        KidTablet.changed(context)
    }

    private fun silence(context: Context) {
        player?.run { runCatching { stop() }; release() }
        player = null
        if (shown == null) Buzz.stop(context) // a page that loads again does not end a call that only a push has announced
        if (shown == null) KidRing.restore(context)
    }

    private fun show(context: Context, call: RingingCall) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (shown?.id != call.id) clear(context)
        shown = call
        val kid = FamilyStore(context).rules.kid
        createChannel(context, kid)
        if (kid) KidRing.louder(context)
        val screen = Intent(context, IncomingCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val open = activity(context, 0, call.into(Intent(screen)))
        val accept = activity(context, 1, call.into(Intent(screen)).putExtra(IncomingCallActivity.ACCEPT, true))
        val decline = PendingIntent.getBroadcast(
            context, 2, call.into(Intent(context, DeclineReceiver::class.java)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val caller = Person.Builder().setName(call.name).setImportant(true).build()
        val notification = NotificationCompat.Builder(context, if (kid) KidRing.CHANNEL else CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(call.name)
            .setContentText(context.getString(R.string.incoming_title))
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, accept))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setOngoing(true)
            .setTimeoutAfter(call.remaining)
            .build()
        // The system repeats the ringtone until the notification goes away, even if this process is frozen or killed.
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        NotificationManagerCompat.from(context).notify(call.id, NOTIFICATION, notification)
        Buzz.start(context, call.remaining)
        KidTablet.changed(context)
        // On an unlocked device the system shows only a small notification, which a child does not understand.
        if (kid && Settings.canDrawOverlays(context)) context.startActivity(call.into(Intent(screen)))
        main.postDelayed({ if (shown === call) hide(context) }, call.remaining + 100)
    }

    private fun activity(context: Context, code: Int, intent: Intent) = PendingIntent.getActivity(
        context, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private val ringtoneUse = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()

    private fun createChannel(context: Context, kid: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel("incoming_calls") // silent channel of version 0.1.0
        manager.deleteNotificationChannel("incoming_calls_kid") // until 0.6.4, see KidRing.tone
        manager.createNotificationChannel(
            NotificationChannel(
                if (kid) KidRing.CHANNEL else CHANNEL,
                context.getString(if (kid) R.string.channel_calls_kid else R.string.channel_calls), NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                if (kid) setSound(KidRing.tone(context), KidRing.use)
                else setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), ringtoneUse)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1000, 1000)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    private fun ringInApp(context: Context) {
        if (player != null) return
        Buzz.start(context, pageCall?.remaining ?: 0)
        val kid = FamilyStore(context).rules.kid
        if (kid) KidRing.louder(context)
        // A device may have no ringtone set, or one it cannot play.
        val tones = listOfNotNull(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE).takeUnless { kid }, KidRing.tone(context))
        player = tones.firstNotNullOfOrNull { tone ->
            val next = MediaPlayer()
            runCatching {
                next.setAudioAttributes(if (kid) KidRing.use else ringtoneUse)
                next.setDataSource(context, tone)
                next.isLooping = true
                next.prepare()
                next.start()
                next
            }.onFailure { next.release() }.getOrNull()
        }
    }
}

/** The "decline" button of the call notification. */
class DeclineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val call = RingingCall.from(intent) ?: return
        val pending = goAsync()
        Ringing.reject(context.applicationContext, call) { pending.finish() }
    }
}
