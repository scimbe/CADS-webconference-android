package org.bunsenbrenner.webconference.family

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** "Something new from Papa". What it is stays unknown here: only the web page can open it. */
object Mail {
    const val FROM = "mailFrom"
    private const val CHANNEL = "messages_2"
    private const val CHANNEL_BEFORE = "messages" // until 0.8.1, without vibration, which Android never changes afterwards
    private const val NOTIFICATION = 2

    fun arrived(context: Context, push: CallPush.Mail, rules: CallRules) {
        if (!rules.mayTell(push)) return
        if (Ringing.pageVisible) { // the page on the screen shows it itself
            if (!Ringing.inCall && buzzes(context)) Buzz.message(context)
            return
        }
        Cards.arrived(context, push, rules) { tell(context, push.from, rules) }
    }

    private fun tell(context: Context, from: String, rules: CallRules) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        createChannel(context)
        val open = PendingIntent.getActivity(
            context, from.hashCode(),
            FamilyStore(context).sign(Intent(context, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(FROM, from),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val photo = rules.photoOf(from)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        NotificationManagerCompat.from(context).notify(
            from, NOTIFICATION,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_message)
                .setLargeIcon(photo)
                .setContentTitle(rules.nameOf(from))
                .setContentText(context.getString(R.string.new_message))
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setSilent(rules.kid) // a child's tablet does not make noise at night
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
        if (buzzes(context)) Buzz.message(context)
    }

    /** Not if somebody has switched off messages, or their vibration, in Android's settings. */
    fun buzzes(context: Context): Boolean {
        createChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(CHANNEL) ?: return false
        return manager.areNotificationsEnabled() && channel.importance >= NotificationManager.IMPORTANCE_DEFAULT && channel.shouldVibrate()
    }

    private fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Whoever has switched messages off or down does not get them back by an update.
        val before = manager.getNotificationChannel(CHANNEL_BEFORE)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_messages), before?.importance ?: NotificationManager.IMPORTANCE_HIGH).apply {
                before?.let { setSound(it.sound, it.audioAttributes) }
                enableVibration(true)
                vibrationPattern = Buzz.MESSAGE
            },
        )
        if (before != null) manager.deleteNotificationChannel(CHANNEL_BEFORE)
    }

    /** The page is on the screen now and shows what is new. */
    fun seen(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.id == NOTIFICATION }.forEach { manager.cancel(it.tag, it.id) }
    }
}
