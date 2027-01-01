package org.bunsenbrenner.webconference.family

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri

/**
 * A child's tablet always rings aloud: like an alarm clock, so that a muted ringer does not matter, with a tone of its
 * own, because tablets without a phone may have no ringtone at all, and at full volume, which is put back afterwards.
 */
object KidRing {
    const val CHANNEL = "incoming_calls_kid_2"
    val use: AudioAttributes by lazy {
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    }

    private const val STREAM = AudioManager.STREAM_ALARM
    private val ON_THE_EARS = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* TYPE_BLE_HEADSET, API 31 */,
    )

    /** By name: the channel keeps this address for good, and the number of a resource may change with every build. */
    fun tone(context: Context): Uri =
        Uri.parse("android.resource://${context.packageName}/raw/${context.resources.getResourceEntryName(R.raw.kid_ring)}")

    /** Not at full volume into a child's ears. */
    fun level(max: Int, onTheEars: Boolean) = if (onTheEars) (max * 2 / 5).coerceAtLeast(1) else max

    fun onTheEars(audio: AudioManager) = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in ON_THE_EARS }

    fun louder(context: Context) = with(context.getSystemService(AudioManager::class.java)) {
        val store = FamilyStore(context)
        // Kept on disk: if the process dies while it rings, the next start still knows the old volume.
        if (store.volumeBefore < 0) store.volumeBefore = getStreamVolume(STREAM)
        runCatching { setStreamVolume(STREAM, level(getStreamMaxVolume(STREAM), onTheEars(this)), 0) }
        Unit
    }

    fun restore(context: Context) {
        val store = FamilyStore(context)
        val before = store.volumeBefore
        if (before < 0) return
        store.volumeBefore = -1
        runCatching { context.getSystemService(AudioManager::class.java).setStreamVolume(STREAM, before, 0) }
    }
}
