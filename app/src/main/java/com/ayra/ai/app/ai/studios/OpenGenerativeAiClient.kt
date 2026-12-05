package com.ayra.ai.app.ai.studios

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ModelCatalog
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.security.NetworkSecurityHelper
import com.ayra.ai.app.security.NetworkSecurityHelper.readBounded
import com.ayra.ai.app.security.UrlValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed class OpenGenAiResult {
    data class MediaSuccess(
        val file: File,
        val modelUsed: String,
        val remoteUrl: String = ""
    ) : OpenGenAiResult()

    data class Failure(
        val reason: String
    ) : OpenGenAiResult()

    data object NotConfigured : OpenGenAiResult()
}

/**
 * Native Android Studio Connector for **Anil-matcha/Open-Generative-AI**
 * (Muapi `/api/v1` + compatible self-hosted Open-Generative-AI inference gateways).
 *
 * Supports:
 * - Photorealistic Text-to-Image & Image-to-Image Editing (`/upload_file` + `gpt-image-2` / `flux-dev`)
 * - Neural Text-to-Video & Image-to-Video MP4 synthesis (`wan2.1`)
 * - AI Audio / Music soundtrack generation (`mmaudio-v2`)
 * - SSRF redirect guard, LAN endpoint validation, bounded reads, and Fail-Closed consent checks.
 */
object OpenGenerativeAiClient {

    private const val TAG = "OpenGenerativeAiClient"
    const val DEFAULT_MUAPI_BASE_URL = "https://api.muapi.ai/api/v1"
    private const val CLIENT_AGENT = "AyraAI-Android/OpenGenerativeAI"
    private const val MAX_VIDEO_MEDIA_BYTES = 60L * 1024L * 1024L
    private const val MAX_AUDIO_MEDIA_BYTES = 24L * 1024L * 1024L

