package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

// ============================================================================
// 1. DOMAIN MODELS & BILINGUAL LANGUAGE DETECTION LAYER
// ============================================================================

enum class JarvisLanguage(val code: String, val label: String) {
    AUTO("auto", "Auto (دری / EN)"),
    DARI("fa-AF", "دری (Dari)"),
    ENGLISH("en-US", "English")
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val isUser: Boolean,
    val language: JarvisLanguage,
    val isError: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)

data class JarvisUiState(
    val messages: List<ChatMessage> = emptyList(),
    val memories: List<String> = emptyList(),
    val pendingMemorySuggestion: String? = null,
    val selectedLanguage: JarvisLanguage = JarvisLanguage.AUTO,
    val isListening: Boolean = false,
    val isWakeWordActive: Boolean = false,
    val isSpeaking: Boolean = false,
    val isThinking: Boolean = false,
    val audioRmsDb: Float = 0f,
    val partialSpeechText: String = "",
    val speechErrorBanner: String? = null,
    val backendUrl: String = "",
    val apiAuthToken: String = "",
    val voiceEnabled: Boolean = true,
    val useNeuralCloudTts: Boolean = true,
    val voiceSpeed: Float = 1.0f,
    val showMemoryDialog: Boolean = false,
    val showSettingsDialog: Boolean = false,
    val statusText: String = "SYSTEM ONLINE"
)

