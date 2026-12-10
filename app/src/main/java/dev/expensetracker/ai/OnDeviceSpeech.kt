package dev.expensetracker.ai

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Speech to text with the phone's ON-DEVICE recognizer only (Android 12+). There is deliberately no
 * fallback to the online recognizer: what is said never leaves the phone.
 */
class OnDeviceSpeech(private val context: Context) {
    interface Listener {
        fun onPartial(text: String)
        fun onResult(text: String)
        /** [needsModel] = the offline speech model for the language isn't on the phone yet. */
        fun onError(message: String, needsModel: Boolean)
        fun onListening(on: Boolean)
    }

    private var recognizer: SpeechRecognizer? = null

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    }

    fun start(listener: Listener) {
        if (!isAvailable(context)) {
            listener.onError("Offline speech recognition isn't available on this phone.", false)
            return
        }
        stop()
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listener.onListening(true)
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = listener.onListening(false)
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle?) {
                first(partialResults)?.let(listener::onPartial)
            }
            override fun onResults(results: Bundle?) {
                listener.onListening(false)
                val text = first(results)
                if (text.isNullOrBlank()) listener.onError("I didn't catch that. Tap the mic and try again.", false)
                else listener.onResult(text)
            }
            override fun onError(error: Int) {
                listener.onListening(false)
                Log.w(TAG, "speech error $error")
                val needsModel = error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                listener.onError(
                    when {
                        needsModel -> "The offline English speech model isn't on this phone yet."
                        error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "I didn't catch that. Tap the mic and try again."
                        error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "The app needs microphone permission."
                        else -> "Speech recognition stopped (error $error). Try again."
                    },
                    needsModel,
                )
            }
        })
        r.startListening(intent())
    }

    fun stop() {
        recognizer?.let { runCatching { it.cancel() }; it.destroy() }
        recognizer = null
    }

    /** Asks the phone to download the offline speech model (Android 13+). */
    fun downloadModel(): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !isAvailable(context)) return false
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        return try {
            r.triggerModelDownload(intent())
            true
        } catch (e: Throwable) {
            Log.w(TAG, "model download failed", e)
            false
        } finally {
            r.destroy()
        }
    }

    private fun first(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    companion object {
        private const val TAG = "ExpenseTracker.Voice"
        const val LANGUAGE = "en-IN"

        fun isAvailable(context: Context): Boolean =
            Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }
}