    private val cloudClient: OkHttpClient by lazy {
        ExternalAiProviders.sharedFastWebClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun isConfigured(context: Context?): Boolean {
        if (context == null) return false
        return AyraPreferences.getOpenGenAiKey(context).isNotBlank() ||
            AyraPreferences.getOpenGenAiBaseUrl(context).isNotBlank()
    }

    private data class ResolvedEndpoint(
        val baseUrl: String,
        val apiKey: String,
        val activeClient: OkHttpClient,
        val isCustomLocalOrLan: Boolean,
        val isTestHttp: Boolean
    )

    private suspend fun resolveEndpoint(
        context: Context,
        apiKeyOverride: String?,
        baseUrlOverride: String?,
        httpClientOverride: OkHttpClient?
    ): ResolvedEndpoint? {
        val rawBase = (baseUrlOverride ?: AyraPreferences.getOpenGenAiBaseUrl(context))
            .trim()
            .trimEnd('/')
        val apiKey = (apiKeyOverride ?: AyraPreferences.getOpenGenAiKey(context)).trim()

        val effectiveBase = rawBase.ifBlank { DEFAULT_MUAPI_BASE_URL }
        val isDefaultCloud = effectiveBase.equals(DEFAULT_MUAPI_BASE_URL, ignoreCase = true)

        if (isDefaultCloud && apiKey.isBlank()) {
            return null
        }

        val isTestHttp = !baseUrlOverride.isNullOrBlank() &&
            (effectiveBase.startsWith("http://127.0.0.1", ignoreCase = true) ||
                effectiveBase.startsWith("http://localhost", ignoreCase = true))

        if (!isTestHttp && !isDefaultCloud) {
            val check = NetworkSecurityHelper.validateLocalAiEndpointUrlAsync(context, effectiveBase)
            if (!check.allowed) {
                throw SecurityException(check.reason ?: "Blocked unsafe Open-Generative-AI endpoint URL.")
            }
        }

        val activeClient = when {
            httpClientOverride != null -> httpClientOverride
            isTestHttp -> cloudClient
            !isDefaultCloud && !effectiveBase.startsWith("https://", ignoreCase = true) ->
                NetworkSecurityHelper.localLanClient
            else -> cloudClient
        }

        return ResolvedEndpoint(
            baseUrl = effectiveBase,
            apiKey = apiKey,
            activeClient = activeClient,
            isCustomLocalOrLan = !isDefaultCloud && !effectiveBase.startsWith("https://", ignoreCase = true),
            isTestHttp = isTestHttp
        )
    }

    suspend fun testConnection(
        context: Context,
        apiKeyOrUrl: String,
        isServerUrl: Boolean = false
    ): Long = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val trimmed = apiKeyOrUrl.trim().trimEnd('/')
        require(trimmed.isNotBlank()) {
            if (isServerUrl) "Enter your Open-Generative-AI server URL first." else "Enter a Muapi / Open-Generative-AI API key first."
        }

        if (isServerUrl) {
            val check = NetworkSecurityHelper.validateLocalAiEndpointUrlAsync(context, trimmed)
            if (!check.allowed) {
                throw IllegalArgumentException(check.reason ?: "Blocked unsafe server URL.")
            }
            val savedKey = AyraPreferences.getOpenGenAiKey(context).trim()
            val reqBuilder = Request.Builder()
                .url("$trimmed/health")
                .header("User-Agent", CLIENT_AGENT)
                .get()
            if (savedKey.isNotBlank()) {
                reqBuilder.header("x-api-key", savedKey)
            }
            val clientToUse = if (trimmed.startsWith("https://", ignoreCase = true)) cloudClient else NetworkSecurityHelper.localLanClient
            val ok = executeChecked(
                client = clientToUse,
                request = reqBuilder.build(),
                allowDirectLocal = !trimmed.startsWith("https://", ignoreCase = true),
                urlValidator = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
            ).use { resp ->
                resp.readBounded(maxBytes = 16 * 1024L, truncateOnOverflow = true)
                resp.isSuccessful || resp.code == 404
            }
            if (!ok) throw IllegalStateException("Server health check rejected.")
        } else {
            // Probe Muapi predictions endpoint safely with a non-existent check (expects 400/404 if auth valid, 401/403 if key invalid)
            val customBase = AyraPreferences.getOpenGenAiBaseUrl(context).trim().trimEnd('/')
            val baseUrl = customBase.ifBlank { DEFAULT_MUAPI_BASE_URL }
            val allowLocal = customBase.isNotBlank() && !baseUrl.startsWith("https://", ignoreCase = true)
            if (customBase.isNotBlank()) {
                val check = NetworkSecurityHelper.validateLocalAiEndpointUrlAsync(context, baseUrl)
                if (!check.allowed) throw IllegalArgumentException(check.reason ?: "Unsafe server URL.")
            }
            val clientToUse = if (allowLocal) NetworkSecurityHelper.localLanClient else cloudClient
            val req = Request.Builder()
                .url("$baseUrl/predictions/probe_auth_check/result")
                .header("x-api-key", trimmed)
                .header("User-Agent", CLIENT_AGENT)
                .get()
                .build()
            executeChecked(
                client = clientToUse,
                request = req,
                allowDirectLocal = allowLocal,
                urlValidator = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
            ).use { resp ->
                resp.readBounded(maxBytes = 16 * 1024L, truncateOnOverflow = true)
                if (resp.code == 401 || resp.code == 403) {
                    throw IllegalStateException("API key rejected (HTTP ${resp.code}).")
                }
            }
        }
        (System.currentTimeMillis() - start).coerceAtLeast(1L)
    }

