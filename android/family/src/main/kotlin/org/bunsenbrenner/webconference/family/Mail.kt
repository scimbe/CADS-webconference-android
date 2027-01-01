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
    private const val CHANNEL = "messages"
    private const val NOTIFICATION = 2

    fun arrived(context: Context, push: CallPush.Mail, rules: CallRules) {
        if (Ringing.pageVisible || !rules.mayTell(push)) return // the page on the screen shows it itself
        Cards.arrived(context, push, rules) { tell(context, push.from, rules) }
    }

    private fun tell(context: Context, from: String, rules: CallRules) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH),
        )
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
    }

    /** The page is on the screen now and shows what is new. */
    fun seen(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.activeNotifications.filter { it.id == NOTIFICATION }.forEach { manager.cancel(it.tag, it.id) }
    }
}
