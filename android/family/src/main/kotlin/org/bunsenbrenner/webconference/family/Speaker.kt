package org.bunsenbrenner.webconference.family

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Reads a message aloud for a child, only with a German voice on this device: no word of it goes over the network. */
class Speaker(private val context: Context) {
    private val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val audio = context.getSystemService(AudioManager::class.java)
    /** A story that is playing gets quieter meanwhile. */
    private val quieter = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(use).build()
    private var engine: TextToSpeech? = null
    private var ready = false

    /** Runs [yes] on the main thread if there is such a voice. */
    fun ask(yes: () -> Unit) {
        if (ready) { yes(); return }
        if (engine != null) return
        var mine: TextToSpeech? = null
        mine = TextToSpeech(context.applicationContext) { status ->
            val it = mine
            if (status != TextToSpeech.SUCCESS || it == null || it !== engine) return@TextToSpeech
            val voice = runCatching {
                it.voices.filter { v ->
                    v.locale.language == Locale.GERMAN.language && !v.isNetworkConnectionRequired &&
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features
                }.maxByOrNull { v -> v.quality }
            }.getOrNull() ?: return@TextToSpeech
            if (it.setVoice(voice) != TextToSpeech.SUCCESS) return@TextToSpeech
            it.setAudioAttributes(use)
            it.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) { audio.abandonAudioFocusRequest(quieter) }
                @Deprecated("Deprecated in Java") override fun onError(id: String) { audio.abandonAudioFocusRequest(quieter) }
            })
            ready = true
            yes()
        }
        engine = mine
    }

    /** Empty: be quiet. */
    fun say(text: String) {
        val it = engine?.takeIf { ready } ?: return
        it.stop()
        audio.abandonAudioFocusRequest(quieter)
        if (text.isBlank()) return
        audio.requestAudioFocus(quieter)
        it.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH, null, "card")
    }

    fun close() {
        say("")
        engine?.shutdown()
        engine = null
        ready = false
    }
}
