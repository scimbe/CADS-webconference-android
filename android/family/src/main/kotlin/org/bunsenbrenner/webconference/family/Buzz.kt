package org.bunsenbrenner.webconference.family

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * A ringing phone vibrates until somebody answers. The notification's own vibration is not enough: it is missing while
 * the app is on the screen, and on many phones "vibrate while ringing" is off. Silent stays silent.
 */
object Buzz {
    private const val ON_MS = 700L
    private const val OFF_MS = 1_000L

    /** Of limited length: Android may freeze the app before it could switch an endless one off. */
    fun pattern(millis: Long): LongArray =
        LongArray((millis / (ON_MS + OFF_MS)).toInt().coerceIn(0, 40) * 2) { if (it == 0) 0 else if (it % 2 == 0) OFF_MS else ON_MS }

    @Suppress("DEPRECATION") // the replacements need Android 12 and 13
    fun start(context: Context, millis: Long) {
        val timings = pattern(millis)
        if (timings.isEmpty() || FamilyStore(context).rules.kid) return
        if (context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT) return
        if (context.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return
        // As an alarm: Android ignores any other kind from an app that is not on the screen, or if it is off for calls.
        val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        runCatching { context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(timings, -1), use) }
    }

    fun stop(context: Context) { runCatching { context.getSystemService(Vibrator::class.java)?.cancel() } }
}