    @JvmOverloads
    suspend fun generateOrEditImage(
        context: Context,
        prompt: String,
        aspectRatio: String = "1:1",
        attachedImageBase64: String? = null,
        apiKeyOverride: String? = null,
        baseUrlOverride: String? = null,
        maxWaitMs: Long = 45_000L,
        pollIntervalMs: Long = 1_500L,
        httpClientOverride: OkHttpClient? = null,
        urlValidator: (String) -> UrlValidationResult = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
    ): OpenGenAiResult = withContext(Dispatchers.IO) {
        val resolved = try {
            resolveEndpoint(context, apiKeyOverride, baseUrlOverride, httpClientOverride)
        } catch (e: SecurityException) {
            return@withContext OpenGenAiResult.Failure(e.message ?: "Blocked by security policy")
        } ?: return@withContext OpenGenAiResult.NotConfigured

        val refBytes = decodeValidImageBytes(attachedImageBase64)
        val isEdit = refBytes != null
        val uploadedImageUrl = if (isEdit) {
            uploadMediaFile(
                resolved = resolved,
                bytes = refBytes!!,
                fileName = "reference_${System.currentTimeMillis()}.png",
                mimeType = "image/png",
                urlValidator = urlValidator
            ) ?: return@withContext OpenGenAiResult.Failure("Failed to upload reference image to Open-Generative-AI.")
        } else {
            null
        }

        val modelsToTry = if (isEdit) {
            listOf(ModelCatalog.MUAPI_IMAGE_EDIT_MODEL)
        } else {
            listOf(ModelCatalog.MUAPI_IMAGE_MODEL, ModelCatalog.MUAPI_FLUX_DEV_MODEL)
        }

        var lastFailure = "Open-Generative-AI image request did not complete."
        for (modelId in modelsToTry) {
            val payload = JSONObject().apply {
                put("prompt", prompt.take(2000))
                put("aspect_ratio", normalizeAspectRatio(aspectRatio))
                if (modelId == ModelCatalog.MUAPI_IMAGE_MODEL || modelId == ModelCatalog.MUAPI_IMAGE_EDIT_MODEL) {
                    put("resolution", "1K")
                    put("quality", "high")
                }
                if (uploadedImageUrl != null) {
                    put("images_list", JSONArray().put(uploadedImageUrl))
                    put("image_url", uploadedImageUrl)
                }
            }

            when (
                val res = executePredictionAndDownload(
                    context = context,
                    resolved = resolved,
                    modelId = modelId,
                    payload = payload,
                    filePrefix = "ayra_opengen_img",
                    fileExt = "png",
                    maxBytes = NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES,
                    verifyBitmap = true,
                    maxWaitMs = maxWaitMs,
                    pollIntervalMs = pollIntervalMs,
                    urlValidator = urlValidator
                )
            ) {
                is OpenGenAiResult.MediaSuccess -> return@withContext res
                is OpenGenAiResult.Failure -> lastFailure = res.reason
                OpenGenAiResult.NotConfigured -> return@withContext OpenGenAiResult.NotConfigured
            }
        }
        OpenGenAiResult.Failure(lastFailure)
    }

    @JvmOverloads
    suspend fun generateVideo(
        context: Context,
        prompt: String,
        aspectRatio: String = "16:9",
        attachedImageBase64: String? = null,
        durationSec: Int = 5,
        apiKeyOverride: String? = null,
        baseUrlOverride: String? = null,
        maxWaitMs: Long = 90_000L,
        pollIntervalMs: Long = 2_000L,
        httpClientOverride: OkHttpClient? = null,
        urlValidator: (String) -> UrlValidationResult = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
    ): OpenGenAiResult = withContext(Dispatchers.IO) {
        val resolved = try {
            resolveEndpoint(context, apiKeyOverride, baseUrlOverride, httpClientOverride)
        } catch (e: SecurityException) {
            return@withContext OpenGenAiResult.Failure(e.message ?: "Blocked by security policy")
        } ?: return@withContext OpenGenAiResult.NotConfigured

        val refBytes = decodeValidImageBytes(attachedImageBase64)
        val uploadedImageUrl = if (refBytes != null) {
            uploadMediaFile(
                resolved = resolved,
                bytes = refBytes,
                fileName = "video_ref_${System.currentTimeMillis()}.png",
                mimeType = "image/png",
                urlValidator = urlValidator
            ) ?: return@withContext OpenGenAiResult.Failure("Failed to upload video keyframe to Open-Generative-AI.")
        } else {
            null
        }

        val modelId = if (uploadedImageUrl != null) {
            ModelCatalog.MUAPI_VIDEO_I2V_MODEL
        } else {
            ModelCatalog.MUAPI_VIDEO_T2V_MODEL
        }

        val payload = JSONObject().apply {
            put("prompt", prompt.take(2000))
            put("aspect_ratio", if (aspectRatio.trim() == "9:16") "9:16" else "16:9")
            put("duration", durationSec.coerceIn(5, 10))
            if (uploadedImageUrl != null) {
                put("image_url", uploadedImageUrl)
            }
        }

        executePredictionAndDownload(
            context = context,
            resolved = resolved,
            modelId = modelId,
            payload = payload,
            filePrefix = "ayra_opengen_vid",
            fileExt = "mp4",
            maxBytes = MAX_VIDEO_MEDIA_BYTES,
            verifyBitmap = false,
            maxWaitMs = maxWaitMs,
            pollIntervalMs = pollIntervalMs,
            urlValidator = urlValidator
        )
    }

