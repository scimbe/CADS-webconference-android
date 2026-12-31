package org.bunsenbrenner.webconference.family

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps a call alive while something else is on the screen: without it Android takes microphone and camera away, and
 * there would be no way back to the call and none to end it. Its notification offers both.
 */
class OngoingCall : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == HANG_UP) { hangUp(); return START_NOT_STICKY }
        if (!Ringing.inCall) { stopSelf(); return START_NOT_STICKY }
        var types = 0
        if (Build.VERSION.SDK_INT >= 30) {
            if (granted(Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (granted(Manifest.permission.CAMERA)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        // Refused if the app is not on the screen, or without permissions: the call goes on as it would without this.
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION, notification(), types) }
            .onFailure { Log.w("Familienruf", "call not kept in the background", it); stopSelf() }
        return START_NOT_STICKY
    }

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hangUp() {
        val page = Ringing.page
        if (page == null || !Ringing.inCall) { stopSelf(); return }
        page.click("btn-hangup")
        // The button does nothing while the page changes its way of connecting. Leaving the page ends the call as well.
        Handler(Looper.getMainLooper()).postDelayed({ if (Ringing.inCall) Ringing.page?.leaveCall() }, HANG_UP_MS)
    }

    private fun notification() = run {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_ongoing), NotificationManager.IMPORTANCE_LOW),
        )
        val fixed = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        // An own action: arrivedBy() in MainActivity must not take it for the child opening the app.
        val back = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java).setAction(BACK)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), fixed,
        )
        val end = PendingIntent.getService(this, 4, Intent(this, OngoingCall::class.java).setAction(HANG_UP), fixed)
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentText(getString(R.string.ongoing_back))
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(Person.Builder().setName(getString(R.string.ongoing_title)).build(), end))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(back)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL = "ongoing_call"
        private const val NOTIFICATION = 3
        private const val HANG_UP = "hangUp"
        private const val BACK = "backToCall"
        private const val HANG_UP_MS = 3_000L

        /** Call it when a call starts or ends, and whenever the app comes to the screen. */
        fun sync(context: Context, visible: Boolean) {
            val service = Intent(context, OngoingCall::class.java)
            if (!Ringing.inCall) context.stopService(service)
            // Not startForegroundService(): a call that ends at once would crash the app with it.
            else if (visible) runCatching { context.startService(service) }
        }
    }
}
