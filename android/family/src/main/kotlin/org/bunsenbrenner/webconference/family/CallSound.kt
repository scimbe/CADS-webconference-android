package org.bunsenbrenner.webconference.family

import android.app.Activity
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * So that a grown-up hears the other side: on some phones a call comes out of the earpiece, or at a media volume that
 * somebody turned down long ago, while the volume keys change another one. Once per call; whoever turns it down then, is
 * left alone. A child's tablet keeps what its home page has set.
 */
object CallSound {
    private val LOOK_MS = longArrayOf(1_500, 4_000, 9_000) // the web view opens microphone and speaker some time after the page
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var running = false
    /** Stream to its volume before and the one set here. */
    private val raised = HashMap<Int, Pair<Int, Int>>()
    private var movedToSpeaker = false

    /** The volume to set, or null if it is loud enough. */
    fun louder(now: Int, max: Int): Int? = (max * 2 / 3).takeIf { now < it }

    /** Call it whenever a call may have started or ended. */
    fun sync(activity: Activity) {
        if (Ringing.inCall == running) return
        running = Ringing.inCall
        main.removeCallbacksAndMessages(null)
        if (!running) { putBack(activity); return }
        if (!FamilyStore(activity).rules.kid) LOOK_MS.forEach { main.postDelayed({ runCatching { look(activity) } }, it) }
    }

    @Suppress("DEPRECATION") // isSpeakerphoneOn, before Android 12
    private fun look(activity: Activity) {
        val audio = activity.getSystemService(AudioManager::class.java)
        val asCall = audio.mode == AudioManager.MODE_IN_COMMUNICATION
        val onTheEars = KidRing.onTheEars(audio)
        if (asCall && !onTheEars) toSpeaker(audio)
        val stream = if (asCall) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        activity.volumeControlStream = stream
        val now = audio.getStreamVolume(stream)
        val max = audio.getStreamMaxVolume(stream)
        if (!onTheEars && stream !in raised) louder(now, max)?.let {
            raised[stream] = now to it
            audio.setStreamVolume(stream, it, 0)
        }
        val device = if (Build.VERSION.SDK_INT >= 31) audio.communicationDevice?.type else null
        Reports.note("call sound: mode ${audio.mode}, volume $now of $max, now ${audio.getStreamVolume(stream)}, device $device, on the ears $onTheEars")
    }

    @Suppress("DEPRECATION")
    private fun toSpeaker(audio: AudioManager) {
        if (Build.VERSION.SDK_INT >= 31) {
            if (audio.communicationDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) return
            val speaker = audio.availableCommunicationDevices.find { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return
            movedToSpeaker = audio.setCommunicationDevice(speaker)
        } else if (!audio.isSpeakerphoneOn) {
            audio.isSpeakerphoneOn = true
            movedToSpeaker = true
        }
    }

    @Suppress("DEPRECATION")
    private fun putBack(activity: Activity) {
        val audio = activity.getSystemService(AudioManager::class.java)
        raised.forEach { (stream, level) ->
            runCatching { if (audio.getStreamVolume(stream) == level.second) audio.setStreamVolume(stream, level.first, 0) }
        }
        raised.clear()
        if (movedToSpeaker) runCatching {
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else audio.isSpeakerphoneOn = false
        }
        movedToSpeaker = false
        activity.volumeControlStream = AudioManager.USE_DEFAULT_STREAM_TYPE
    }
}
