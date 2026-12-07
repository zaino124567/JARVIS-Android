package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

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
    val clientSecretToken: String = "",
    val voiceEnabled: Boolean = true,
    val speechRate: Float = 1.0f,
    val showMemoryDialog: Boolean = false,
    val showSettingsDialog: Boolean = false,
    val statusText: String = "SYSTEM ONLINE"
)

object LanguageDetector {
    fun detect(text: String): JarvisLanguage {
        val persianChars = text.count { it in '\u0600'..'\u06FF' }
        val totalLetters = text.count { it.isLetter() }
        if (totalLetters == 0) return JarvisLanguage.ENGLISH
        return if (persianChars.toFloat() / totalLetters > 0.25f) {
            JarvisLanguage.DARI
        } else {
            JarvisLanguage.ENGLISH
        }
    }
}

class JarvisStorageRepository(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_core_storage", Context.MODE_PRIVATE)

    fun loadMemories(): List<String> {
        val arr = JSONArray(prefs.getString("memories_list", "[]") ?: "[]")
        return List(arr.length()) { i -> arr.getString(i) }
    }

    fun saveMemory(fact: String) {
        val current = loadMemories().toMutableList()
        if (!current.contains(fact.trim())) {
            current.add(0, fact.trim())
            val arr = JSONArray().apply { current.forEach { put(it) } }
            prefs.edit().putString("memories_list", arr.toString()).apply()
        }
    }

    fun deleteMemory(fact: String) {
        val current = loadMemories().toMutableList()
        current.remove(fact)
        val arr = JSONArray().apply { current.forEach { put(it) } }
        prefs.edit().putString("memories_list", arr.toString()).apply()
    }

    fun loadHistory(): List<ChatMessage> {
        val arr = JSONArray(prefs.getString("chat_history", "[]") ?: "[]")
        return List(arr.length()) { i ->
            val obj = arr.getJSONObject(i)
            val langCode = obj.optString("language", "en-US")
            val lang = JarvisLanguage.entries.firstOrNull { it.code == langCode } ?: JarvisLanguage.ENGLISH
            ChatMessage(
                id = obj.optString("id", UUID.randomUUID().toString()),
                text = obj.getString("text"),
                isUser = obj.getBoolean("isUser"),
                language = lang,
                isError = obj.optBoolean("isError", false),
                timestamp = obj.optLong("timestamp", System.currentTimeMillis())
            )
        }
    }

    fun saveHistory(messages: List<ChatMessage>) {
        val arr = JSONArray()
        messages.takeLast(60).forEach { msg ->
            arr.put(JSONObject().apply {
                put("id", msg.id)
                put("text", msg.text)
                put("isUser", msg.isUser)
                put("language", msg.language.code)
                put("isError", msg.isError)
                put("timestamp", msg.timestamp)
            })
        }
        prefs.edit().putString("chat_history", arr.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().remove("chat_history").apply()
    }

    fun getBackendUrl(): String = prefs.getString("backend_url", "") ?: ""
    fun setBackendUrl(url: String) = prefs.edit().putString("backend_url", url.trim()).apply()

    fun getClientToken(): String = prefs.getString("client_token", "") ?: ""
    fun setClientToken(token: String) = prefs.edit().putString("client_token", token.trim()).apply()

    fun getSpeechRate(): Float = prefs.getFloat("speech_rate", 1.0f)
    fun setSpeechRate(rate: Float) = prefs.edit().putFloat("speech_rate", rate.coerceIn(0.6f, 1.5f)).apply()
}

data class AiBrainResult(
    val replyText: String,
    val audioBase64: String? = null,
    val suggestedMemory: String? = null,
    val isError: Boolean = false
)

class JarvisBackendClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun queryBrain(
        backendUrl: String,
        bearerToken: String,
        message: String,
        language: JarvisLanguage,
        speechRate: Float,
        history: List<ChatMessage>,
        memories: List<String>
    ): AiBrainResult = withContext(Dispatchers.IO) {
        val extractedMemory = extractExplicitMemory(message)

        if (backendUrl.isBlank()) {
            val err = if (language == JarvisLanguage.DARI) {
                "آدرس سرور امن هوش مصنوعی تنظیم نشده است. لطفاً آدرس سرور (Backend URL) را در بخش تنظیمات وارد کنید تا به مدل هوش مصنوعی متصل شوم."
            } else {
                "Secure AI backend URL is not configured. Please open Settings and enter your backend API endpoint to connect J.A.R.V.I.S."
            }
            return@withContext AiBrainResult(replyText = err, suggestedMemory = extractedMemory, isError = true)
        }

        try {
            val histArray = JSONArray()
            history.filter { !it.isError }.takeLast(14).forEach { msg ->
                histArray.put(JSONObject().apply {
                    put("role", if (msg.isUser) "user" else "assistant")
                    put("content", msg.text)
                })
            }

            val jsonBody = JSONObject().apply {
                put("message", message)
                put("language", language.code)
                put("speechRate", speechRate)
                put("userMemories", JSONArray(memories))
                put("history", histArray)
            }

            val reqBuilder = Request.Builder()
                .url(backendUrl)
                .post(jsonBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

            if (bearerToken.isNotBlank()) {
                reqBuilder.addHeader("Authorization", "Bearer $bearerToken")
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = runCatching { JSONObject(rawBody).optString("detail") }.getOrDefault("")