object LanguageDetector {
    fun detect(text: String): JarvisLanguage {
        val persianChars = text.count { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' }
        val totalLetters = text.count { it.isLetter() }
        if (totalLetters == 0) return JarvisLanguage.ENGLISH
        return if (persianChars.toFloat() / totalLetters >= 0.25f) {
            JarvisLanguage.DARI
        } else {
            JarvisLanguage.ENGLISH
        }
    }
}

// ============================================================================
// 2. PERSISTENT MEMORY & CONVERSATION HISTORY REPOSITORY
// ============================================================================

class JarvisStorageRepository(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_core_storage_v2", Context.MODE_PRIVATE)

    fun loadMemories(): List<String> {
        val arr = JSONArray(prefs.getString("memories_list", "[]") ?: "[]")
        return List(arr.length()) { i -> arr.getString(i) }
    }

    fun saveMemory(fact: String) {
        val clean = fact.trim()
        if (clean.isBlank()) return
        val current = loadMemories().toMutableList()
        if (!current.contains(clean)) {
            current.add(0, clean)
            val arr = JSONArray().apply { current.forEach { put(it) } }
            prefs.edit().putString("memories_list", arr.toString()).apply()
        }
    }

    fun deleteMemory(fact: String) {
        val current = loadMemories().toMutableList().apply { remove(fact) }
        val arr = JSONArray().apply { current.forEach { put(it) } }
        prefs.edit().putString("memories_list", arr.toString()).apply()
    }

    fun loadConversationHistory(): List<ChatMessage> {
        val raw = prefs.getString("chat_history", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                ChatMessage(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    text = obj.getString("text"),
                    isUser = obj.getBoolean("isUser"),
                    language = JarvisLanguage.entries.find { it.code == obj.optString("lang") }
                        ?: JarvisLanguage.ENGLISH,
                    isError = obj.optBoolean("isError", false),
                    timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveConversationHistory(messages: List<ChatMessage>) {
        val arr = JSONArray()
        messages.takeLast(60).forEach { msg ->
            arr.put(JSONObject().apply {
                put("id", msg.id)
                put("text", msg.text)
                put("isUser", msg.isUser)
                put("lang", msg.language.code)
                put("isError", msg.isError)
                put("timestamp", msg.timestamp)
            })
        }
        prefs.edit().putString("chat_history", arr.toString()).apply()
    }

    fun clearConversationHistory() {
        prefs.edit().remove("chat_history").apply()
    }

    fun getBackendUrl(): String = prefs.getString("backend_url", "") ?: ""
    fun setBackendUrl(url: String) = prefs.edit().putString("backend_url", url.trim()).apply()

    fun getAuthToken(): String = prefs.getString("auth_token", "") ?: ""
    fun setAuthToken(token: String) = prefs.edit().putString("auth_token", token.trim()).apply()

    fun getVoiceSpeed(): Float = prefs.getFloat("voice_speed", 1.0f)
    fun setVoiceSpeed(speed: Float) = prefs.edit().putFloat("voice_speed", speed.coerceIn(0.6f, 1.5f)).apply()

    fun isVoiceEnabled(): Boolean = prefs.getBoolean("voice_enabled", true)
    fun setVoiceEnabled(enabled: Boolean) = prefs.edit().putBoolean("voice_enabled", enabled).apply()

    fun isCloudTtsEnabled(): Boolean = prefs.getBoolean("cloud_tts_enabled", true)
    fun setCloudTtsEnabled(enabled: Boolean) = prefs.edit().putBoolean("cloud_tts_enabled", enabled).apply()
}

// ============================================================================
// 3. SECURE BACKEND AI SERVICE LAYER (REAL LLM + NEURAL MALE TTS)
// ============================================================================

data class BrainResponse(
    val replyText: String,
    val suggestedMemory: String?,
    val audioBase64Mp3: String?,
    val isError: Boolean
)

class JarvisBackendClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun queryAiBrain(
        backendUrl: String,
        authToken: String,
        message: String,
        language: JarvisLanguage,
        history: List<ChatMessage>,
        memories: List<String>,
        requestCloudTts: Boolean,
        voiceSpeed: Float
    ): BrainResponse = withContext(Dispatchers.IO) {
        val explicitMemory = extractExplicitMemory(message)

        if (backendUrl.isBlank() || !backendUrl.startsWith("http")) {
            val errorMsg = if (language == JarvisLanguage.DARI) {
                "آدرس سرور امن هوش مصنوعی تنظیم نشده است. لطفاً در بخش تنظیمات (Settings) نشانی سرور J.A.R.V.I.S را وارد کنید."
            } else {
                "Secure AI backend URL is not configured. Please open Settings and enter your J.A.R.V.I.S backend endpoint."
            }
            return@withContext BrainResponse(errorMsg, explicitMemory, null, isError = true)
        }

        try {
            val payload = JSONObject().apply {
                put("message", message)
                put("language", language.code)
                put("requestNeuralTts", requestCloudTts)
                put("voiceSpeed", voiceSpeed)
                put("userMemories", JSONArray(memories))

                val historyArray = JSONArray()
                history.filter { !it.isError }.takeLast(14).forEach { msg ->
                    historyArray.put(JSONObject().apply {
                        put("role", if (msg.isUser) "user" else "assistant")
                        put("content", msg.text)
                    })
                }
                put("history", historyArray)
            }

            val reqBuilder = Request.Builder()
                .url(backendUrl)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

            if (authToken.isNotBlank()) {
                reqBuilder.addHeader("Authorization", "Bearer $authToken")
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = try {
                        JSONObject(rawBody).optString("detail", "HTTP ${response.code}")
                    } catch (_: Exception) {
                        "HTTP ${response.code}"
                    }
                    val errText = if (language == JarvisLanguage.DARI) {
                        "خطا در دریافت پاسخ از سرور هوش مصنوعی ($detail)."
                    } else {
                        "AI backend request failed ($detail)."
                    }
                    return@withContext BrainResponse(errText, explicitMemory, null, isError = true)
                }

                val json = JSONObject(rawBody)
                val reply = json.optString("reply").trim()
                if (reply.isBlank()) {
                    throw IllegalStateException("Empty reply field from backend")
                }

                val suggestedMem = json.optString("suggestedMemoryToSave")
                    .takeIf { it.isNotBlank() && it != "null" } ?: explicitMemory
                val audioB64 = json.optString("audioBase64")
                    .takeIf { it.isNotBlank() && it != "null" }

                BrainResponse(
                    replyText = reply,
                    suggestedMemory = suggestedMem,
                    audioBase64Mp3 = audioB64,
                    isError = false
                )
            }
        } catch (_: UnknownHostException) {
            val err = if (language == JarvisLanguage.DARI) {
                "اتصال به اینترنت برقرار نیست یا آدرس سرور یافت نشد. لطفاً اتصال شبکه را بررسی کنید."
            } else {
                "No internet connection or unreachable host. Please check your network connection."
            }
            BrainResponse(err, explicitMemory, null, isError = true)
        } catch (_: SocketTimeoutException) {
            val err = if (language == JarvisLanguage.DARI) {
                "زمان پاسخ‌گویی سرور به پایان رسید (Timeout). لطفاً دوباره تلاش کنید."
            } else {
                "The AI backend timed out while processing your request. Please try again."
            }
            BrainResponse(err, explicitMemory, null, isError = true)
        } catch (e: Exception) {
            val err = if (language == JarvisLanguage.DARI) {
                "خطای ارتباطی: ${e.localizedMessage ?: "خطای ناشناخته"}"
            } else {
                "Communication error: ${e.localizedMessage ?: "Unknown error"}"
            }
            BrainResponse(err, explicitMemory, null, isError = true)
        }
    }

    private fun extractExplicitMemory(input: String): String? {
        val lower = input.lowercase().trim()
        return when {
            lower.startsWith("remember that ") -> input.substring(14).trim()
            lower.startsWith("remember ") -> input.substring(9).trim()
            input.startsWith("به خاطر بسپار که ") -> input.removePrefix("به خاطر بسپار که ").trim()
            input.startsWith("به خاطر بسپار ") -> input.removePrefix("به خاطر بسپار ").trim()
            input.startsWith("یادداشت کن ") -> input.removePrefix("یادداشت کن ").trim()
            else -> null
        }
    }
}

// ============================================================================
// 4. VOICE RECOGNITION & NATURAL MALE VOICE ENGINE
// ============================================================================

class JarvisVoiceEngine(
    private val context: Context,
    private val onRmsChanged: (Float) -> Unit,
    private val onPartialSpeech: (String) -> Unit,
    private val onFinalSpeech: (String) -> Unit,
    private val onWakeWordTriggered: () -> Unit,
    private val onRecognitionError: (String?) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onSpeakingChanged: (Boolean) -> Unit
) {
    private var recognizer: SpeechRecognizer? = null
    private var nativeTts: TextToSpeech? = null
    private var mediaPlayer: MediaPlayer? = null
    private var ttsReady = false
    private var isWakeMode = false
    private var activeLang = JarvisLanguage.AUTO
    private var currentSpeed = 1.0f

    init {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(createRecognitionListener())
            }
        }

        nativeTts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                nativeTts?.setPitch(0.84f)
                nativeTts?.setSpeechRate(currentSpeed)
                nativeTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = onSpeakingChanged(true)
                    override fun onDone(utteranceId: String?) = onSpeakingChanged(false)
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = onSpeakingChanged(false)
                })
            }
        }
    }

    fun setSpeechSpeed(speed: Float) {
        currentSpeed = speed.coerceIn(0.6f, 1.5f)
        nativeTts?.setSpeechRate(currentSpeed)
    }

    fun startListening(language: JarvisLanguage, wakeWordOnly: Boolean) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onRecognitionError("Speech recognition service is unavailable on this device.")
            return
        }

        activeLang = language
        isWakeMode = wakeWordOnly
        onRecognitionError(null)

        val primaryLocale = when (language) {
            JarvisLanguage.DARI -> "fa-AF"
            JarvisLanguage.ENGLISH -> "en-US"
            JarvisLanguage.AUTO -> "fa-IR"
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, primaryLocale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, primaryLocale)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }

        try {
            stopSpeaking()
            recognizer?.startListening(intent)
            onListeningChanged(true)
        } catch (e: Exception) {
            onListeningChanged(false)
            onRecognitionError("Microphone initialization failed: ${e.localizedMessage}")
        }
    }

    fun stopListening() {
        isWakeMode = false
        try {
            recognizer?.stopListening()
        } catch (_: Exception) {
        }
        onListeningChanged(false)
        onRmsChanged(0f)
    }

    fun speakResponse(text: String, language: JarvisLanguage, neuralAudioBase64: String?) {
        stopSpeaking()
        if (!neuralAudioBase64.isNullOrBlank()) {
            val played = playNeuralMp3(neuralAudioBase64)
            if (played) return
        }
        speakWithNativeMaleTts(text, language)
    }

    private fun playNeuralMp3(base64Audio: String): Boolean {
        return try {
            val bytes = Base64.decode(base64Audio, Base64.DEFAULT)
            val tempFile = File(context.cacheDir, "jarvis_voice_${System.currentTimeMillis()}.mp3")
            FileOutputStream(tempFile).use { it.write(bytes) }

            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .build()
                )
                setDataSource(tempFile.absolutePath)
                setOnPreparedListener { mp ->
                    onSpeakingChanged(true)
                    mp.start()
                }
                setOnCompletionListener { mp ->
                    onSpeakingChanged(false)
                    mp.release()
                    tempFile.delete()
                }
                setOnErrorListener { mp, _, _ ->
                    onSpeakingChanged(false)
                    mp.release()
                    tempFile.delete()
                    true
                }
                prepareAsync()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun speakWithNativeMaleTts(text: String, language: JarvisLanguage) {
        if (!ttsReady || text.isBlank()) return

        val targetLocale = if (language == JarvisLanguage.DARI) Locale("fa", "IR") else Locale.UK
        val langResult = nativeTts?.setLanguage(targetLocale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            if (language == JarvisLanguage.DARI) {
                onRecognitionError("Dari TTS voice pack not installed locally. Enable Cloud Neural Voice in Settings.")
                return
            }
        }

        nativeTts?.voices?.filter { it.locale.language == targetLocale.language }
            ?.firstOrNull { voice ->
                voice.name.contains("male", ignoreCase = true) ||
                        voice.name.contains("-m-", ignoreCase = true) ||
                        voice.name.contains("rjs", ignoreCase = true)
            }?.let { nativeTts?.voice = it }

        nativeTts?.setPitch(0.84f)
        nativeTts?.setSpeechRate(currentSpeed)

        val cleanText = text
            .replace(Regex("[*#_`~>]"), "")
            .replace(Regex("\s+"), " ")
            .trim()

        nativeTts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    fun stopSpeaking() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) {
        } finally {
            mediaPlayer = null
        }

        try {
            nativeTts?.stop()
        } catch (_: Exception) {
        }
        onSpeakingChanged(false)
    }

    private fun createRecognitionListener() = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = onRecognitionError(null)
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) = onRmsChanged(rmsdB.coerceIn(0f, 12f))
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            onListeningChanged(false)
            onRmsChanged(0f)
        }

        override fun onError(error: Int) {
            onListeningChanged(false)
            onRmsChanged(0f)

            if (isWakeMode && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                startListening(activeLang, wakeWordOnly = true)
                return
            }

            val message = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error. Check microphone hardware."
                SpeechRecognizer.ERROR_CLIENT -> null
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "Network error during speech recognition."
                SpeechRecognizer.ERROR_NO_MATCH -> "Could not understand speech. Please speak clearly and try again."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech engine is busy. Please wait a moment."
                SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                else -> "Speech recognition error (code $error)."
            }
            if (message != null) {
                onRecognitionError(message)
            }
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val bestText = matches.firstOrNull().orEmpty()

            if (bestText.isBlank()) {
                if (isWakeMode) startListening(activeLang, wakeWordOnly = true)
                return
            }

            if (isWakeMode) {
                if (containsWakePhrase(bestText)) {
                    isWakeMode = false
                    onWakeWordTriggered()
                } else {
                    startListening(activeLang, wakeWordOnly = true)
                }
            } else {
                onFinalSpeech(bestText)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull().orEmpty()
            if (partial.isBlank()) return

            if (isWakeMode && containsWakePhrase(partial)) {
                isWakeMode = false
                recognizer?.stopListening()
                onWakeWordTriggered()
            } else if (!isWakeMode) {
                onPartialSpeech(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun containsWakePhrase(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("jarvis") || text.contains("جارویس") || text.contains("جارويس")
    }

    fun destroy() {
        stopSpeaking()
        recognizer?.destroy()
        nativeTts?.shutdown()
    }
}

// ============================================================================
// 5. PRESENTATION VIEWMODEL
// ============================================================================

class JarvisViewModel(context: Context) : ViewModel() {
    private val storage = JarvisStorageRepository(context)
    private val backendClient = JarvisBackendClient()

    private val initialMessages = storage.loadConversationHistory().ifEmpty {
        listOf(
            ChatMessage(
                text = "Good day. I am J.A.R.V.I.S. All bilingual voice and cognitive modules are standing by. How may I assist you?
روز بخیر. من جارویس هستم. سیستم‌های صوتی و هوشمند به زبان‌های دری و انگلیسی آماده خدمت‌رسانی است.",
                isUser = false,
                language = JarvisLanguage.ENGLISH
            )
        )
    }

    private val _uiState = MutableStateFlow(
        JarvisUiState(
            messages = initialMessages,
            memories = storage.loadMemories(),
            backendUrl = storage.getBackendUrl(),
            apiAuthToken = storage.getAuthToken(),
            voiceEnabled = storage.isVoiceEnabled(),
            useNeuralCloudTts = storage.isCloudTtsEnabled(),
            voiceSpeed = storage.getVoiceSpeed()
        )
    )
    val uiState: StateFlow<JarvisUiState> = _uiState.asStateFlow()

    val voiceEngine = JarvisVoiceEngine(
        context = context,
        onRmsChanged = { rms -> _uiState.update { it.copy(audioRmsDb = rms) } },
        onPartialSpeech = { partial -> _uiState.update { it.copy(partialSpeechText = partial) } },
        onFinalSpeech = { finalText ->
            _uiState.update { it.copy(partialSpeechText = "", isListening = false) }
            sendMessage(finalText)
        },
        onWakeWordTriggered = {
            _uiState.update { it.copy(statusText = "WAKE PHRASE RECOGNIZED") }
            startActiveListening()
        },
        onRecognitionError = { err ->
            _uiState.update { it.copy(speechErrorBanner = err) }
        },
        onListeningChanged = { listening ->
            _uiState.update {
                it.copy(
                    isListening = listening,
                    statusText = when {
                        listening && it.isWakeWordActive -> "STANDBY: 'HEY JARVIS'..."
                        listening -> "RECEIVING AUDIO..."
                        else -> "SYSTEM ONLINE"
                    }
                )
            }
        },
        onSpeakingChanged = { speaking ->
            _uiState.update {
                it.copy(
                    isSpeaking = speaking,
                    statusText = if (speaking) "VOCALIZING..." else "SYSTEM ONLINE"
                )
            }
            if (!speaking && _uiState.value.isWakeWordActive) {
                voiceEngine.startListening(_uiState.value.selectedLanguage, wakeWordOnly = true)
            }
        }
    ).apply {
        setSpeechSpeed(storage.getVoiceSpeed())
    }

    fun startActiveListening() {
        _uiState.update { it.copy(isWakeWordActive = false, speechErrorBanner = null) }
        voiceEngine.startListening(_uiState.value.selectedLanguage, wakeWordOnly = false)
    }

    fun toggleWakeWordMode() {
        val enable = !_uiState.value.isWakeWordActive
        _uiState.update { it.copy(isWakeWordActive = enable, speechErrorBanner = null) }
        if (enable) {
            voiceEngine.startListening(_uiState.value.selectedLanguage, wakeWordOnly = true)
        } else {
            voiceEngine.stopListening()
        }
    }

    fun stopSpeakingOnly() {
        voiceEngine.stopSpeaking()
    }

    fun stopAllVoiceActivity() {
        _uiState.update { it.copy(isWakeWordActive = false, partialSpeechText = "") }
        voiceEngine.stopListening()
        voiceEngine.stopSpeaking()
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isBlank()) return

        val detectedLang = when (_uiState.value.selectedLanguage) {
            JarvisLanguage.AUTO -> LanguageDetector.detect(text)
            else -> _uiState.value.selectedLanguage
        }

        val userMsg = ChatMessage(text = text, isUser = true, language = detectedLang)
        val updatedWithUser = _uiState.value.messages + userMsg
        storage.saveConversationHistory(updatedWithUser)

        _uiState.update {
            it.copy(
                messages = updatedWithUser,
                isThinking = true,
                speechErrorBanner = null,
                statusText = "ANALYZING REQUEST..."
            )
        }

        viewModelScope.launch {
            val result = backendClient.queryAiBrain(
                backendUrl = _uiState.value.backendUrl,
                authToken = _uiState.value.apiAuthToken,
                message = text,
                language = detectedLang,
                history = updatedWithUser,
                memories = _uiState.value.memories,
                requestCloudTts = _uiState.value.voiceEnabled && _uiState.value.useNeuralCloudTts,
                voiceSpeed = _uiState.value.voiceSpeed
            )

            val aiMsg = ChatMessage(
                text = result.replyText,
                isUser = false,
                language = detectedLang,
                isError = result.isError
            )
            val finalMessages = _uiState.value.messages + aiMsg
            storage.saveConversationHistory(finalMessages)

            _uiState.update {
                it.copy(
                    messages = finalMessages,
                    isThinking = false,
                    pendingMemorySuggestion = result.suggestedMemory,
                    statusText = if (result.isError) "CONNECTION ALERT" else "SYSTEM ONLINE"
                )
            }

            if (_uiState.value.voiceEnabled && !result.isError) {
                voiceEngine.speakResponse(result.replyText, detectedLang, result.audioBase64Mp3)
            }
        }
    }

    fun clearHistory() {
        storage.clearConversationHistory()
        val resetMsg = ChatMessage(
            text = "Conversation log purged. Standing by for new directives, Sir.
تاریخچه گفتگو پاک شد. آماده دریافت دستور جدید هستم.",
            isUser = false,
            language = JarvisLanguage.ENGLISH
        )
        storage.saveConversationHistory(listOf(resetMsg))
        _uiState.update { it.copy(messages = listOf(resetMsg)) }
    }

    fun approveSuggestedMemory() {
        val fact = _uiState.value.pendingMemorySuggestion ?: return
        storage.saveMemory(fact)
        _uiState.update {
            it.copy(memories = storage.loadMemories(), pendingMemorySuggestion = null)
        }
    }

    fun dismissSuggestedMemory() = _uiState.update { it.copy(pendingMemorySuggestion = null) }

    fun addManualMemory(fact: String) {
        storage.saveMemory(fact)
        _uiState.update { it.copy(memories = storage.loadMemories()) }
    }

    fun deleteMemory(fact: String) {
        storage.deleteMemory(fact)
        _uiState.update { it.copy(memories = storage.loadMemories()) }
    }

    fun setLanguage(lang: JarvisLanguage) = _uiState.update { it.copy(selectedLanguage = lang) }

    fun saveSettings(url: String, token: String, voiceEnabled: Boolean, cloudTts: Boolean, speed: Float) {
        storage.setBackendUrl(url)
        storage.setAuthToken(token)
        storage.setVoiceEnabled(voiceEnabled)
        storage.setCloudTtsEnabled(cloudTts)
        storage.setVoiceSpeed(speed)
        voiceEngine.setSpeechSpeed(speed)
        if (!voiceEnabled) voiceEngine.stopSpeaking()

        _uiState.update {
            it.copy(
                backendUrl = url.trim(),
                apiAuthToken = token.trim(),
                voiceEnabled = voiceEnabled,
                useNeuralCloudTts = cloudTts,
                voiceSpeed = speed
            )
        }
    }

    fun setShowMemoryDialog(show: Boolean) = _uiState.update { it.copy(showMemoryDialog = show) }
    fun setShowSettingsDialog(show: Boolean) = _uiState.update { it.copy(showSettingsDialog = show) }

    override fun onCleared() {
        super.onCleared()
        voiceEngine.destroy()
    }
}

// ============================================================================
// 6. HOLOGRAPHIC USER INTERFACE (JETPACK COMPOSE)
// ============================================================================

val HoloBg = Color(0xFF040914)
val HoloPanel = Color(0xFF0B162C)
val HoloCyan = Color(0xFF00E5FF)
val HoloBlue = Color(0xFF0077FF)
val HoloGreen = Color(0xFF00FF9D)
val HoloAmber = Color(0xFFFFAB00)
val HoloRed = Color(0xFFFF5252)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val context = LocalContext.current
            val viewModel: JarvisViewModel = viewModel { JarvisViewModel(context.applicationContext) }
            val state by viewModel.uiState.collectAsState()

            var hasMicPermission by remember {
                mutableStateOf(
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                )
            }

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                hasMicPermission = granted
                if (granted) viewModel.startActiveListening()
            }

            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = HoloBg,
                    surface = HoloPanel,
                    primary = HoloCyan,
                    secondary = HoloBlue,
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                JarvisMainScreen(
                    state = state,
                    onMicClick = {
                        if (!hasMicPermission) {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (state.isListening) {
                            viewModel.stopAllVoiceActivity()
                        } else {
                            viewModel.startActiveListening()
                        }
                    },
                    onStopSpeakingClick = viewModel::stopSpeakingOnly,
                    onToggleWakeWord = {
                        if (!hasMicPermission) {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            viewModel.toggleWakeWordMode()
                        }
                    },
                    onSendText = viewModel::sendMessage,
                    onSelectLanguage = viewModel::setLanguage,
                    onClearHistory = viewModel::clearHistory,
                    onOpenMemory = { viewModel.setShowMemoryDialog(true) },
                    onOpenSettings = { viewModel.setShowSettingsDialog(true) },
                    onApproveMemory = viewModel::approveSuggestedMemory,
                    onDismissMemory = viewModel::dismissSuggestedMemory
                )

                if (state.showMemoryDialog) {
                    MemoryVaultDialog(
                        memories = state.memories,
                        onAddMemory = viewModel::addManualMemory,
                        onDeleteMemory = viewModel::deleteMemory,
                        onDismiss = { viewModel.setShowMemoryDialog(false) }
                    )
                }

                if (state.showSettingsDialog) {
                    SettingsDialog(
                        state = state,
                        onSave = viewModel::saveSettings,
                        onDismiss = { viewModel.setShowSettingsDialog(false) }
                    )
                }
            }
        }
    }
}