    @JvmOverloads
    suspend fun generateAudio(
        context: Context,
        prompt: String,
        durationSec: Int = 15,
        apiKeyOverride: String? = null,
        baseUrlOverride: String? = null,
        maxWaitMs: Long = 50_000L,
        pollIntervalMs: Long = 1_500L,
        httpClientOverride: OkHttpClient? = null,
        urlValidator: (String) -> UrlValidationResult = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
    ): OpenGenAiResult = withContext(Dispatchers.IO) {
        val resolved = try {
            resolveEndpoint(context, apiKeyOverride, baseUrlOverride, httpClientOverride)
        } catch (e: SecurityException) {
            return@withContext OpenGenAiResult.Failure(e.message ?: "Blocked by security policy")
        } ?: return@withContext OpenGenAiResult.NotConfigured

        val payload = JSONObject().apply {
            put("prompt", prompt.take(1500))
            put("duration", durationSec.coerceIn(5, 30))
        }

        executePredictionAndDownload(
            context = context,
            resolved = resolved,
            modelId = ModelCatalog.MUAPI_AUDIO_MODEL,
            payload = payload,
            filePrefix = "ayra_opengen_audio",
            fileExt = "mp3",
            maxBytes = MAX_AUDIO_MEDIA_BYTES,
            verifyBitmap = false,
            maxWaitMs = maxWaitMs,
            pollIntervalMs = pollIntervalMs,
            urlValidator = urlValidator
        )
    }

