package org.bunsenbrenner.webconference.family

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Calls nobody answered. The bridge says so (declined ones never count). Remembered until the web page reports that
 * somebody has seen them, because that page may not have been running. In kids' mode there is no notification: the page
 * marks the caller's picture and the tablet's home page is told.
 */
object Missed {
    const val CALL_BACK = "callBack"
    private const val CHANNEL = "missed_calls"
    private const val NOTIFICATION = 4

    @SuppressLint("MissingPermission") // asked for with areNotificationsEnabled, and runCatching takes the rest
    fun arrived(context: Context, from: String, at: Long, rules: CallRules) {
        if (!rules.mayRing(from)) return
        val store = FamilyStore(context)
        store.missed = store.missed + (from.lowercase() to at)
        Ringing.page?.send(message(store))
        if (rules.kid) { KidTablet.changed(context, "missed"); return }
        if (Ringing.pageVisible && !Ringing.inCall) return // the list on the screen shows it
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_missed), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val callBack = PendingIntent.getActivity(
            context, from.hashCode(),
            store.sign(Intent(context, MainActivity::class.java)).setAction(CALL_BACK)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(CALL_BACK, from),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val photo = rules.photoOf(from)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        runCatching { // the permission may be gone in between
            NotificationManagerCompat.from(context).notify(
                from.lowercase(), NOTIFICATION,
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_call)
                    .setLargeIcon(photo)
                    .setContentTitle(context.getString(R.string.missed_title, rules.nameOf(from)))
                    .setContentText(context.getString(R.string.missed_text))
                    .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
                    .setWhen(at).setShowWhen(true)
                    .setContentIntent(callBack)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    /** Also when the page says hello. */
    fun message(store: FamilyStore): JSONObject = JSONObject().put("type", "missed").put(
        "calls", JSONArray(store.missed.map { (from, at) -> JSONObject().put("from", from).put("at", at) }),
    )

    fun seen(context: Context, from: String) {
        val store = FamilyStore(context)
        store.missed = store.missed - from.lowercase()
        NotificationManagerCompat.from(context).cancel(from.lowercase(), NOTIFICATION)
    }

    /** Signed out: the next account must not see who called this one. */
    fun forget(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.id == NOTIFICATION }.forEach { manager.cancel(it.tag, it.id) }
    }
}