@Composable
fun JarvisMainScreen(
    state: JarvisUiState,
    onMicClick: () -> Unit,
    onStopSpeakingClick: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onSendText: (String) -> Unit,
    onSelectLanguage: (JarvisLanguage) -> Unit,
    onClearHistory: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenSettings: () -> Unit,
    onApproveMemory: () -> Unit,
    onDismissMemory: () -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(12.dp)
    ) {
        // --- TOP HUD BAR ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "J.A.R.V.I.S",
                    color = HoloCyan,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp
                )
                Text(
                    text = state.statusText,
                    color = when {
                        state.isListening -> HoloGreen
                        state.isSpeaking -> HoloAmber
                        else -> HoloCyan.copy(alpha = 0.75f)
                    },
                    fontSize = 10.sp,
                    letterSpacing = 1.sp
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = state.isWakeWordActive,
                    onClick = onToggleWakeWord,
                    label = { Text("Hey Jarvis", fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = HoloCyan.copy(alpha = 0.25f),
                        selectedLabelColor = HoloCyan
                    )
                )
                IconButton(onClick = onClearHistory) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Chat", tint = HoloCyan)
                }
                IconButton(onClick = onOpenMemory) {
                    Icon(Icons.Default.Psychology, contentDescription = "Memory Vault", tint = HoloCyan)
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = HoloCyan)
                }
            }
        }

        // --- LANGUAGE SELECTOR ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            JarvisLanguage.entries.forEach { lang ->
                FilterChip(
                    selected = state.selectedLanguage == lang,
                    onClick = { onSelectLanguage(lang) },
                    label = {
                        Text(
                            lang.label,
                            fontSize = 11.sp,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = HoloBlue.copy(alpha = 0.38f),
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        // --- ANIMATED HOLOGRAPHIC ARC CORE + STOP SPEAKING CONTROL ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp),
            contentAlignment = Alignment.Center
        ) {
            HolographicCore(
                isListening = state.isListening && !state.isWakeWordActive,
                isSpeaking = state.isSpeaking,
                isThinking = state.isThinking,
                audioLevel = state.audioRmsDb
            )

            if (state.isSpeaking) {
                Button(
                    onClick = onStopSpeakingClick,
                    colors = ButtonDefaults.buttonColors(containerColor = HoloRed.copy(alpha = 0.9f)),
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.align(Alignment.BottomEnd)
                ) {
                    Icon(Icons.Default.VolumeOff, contentDescription = "Stop Speaking", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Stop Speaking / توقف", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (state.partialSpeechText.isNotBlank()) {
                Text(
                    text = state.partialSpeechText,
                    color = HoloGreen,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .background(HoloBg.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                )
            }
        }

        // --- RECOGNITION / SYSTEM ERROR BANNER ---
        state.speechErrorBanner?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = HoloRed.copy(alpha = 0.18f)),
                border = BorderStroke(1.dp, HoloRed),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
            ) {
                Text(
                    text = err,
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(8.dp)
                )
            }
        }

        // --- MEMORY APPROVAL BANNER ---
        state.pendingMemorySuggestion?.let { suggestion ->
            Card(
                colors = CardDefaults.cardColors(containerColor = HoloPanel),
                border = BorderStroke(1.dp, HoloGreen),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Commit to Memory Vault?", color = HoloGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(suggestion, color = Color.White, fontSize = 13.sp)
                    }
                    IconButton(onClick = onApproveMemory) {
                        Icon(Icons.Default.Check, contentDescription = "Approve", tint = HoloGreen)
                    }
                    IconButton(onClick = onDismissMemory) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = HoloRed)
                    }
                }
            }
        }

        // --- CONVERSATION STREAM ---
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .border(1.dp, HoloCyan.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(state.messages, key = { it.id }) { msg ->
                ChatBubble(msg)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // --- TEXT & MICROPHONE INPUT BAR ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text("Speak or type in Dari / English...", fontSize = 13.sp) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HoloCyan,
                    unfocusedBorderColor = HoloBlue.copy(alpha = 0.5f)
                )
            )

            IconButton(
                onClick = {
                    if (inputText.isNotBlank() && !state.isThinking) {
                        onSendText(inputText)
                        inputText = ""
                    }
                },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(HoloPanel)
                    .border(1.dp, HoloCyan, CircleShape)
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = HoloCyan)
            }

            IconButton(
                onClick = onMicClick,
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.isListening && !state.isWakeWordActive) HoloGreen.copy(alpha = 0.25f)
                        else HoloCyan.copy(alpha = 0.2f)
                    )
                    .border(
                        2.dp,
                        if (state.isListening && !state.isWakeWordActive) HoloGreen else HoloCyan,
                        CircleShape
                    )
            ) {
                Icon(
                    imageVector = if (state.isListening && !state.isWakeWordActive) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = "Microphone",
                    tint = if (state.isListening && !state.isWakeWordActive) HoloGreen else HoloCyan,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@Composable
fun ChatBubble(message: ChatMessage) {
    val alignment = if (message.isUser) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = when {
        message.isError -> HoloRed.copy(alpha = 0.18f)
        message.isUser -> HoloBlue.copy(alpha = 0.28f)
        else -> HoloPanel
    }
    val borderColor = when {
        message.isError -> HoloRed
        message.isUser -> HoloBlue
        else -> HoloCyan.copy(alpha = 0.6f)
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = alignment) {
        Column(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(bubbleColor)
                .border(1.dp, borderColor, RoundedCornerShape(14.dp))
                .padding(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (message.isUser) "USER" else "J.A.R.V.I.S",
                    color = when {
                        message.isError -> HoloRed
                        message.isUser -> HoloBlue
                        else -> HoloCyan
                    },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Text(
                    text = if (message.language == JarvisLanguage.DARI) "دری" else "EN",
                    color = Color.Gray,
                    fontSize = 10.sp
                )
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(text = message.text, color = Color.White, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
fun HolographicCore(
    isListening: Boolean,
    isSpeaking: Boolean,
    isThinking: Boolean,
    audioLevel: Float
) {
    val infiniteTransition = rememberInfiniteTransition(label = "JarvisCore")
    val outerAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(if (isThinking) 2200 else 10000, easing = LinearEasing)),
        label = "OuterRing"
    )
    val innerAngle by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(if (isThinking) 1600 else 6500, easing = LinearEasing)),
        label = "InnerRing"
    )
    val scale by animateFloatAsState(
        targetValue = when {
            isListening -> 1f + (audioLevel / 28f)
            isSpeaking -> 1.15f
            isThinking -> 1.08f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "CoreScale"
    )

    Canvas(modifier = Modifier.size(152.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = (size.minDimension / 2.3f) * scale
        val activeColor = when {
            isListening -> HoloGreen
            isSpeaking -> HoloAmber
            else -> HoloCyan
        }

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(activeColor.copy(alpha = 0.35f), Color.Transparent),
                center = center,
                radius = radius * 1.4f
            ),
            radius = radius * 1.4f,
            center = center
        )

        rotate(outerAngle, center) {
            for (i in 0 until 4) {
                drawArc(
                    color = activeColor,
                    startAngle = i * 90f + 10f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(center.x - radius, center.y - radius),
                    size = Size(radius * 2, radius * 2),
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        val innerR = radius * 0.72f
        rotate(innerAngle, center) {
            for (i in 0 until 6) {
                drawArc(
                    color = HoloBlue,
                    startAngle = i * 60f + 6f,
                    sweepAngle = 42f,
                    useCenter = false,
                    topLeft = Offset(center.x - innerR, center.y - innerR),
                    size = Size(innerR * 2, innerR * 2),
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }
        }

        drawCircle(color = activeColor, radius = radius * 0.34f, center = center)
    }
}

@Composable
fun MemoryVaultDialog(
    memories: List<String>,
    onAddMemory: (String) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newFact by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HoloPanel,
        title = { Text("J.A.R.V.I.S Memory Vault", color = HoloCyan) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newFact,
                        onValueChange = { newFact = it },
                        placeholder = { Text("Add user fact or preference...", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    IconButton(onClick = {
                        onAddMemory(newFact)
                        newFact = ""
                    }) {
                        Icon(Icons.Default.Add, contentDescription = "Add", tint = HoloGreen)
                    }
                }
                if (memories.isEmpty()) {
                    Text("No memories stored in vault.", color = Color.Gray, fontSize = 13.sp)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                        items(memories) { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("• $item", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                IconButton(onClick = { onDeleteMemory(item) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = HoloRed)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("CLOSE", color = HoloCyan) }
        }
    )
}

@Composable
fun SettingsDialog(
    state: JarvisUiState,
    onSave: (String, String, Boolean, Boolean, Float) -> Unit,
    onDismiss: () -> Unit
) {
    var urlInput by remember { mutableStateOf(state.backendUrl) }
    var tokenInput by remember { mutableStateOf(state.apiAuthToken) }
    var voiceEnabled by remember { mutableStateOf(state.voiceEnabled) }
    var cloudTts by remember { mutableStateOf(state.useNeuralCloudTts) }
    var speed by remember { mutableFloatStateOf(state.voiceSpeed) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HoloPanel,
        title = { Text("J.A.R.V.I.S Configuration", color = HoloCyan) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Secure Backend API URL:", color = Color.White, fontSize = 12.sp)
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("https://your-server.com/api/v1/jarvis/chat", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Client Bearer Secret Token:", color = Color.White, fontSize = 12.sp)
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    placeholder = { Text("Bearer secret...", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Male Voice Output (TTS)", color = Color.White, fontSize = 13.sp)
                    Switch(checked = voiceEnabled, onCheckedChange = { voiceEnabled = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Neural Cloud Dari/EN Voice", color = Color.White, fontSize = 13.sp)
                    Switch(checked = cloudTts, onCheckedChange = { cloudTts = it })
                }

                Column {
                    Text(
                        text = "Voice Speech Rate: ${String.format(Locale.US, "%.2fx", speed)}",
                        color = HoloCyan,
                        fontSize = 12.sp
                    )
                    Slider(
                        value = speed,
                        onValueChange = { speed = it },
                        valueRange = 0.6f..1.5f
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(urlInput, tokenInput, voiceEnabled, cloudTts, speed)
                onDismiss()
            }) { Text("SAVE", color = HoloGreen) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCEL", color = Color.Gray) }
        }
    )
}
