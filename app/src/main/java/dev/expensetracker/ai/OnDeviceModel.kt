package dev.expensetracker.ai

import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import dev.expensetracker.data.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Whether the phone's on-device model (Gemini Nano, via Android AICore) can be used. */
enum class AiStatus(val label: String) {
    CHECKING("Checking…"),
    READY("Ready (runs on this phone)"),
    DOWNLOADABLE("Model not downloaded yet"),
    DOWNLOADING("Downloading the model…"),
    UNAVAILABLE("Not available on this phone"),
}

/**
 * Gemini Nano through the ML Kit GenAI Prompt API. Everything runs on the phone; nothing is sent
 * over the network. Android only allows it while the app is in the foreground.
 */
object OnDeviceModel {
    private const val TAG = "ExpenseTracker.AI"

    private val _status = MutableStateFlow(AiStatus.CHECKING)
    val status: StateFlow<AiStatus> = _status.asStateFlow()

    /** How long the last answer took (ms), shown in Settings. */
    private val _lastMillis = MutableStateFlow<Long?>(null)
    val lastMillis: StateFlow<Long?> = _lastMillis.asStateFlow()

    /** The last error, shown in Settings so a failure on a phone can be told apart from "no answer". */
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Download progress while the model downloads: bytes so far and the total (0 = not known yet). */
    data class Download(val bytes: Long, val total: Long)
    private val _download = MutableStateFlow<Download?>(null)
    val download: StateFlow<Download?> = _download.asStateFlow()

    /** The model's name (e.g. its Gemini Nano version) as AICore reports it. */
    data class ModelInfo(val name: String, val since: Long, val previous: String, val bytes: Long)
    private val _info = MutableStateFlow<ModelInfo?>(null)
    val info: StateFlow<ModelInfo?> = _info.asStateFlow()

    /** Where the model's name and size are remembered; set when the app starts. */
    var settings: Settings? = null
        set(v) {
            field = v
            v?.aiModelName?.let { _info.value = ModelInfo(it, v.aiModelSince, v.aiModelPrevious, v.aiModelBytes) }
        }

    private var downloading = false
    private var model: GenerativeModel? = null
    private val lock = Mutex()

    private fun client(): GenerativeModel = model ?: Generation.getClient().also { model = it }

    /** Asks AICore whether the model is there. Never throws. */
    suspend fun refresh(): AiStatus {
        val s = try {
            when (client().checkStatus()) {
                FeatureStatus.AVAILABLE -> AiStatus.READY
                FeatureStatus.DOWNLOADABLE -> AiStatus.DOWNLOADABLE
                FeatureStatus.DOWNLOADING -> AiStatus.DOWNLOADING
                else -> AiStatus.UNAVAILABLE
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "status check failed", e)
            _lastError.value = e.message ?: e.javaClass.simpleName
            AiStatus.UNAVAILABLE
        }
        _status.value = s
        if (s == AiStatus.READY) recordModel()
        return s
    }

    /** Notes the model's name; when it differs from last time, AICore updated the model. */
    private suspend fun recordModel() {
        val name = try {
            client().getBaseModelName()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "model name failed", e)
            return
        }.ifBlank { return }
        val st = settings ?: return
        if (st.aiModelName != name) {
            if (st.aiModelName != null) st.aiModelPrevious = st.aiModelName!!
            st.aiModelName = name
            st.aiModelSince = System.currentTimeMillis()
            Log.i(TAG, "model is now $name")
        }
        _info.value = ModelInfo(name, st.aiModelSince, st.aiModelPrevious, st.aiModelBytes)
    }

    /**
     * Downloads the model (AICore does the work; it can take a few minutes), with progress in
     * [download]. Also used to follow a download already running, so its progress shows.
     */
    suspend fun download() {
        if (downloading) return
        downloading = true
        var total = 0L
        try {
            _status.value = AiStatus.DOWNLOADING
            _download.value = Download(0, 0)
            client().download().collect { d ->
                when (d) {
                    is DownloadStatus.DownloadStarted -> {
                        total = d.bytesToDownload
                        _download.value = Download(0, total)
                    }
                    is DownloadStatus.DownloadProgress -> _download.value = Download(d.totalBytesDownloaded, total)
                    is DownloadStatus.DownloadFailed -> {
                        Log.w(TAG, "download failed", d.e)
                        _lastError.value = d.e.message
                    }
                    else -> {
                        // Completed.
                        val size = maxOf(total, _download.value?.bytes ?: 0)
                        if (size > 0) settings?.aiModelBytes = size
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "download failed", e)
            _lastError.value = e.message ?: e.javaClass.simpleName
        } finally {
            downloading = false
            _download.value = null
        }
        refresh()
    }

    /** One answer from the model, or null when it can't run now (not ready, busy, background, quota). */
    suspend fun ask(prompt: String): String? = lock.withLock {
        if (_status.value != AiStatus.READY && refresh() != AiStatus.READY) return null
        val started = System.currentTimeMillis()
        try {
            val response = client().generateContent(prompt)
            _lastMillis.value = System.currentTimeMillis() - started
            _lastError.value = null
            response.candidates.firstOrNull()?.text
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "generate failed", e)
            _lastError.value = e.message ?: e.javaClass.simpleName
            null
        }
    }
}