    private fun uploadMediaFile(
        resolved: ResolvedEndpoint,
        bytes: ByteArray,
        fileName: String,
        mimeType: String,
        urlValidator: (String) -> UrlValidationResult
    ): String? {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    fileName,
                    bytes.toRequestBody(mimeType.toMediaType())
                )
                .build()
            val reqBuilder = Request.Builder()
                .url("${resolved.baseUrl}/upload_file")
                .header("User-Agent", CLIENT_AGENT)
                .post(body)
            if (resolved.apiKey.isNotBlank()) {
                reqBuilder.header("x-api-key", resolved.apiKey)
            }
            executeChecked(
                client = resolved.activeClient,
                request = reqBuilder.build(),
                allowDirectLocal = resolved.isTestHttp || resolved.isCustomLocalOrLan,
                urlValidator = urlValidator
            ).use { resp ->
                val raw = resp.readBounded()
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Upload file failed with HTTP ${resp.code}")
                    return null
                }
                val json = JSONObject(raw)
                val uploadedUrl = json.optString("url", "").trim()
                    .ifBlank { json.optString("file_url", "").trim() }
                    .ifBlank { json.optJSONObject("data")?.optString("url", "")?.trim().orEmpty() }
                uploadedUrl.takeIf { it.isNotBlank() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Reference upload failed: ${e.message}")
            null
        }
    }

    private suspend fun executePredictionAndDownload(
        context: Context,
        resolved: ResolvedEndpoint,
        modelId: String,
        payload: JSONObject,
        filePrefix: String,
        fileExt: String,
        maxBytes: Long,
        verifyBitmap: Boolean,
        maxWaitMs: Long,
        pollIntervalMs: Long,
        urlValidator: (String) -> UrlValidationResult
    ): OpenGenAiResult {
        val submitUrl = "${resolved.baseUrl}/$modelId"
        val submitReqBuilder = Request.Builder()
            .url(submitUrl)
            .header("Content-Type", "application/json")
            .header("User-Agent", CLIENT_AGENT)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
        if (resolved.apiKey.isNotBlank()) {
            submitReqBuilder.header("x-api-key", resolved.apiKey)
        }

        var immediateMediaUrl: String? = null
        var immediateB64: String? = null
        val requestId: String
        try {
            executeChecked(
                client = resolved.activeClient,
                request = submitReqBuilder.build(),
                allowDirectLocal = resolved.isTestHttp || resolved.isCustomLocalOrLan,
                urlValidator = urlValidator
            ).use { resp ->
                val raw = resp.readBounded()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        val j = JSONObject(raw)
                        j.optString("error").ifBlank { j.optString("message") }
                    }.getOrNull().orEmpty()
                    return OpenGenAiResult.Failure(
                        "Open-Generative-AI ($modelId) HTTP ${resp.code}${if (errMsg.isNotBlank()) ": $errMsg" else ""}"
                    )
                }
                val json = JSONObject(raw)
                val directOutput = extractOutputUrl(json)
                val directB64 = json.optString("b64_json", "").trim()
                val directStatus = json.optString("status", "").lowercase(Locale.ROOT)
                if (directOutput != null && (directStatus.isBlank() || directStatus == "completed" || directStatus == "succeeded")) {
                    immediateMediaUrl = directOutput
                    requestId = json.optString("request_id", "").ifBlank { json.optString("id", "") }
                } else if (directB64.isNotBlank()) {
                    immediateB64 = directB64
                    requestId = json.optString("request_id", "").ifBlank { json.optString("id", "") }
                } else {
                    requestId = json.optString("request_id", "").trim()
                        .ifBlank { json.optString("id", "").trim() }
                    if (requestId.isBlank()) {
                        return OpenGenAiResult.Failure("Open-Generative-AI ($modelId) returned neither output nor request_id.")
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return OpenGenAiResult.Failure("Open-Generative-AI unreachable: ${e.message ?: "Network error"}")
        }

        if (immediateMediaUrl != null || immediateB64 != null) {
            val file = persistMediaOutput(
                context = context,
                resolved = resolved,
                mediaUrl = immediateMediaUrl,
                base64Payload = immediateB64,
                filePrefix = filePrefix,
                fileExt = fileExt,
                maxBytes = maxBytes,
                verifyBitmap = verifyBitmap,
                urlValidator = urlValidator
            )
            return if (file != null) {
                OpenGenAiResult.MediaSuccess(file = file, modelUsed = modelId, remoteUrl = immediateMediaUrl.orEmpty())
            } else {
                OpenGenAiResult.Failure("Open-Generative-AI returned invalid $fileExt payload.")
            }
        }

        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            delay(pollIntervalMs)
            try {
                val pollReqBuilder = Request.Builder()
                    .url("${resolved.baseUrl}/predictions/$requestId/result")
                    .header("User-Agent", CLIENT_AGENT)
                    .get()
                if (resolved.apiKey.isNotBlank()) {
                    pollReqBuilder.header("x-api-key", resolved.apiKey)
                }

                executeChecked(
                    client = resolved.activeClient,
                    request = pollReqBuilder.build(),
                    allowDirectLocal = resolved.isTestHttp || resolved.isCustomLocalOrLan,
                    urlValidator = urlValidator
                ).use { pollResp ->
                    val raw = pollResp.readBounded()
                    if (!pollResp.isSuccessful) {
                        if (pollResp.code in setOf(401, 403, 404, 410)) {
                            return OpenGenAiResult.Failure("Open-Generative-AI prediction failed (HTTP ${pollResp.code}).")
                        }
                    } else if (raw.isNotBlank()) {
                        val json = JSONObject(raw)
                        val status = json.optString("status", "").lowercase(Locale.ROOT)
                        if (status == "failed" || status == "error" || status == "canceled" || status == "cancelled") {
                            val err = json.optString("error", "").ifBlank { json.optString("message", "Job $status") }
                            return OpenGenAiResult.Failure("Open-Generative-AI job $status: $err")
                        }
                        if (status == "completed" || status == "succeeded") {
                            val outUrl = extractOutputUrl(json)
                            val b64 = json.optString("b64_json", "").trim()
                            val file = persistMediaOutput(
                                context = context,
                                resolved = resolved,
                                mediaUrl = outUrl,
                                base64Payload = b64.takeIf { it.isNotBlank() },
                                filePrefix = filePrefix,
                                fileExt = fileExt,
                                maxBytes = maxBytes,
                                verifyBitmap = verifyBitmap,
                                urlValidator = urlValidator
                            )
                            return if (file != null) {
                                OpenGenAiResult.MediaSuccess(file = file, modelUsed = modelId, remoteUrl = outUrl.orEmpty())
                            } else {
                                OpenGenAiResult.Failure("Open-Generative-AI completed without a valid $fileExt output.")
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.d(TAG, "Prediction poll retry for $requestId: ${e.message}")
            }
        }

        return OpenGenAiResult.Failure("Open-Generative-AI ($modelId) timed out after ${maxWaitMs / 1000}s.")
    }

    private fun extractOutputUrl(json: JSONObject): String? {
        val outputs = json.optJSONArray("outputs")
        if (outputs != null && outputs.length() > 0) {
            val first = outputs.opt(0)
            when (first) {
                is String -> if (first.startsWith("http", ignoreCase = true)) return first.trim()
                is JSONObject -> {
                    val u = first.optString("url", "").trim().ifBlank { first.optString("image_url", "").trim() }
                    if (u.startsWith("http", ignoreCase = true)) return u
                }
            }
        }
        val dataArr = json.optJSONArray("data")
        if (dataArr != null && dataArr.length() > 0) {
            val obj = dataArr.optJSONObject(0)
            val u = obj?.optString("url", "")?.trim().orEmpty()
            if (u.startsWith("http", ignoreCase = true)) return u
        }
        val outputObj = json.optJSONObject("output")
        if (outputObj != null) {
            val u = outputObj.optString("url", "").trim()
                .ifBlank { outputObj.optString("video_url", "").trim() }
                .ifBlank { outputObj.optString("audio_url", "").trim() }
            if (u.startsWith("http", ignoreCase = true)) return u
        }
        val direct = listOf("url", "image_url", "video_url", "audio_url")
            .firstNotNullOfOrNull { key ->
                json.optString(key, "").trim().takeIf { it.startsWith("http", ignoreCase = true) }
            }
        return direct
    }

    private fun persistMediaOutput(
        context: Context,
        resolved: ResolvedEndpoint,
        mediaUrl: String?,
        base64Payload: String?,
        filePrefix: String,
        fileExt: String,
        maxBytes: Long,
        verifyBitmap: Boolean,
        urlValidator: (String) -> UrlValidationResult
    ): File? {
        val subDir = if (fileExt == "mp3" || fileExt == "wav") "generated_audio" else "generated_images"
        val outDir = File(context.filesDir, subDir).apply { if (!exists()) mkdirs() }
        val inferredExt = mediaUrl
            ?.substringBefore('?')
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it in setOf("png", "jpg", "jpeg", "webp", "mp4", "mp3", "wav") }
            ?: fileExt
        val outFile = File(outDir, "${filePrefix}_${System.currentTimeMillis()}.$inferredExt")

        return try {
            when {
                !mediaUrl.isNullOrBlank() -> {
                    val req = Request.Builder().url(mediaUrl).get().build()
                    val isDirectLocal = (resolved.isTestHttp || resolved.isCustomLocalOrLan) &&
                        mediaUrl.startsWith("http://", ignoreCase = true)
                    executeChecked(resolved.activeClient, req, isDirectLocal, urlValidator).use { resp ->
                        if (!resp.isSuccessful) {
                            throw IOException("Media download failed (HTTP ${resp.code})")
                        }
                        NetworkSecurityHelper.copyBoundedToFile(
                            response = resp,
                            destFile = outFile,
                            maxBytes = maxBytes
                        )
                    }
                }
                !base64Payload.isNullOrBlank() -> {
                    val clean = base64Payload.substringAfter("base64,", base64Payload).trim()
                    val bytes = Base64.decode(clean, Base64.DEFAULT)
                    if (bytes.isEmpty()) return null
                    FileOutputStream(outFile).use { fos -> fos.write(bytes) }
                }
                else -> return null
            }

            if (verifyBitmap) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(outFile.absolutePath, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    outFile
                } else {
                    outFile.delete()
                    null
                }
            } else if (outFile.exists() && outFile.length() > 512L) {
                outFile
            } else {
                outFile.delete()
                null
            }
        } catch (ce: CancellationException) {
            outFile.delete()
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Failed persisting media output: ${e.message}")
            outFile.delete()
            null
        }
    }

    private fun executeChecked(
        client: OkHttpClient,
        request: Request,
        allowDirectLocal: Boolean,
        urlValidator: (String) -> UrlValidationResult
    ): okhttp3.Response {
        return if (allowDirectLocal) {
            client.newCall(request).execute()
        } else {
            NetworkSecurityHelper.executePublicHttpsWithValidatedRedirects(
                client = client,
                initialRequest = request,
                urlValidator = urlValidator
            )
        }
    }

    private fun decodeValidImageBytes(attachedImageBase64: String?): ByteArray? {
        if (attachedImageBase64.isNullOrBlank()) return null
        val clean = attachedImageBase64.substringAfter("base64,", attachedImageBase64).trim()
        if (clean.isBlank()) return null
        return try {
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) bytes else null
        } catch (e: Exception) {
            Log.d(TAG, "Invalid attached image base64: ${e.message}")
            null
        }
    }

    private fun normalizeAspectRatio(aspectRatio: String): String {
        return when (aspectRatio.trim()) {
            "16:9", "9:16", "4:3", "3:4" -> aspectRatio.trim()
            else -> "1:1"
        }
    }
}
