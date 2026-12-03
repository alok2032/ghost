package com.ayra.ai.app.voice

import android.content.Context
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.security.NetworkSecurityHelper
import com.ayra.ai.app.security.NetworkSecurityHelper.readBoundedBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Production ElevenLabs Neural Voice Engine.
 * Allows ultra-realistic AI voice synthesis with low latency.
 * Stores key securely in Android Keystore AES-256.
 */
class ElevenLabsVoiceEngine @JvmOverloads constructor(
    private val context: Context,
    private val baseUrlOverride: String? = null,
    private val customHttpClient: OkHttpClient? = null
) {

    private val defaultHttpClient = NetworkSecurityHelper.newClient(
        connectTimeoutSec = 15L,
        readTimeoutSec = 30L,
        callTimeoutSec = 45L
    )

    private val activeHttpClient: OkHttpClient
        get() = customHttpClient ?: defaultHttpClient

    private val effectiveBaseUrl: String
        get() = (baseUrlOverride?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: "https://api.elevenlabs.io")

    // Default Rachel voice ID
    companion object {
        const val DEFAULT_VOICE_ID = "21m00Tcm4TlvDq8ikWAM"
        private val VOICE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    }

    private fun ensureCloudVoiceAllowed() {
        if (AyraPreferences.isLocalOnlyAiModeEnabled(context)) {
            throw SecurityException("ElevenLabs cloud voice synthesis is blocked while Local-Only Privacy Mode is active.")
        }
        if (!AyraPreferences.hasExternalAiConsent(context)) {
            throw SecurityException("External Cloud AI consent is disabled in Security Center.")
        }
    }

    private fun executeRequest(url: String, request: Request): okhttp3.Response {
        val isCustomTestEndpoint = baseUrlOverride != null || customHttpClient != null
        return if (!isCustomTestEndpoint && url.startsWith("https://", ignoreCase = true)) {
            NetworkSecurityHelper.executePublicHttpsWithValidatedRedirects(activeHttpClient, request)
        } else {
            activeHttpClient.newCall(request).execute()
        }
    }

    /**
     * Synthesizes text to speech audio bytes (MP3) using ElevenLabs API.
     */
    suspend fun synthesizeSpeech(
        text: String,
        voiceId: String = DEFAULT_VOICE_ID
    ): ByteArray = withContext(Dispatchers.IO) {
        ensureCloudVoiceAllowed()
        val cleanVoiceId = voiceId.trim()
        if (!VOICE_ID_REGEX.matches(cleanVoiceId)) {
            throw IllegalArgumentException("Invalid ElevenLabs voice ID format.")
        }
        val apiKey = AyraPreferences.getElevenLabsKey(context).trim()
        if (apiKey.isBlank()) {
            throw IllegalArgumentException("No ElevenLabs API key configured.")
        }

        val jsonPayload = JSONObject().apply {
            put("text", text.take(1500))
            put("model_id", "eleven_multilingual_v2")
            put("voice_settings", JSONObject().apply {
                put("stability", 0.5)
                put("similarity_boost", 0.75)
            })
        }

        val url = "$effectiveBaseUrl/v1/text-to-speech/$cleanVoiceId"
        val request = Request.Builder()
            .url(url)
            .header("xi-api-key", apiKey)
            .header("Accept", "audio/mpeg")
            .post(jsonPayload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        executeRequest(url, request).use { resp ->
            if (resp.code == 401) {
                throw IOException("Invalid ElevenLabs API key (HTTP 401).")
            }
            if (resp.code == 429) {
                throw IOException("ElevenLabs character quota exceeded.")
            }
            if (!resp.isSuccessful) {
                throw IOException("ElevenLabs error: HTTP ${resp.code}")
            }
            val audio = resp.readBoundedBytes(maxBytes = NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES)
            if (audio.isEmpty()) throw IOException("Empty audio response from ElevenLabs.")
            audio
        }
    }

    /**
     * Real connection test against ElevenLabs user profile endpoint.
     * Returns latency in milliseconds or throws descriptive error.
     */
    suspend fun testConnection(customKey: String? = null): Long = withContext(Dispatchers.IO) {
        ensureCloudVoiceAllowed()
        val apiKey = (customKey ?: AyraPreferences.getElevenLabsKey(context)).trim()
        if (apiKey.isBlank()) {
            throw IllegalArgumentException("ElevenLabs API key is empty.")
        }

        val start = System.currentTimeMillis()
        val url = "$effectiveBaseUrl/v1/user"
        val request = Request.Builder()
            .url(url)
            .header("xi-api-key", apiKey)
            .header("Accept", "application/json")
            .get()
            .build()

        executeRequest(url, request).use { resp ->
            if (resp.code == 401) {
                throw IOException("Invalid ElevenLabs API key (HTTP 401)")
            }
            if (!resp.isSuccessful) {
                throw IOException("ElevenLabs ping failed: HTTP ${resp.code}")
            }
            System.currentTimeMillis() - start
        }
    }
}
