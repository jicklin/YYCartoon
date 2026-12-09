package com.yoyo.yycartoon

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale

class SpeechCoach(context: Context, private val onReady: (Boolean) -> Unit) {
    private var textToSpeech: TextToSpeech? = null
    private var ready = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val applicationContext = context.applicationContext

    init {
        textToSpeech = TextToSpeech(applicationContext) { status ->
            mainHandler.post {
                val engine = textToSpeech ?: return@post
                ready = status == TextToSpeech.SUCCESS && engine.setLanguage(Locale.CHINA) >= 0
                onReady(ready)
            }
        }
    }

    fun speak(text: String) {
        if (!ready) return
        textToSpeech?.setSpeechRate(0.92f)
        textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, text)
    }

    fun stop() {
        textToSpeech?.stop()
    }

    fun shutdown() {
        ready = false
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
    }

}
