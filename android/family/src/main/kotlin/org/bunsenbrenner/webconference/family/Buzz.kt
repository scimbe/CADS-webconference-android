package org.bunsenbrenner.webconference.family

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings

/**
 * A ringing phone vibrates until somebody answers. The notification's own vibration is not enough: it is missing while
 * the app is on the screen, and on many phones "vibrate while ringing" is off. Silent stays silent.
 */
object Buzz {
    private const val ON_MS = 700L
    private const val OFF_MS = 1_000L
    val MESSAGE = longArrayOf(0, 250, 150, 250)

    /** Of limited length: Android may freeze the app before it could switch an endless one off. */
    fun pattern(millis: Long): LongArray =
        LongArray((millis / (ON_MS + OFF_MS)).toInt().coerceIn(0, 40) * 2) { if (it == 0) 0 else if (it % 2 == 0) OFF_MS else ON_MS }

    fun start(context: Context, millis: Long) = vibrate(context, pattern(millis))

    /** For a new message: the page on the screen cannot do it by itself before somebody has touched it. */
    fun message(context: Context) = vibrate(context, MESSAGE)

    /** What keeps this device from vibrating, for the test button in the settings; null: nothing known. */
    fun heldBy(context: Context): String? = when {
        context.getSystemService(Vibrator::class.java)?.hasVibrator() != true -> "none"
        // Android's main switch. Not every version lets an app read it.
        runCatching { Settings.System.getInt(context.contentResolver, "vibrate_on", 1) }.getOrDefault(1) == 0 -> "off"
        // The owner's wish: this app comes before "do not disturb". Only total silence stops alarms as well. Asked before
        // the ringer, which can be reported as silent just because of it.
        disturb(context) == NotificationManager.INTERRUPTION_FILTER_NONE -> "dnd"
        disturb(context) > NotificationManager.INTERRUPTION_FILTER_ALL -> null
        context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_SILENT -> "silent"
        else -> null
    }

    private fun disturb(context: Context) = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter

    @Suppress("DEPRECATION") // the replacements need Android 12 and 13
    private fun vibrate(context: Context, timings: LongArray) {
        if (timings.isEmpty() || FamilyStore(context).rules.kid) return
        heldBy(context)?.let { Reports.note("no vibration: $it"); return }
        // As an alarm: Android ignores any other kind from an app that is not on the screen, or if it is off for calls.
        val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        runCatching { context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(timings, -1), use) }
            .onFailure { Reports.note("no vibration: $it") }
    }

    fun stop(context: Context) { runCatching { context.getSystemService(Vibrator::class.java)?.cancel() } }
}
