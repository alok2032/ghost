package com.ayra.ai.app.ai.studios

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.ayra.ai.app.ai.AiMediaPromptSynthesizer
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ModelCatalog
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.security.NetworkSecurityHelper
import com.ayra.ai.app.security.NetworkSecurityHelper.readBounded
import com.ayra.ai.app.security.SecureAiGatewayClient
import com.ayra.ai.app.security.UrlValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

sealed class DirectImageResult {
    data class Success(
        val file: File,
        val caption: String,
        val engineName: String,
        val modelUsed: String
    ) : DirectImageResult()

    data class Failure(
        val reasons: List<String>
    ) : DirectImageResult()

    data object NoKeysConfigured : DirectImageResult()
}

/**
 * Direct BYOK Image Generation & Editing Studio Client supporting:
 * - Google AI Studio Gemini native image generation & editing (`x-goog-api-key`)
 * - OpenAI `/v1/images/generations` & `/v1/images/edits` (`gpt-image-2.6-sunburst` -> `gpt-image-2.6-flare` -> `dall-e-3`)
 * - Hugging Face Inference API (`FLUX.1-schnell`)
 *
 * Enforces SSRF redirect validation, bounded streaming reads, privacy consent checks,
 * and raster bitmap verification on all outputs.
 */
object DirectImageProvidersClient {

    private const val TAG = "DirectImageProviders"
    private const val DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com"
    private const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com"
    private const val DEFAULT_HF_BASE_URL = "https://router.huggingface.co"

    private val client: OkHttpClient by lazy {
        ExternalAiProviders.sharedFastWebClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(55, TimeUnit.SECONDS)
            .build()
    }

    suspend fun generateBestDirectImage(
        context: Context,
        prompt: String,
        aspectRatio: String = "1:1",
        attachedImageBase64: String? = null
    ): DirectImageResult = withContext(Dispatchers.IO) {
        if (AyraPreferences.isLocalOnlyAiModeEnabled(context)) {
            return@withContext DirectImageResult.NoKeysConfigured
        }
        val reasons = mutableListOf<String>()
        var triedAny = false

        val geminiKey = AyraPreferences.getEffectiveGeminiKey(context).trim()
        if (geminiKey.isNotBlank() &&
            SecureAiGatewayClient.evaluateProviderAccess(context, AiProviderType.GEMINI).allowed
        ) {
            triedAny = true
            when (val res = generateWithGeminiKey(context, geminiKey, prompt, aspectRatio, attachedImageBase64)) {
                is DirectImageResult.Success -> return@withContext res
                is DirectImageResult.Failure -> reasons.addAll(res.reasons)
                DirectImageResult.NoKeysConfigured -> Unit
            }
        }

        val openAiKey = AyraPreferences.getOpenAiKey(context).trim()
        if (openAiKey.isNotBlank() &&
            SecureAiGatewayClient.evaluateProviderAccess(context, AiProviderType.OPENAI).allowed
        ) {
            triedAny = true
            when (val res = generateOrEditWithOpenAiKey(context, openAiKey, prompt, aspectRatio, attachedImageBase64)) {
                is DirectImageResult.Success -> return@withContext res
                is DirectImageResult.Failure -> reasons.addAll(res.reasons)
                DirectImageResult.NoKeysConfigured -> Unit
            }
        }

        val hfKey = AyraPreferences.getHuggingFaceKey(context).trim()
        if (hfKey.isNotBlank() &&
            attachedImageBase64.isNullOrBlank() &&
            SecureAiGatewayClient.evaluateProviderAccess(context, AiProviderType.HUGGINGFACE).allowed
        ) {
            triedAny = true
            when (val res = generateWithHuggingFaceKey(context, hfKey, prompt, aspectRatio)) {
                is DirectImageResult.Success -> return@withContext res
                is DirectImageResult.Failure -> reasons.addAll(res.reasons)
                DirectImageResult.NoKeysConfigured -> Unit
            }
        }

        if (!triedAny) {
            DirectImageResult.NoKeysConfigured
        } else {
            DirectImageResult.Failure(reasons.ifEmpty { listOf("Direct image provider keys returned no raster image.") })
        }
    }

    @JvmOverloads
    suspend fun generateWithGeminiKey(
        context: Context,
        apiKey: String,
        prompt: String,
        aspectRatio: String = "1:1",
        attachedImageBase64: String? = null,
        baseUrlOverride: String? = null,
        httpClientOverride: OkHttpClient? = null,
        urlValidator: (String) -> UrlValidationResult = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
    ): DirectImageResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) return@withContext DirectImageResult.NoKeysConfigured

        val activeClient = httpClientOverride ?: client
        val baseUrl = (baseUrlOverride ?: DEFAULT_GEMINI_BASE_URL).trimEnd('/')
        val allowTestHttp = isLoopbackTestHttp(baseUrlOverride, baseUrl)

        val candidateModels = listOf(
            ModelCatalog.GEMINI_IMAGE_MODEL,
            ModelCatalog.GEMINI_PRO_IMAGE_MODEL,
            ModelCatalog.GEMINI_FLASH_LITE_IMAGE_MODEL
        )
        val reasons = mutableListOf<String>()

        val partsArr = JSONArray().apply {
            val cleanB64 = attachedImageBase64?.substringAfter("base64,", attachedImageBase64)?.trim()
            if (!cleanB64.isNullOrBlank()) {
                val decodedOk = runCatching {
                    val raw = Base64.decode(cleanB64, Base64.DEFAULT)
                    raw.isNotEmpty() && BitmapFactory.decodeByteArray(raw, 0, raw.size) != null
                }.getOrDefault(false)
                if (decodedOk) {
                    put(
                        JSONObject().apply {
                            put(
                                "inlineData",
                                JSONObject().apply {
                                    put("mimeType", "image/jpeg")
                                    put("data", cleanB64)
                                }
                            )
                        }
                    )
                }
            }
            val editPrefix = if (!attachedImageBase64.isNullOrBlank()) {
                "Edit the attached image accurately according to this instruction and return the edited image: "
            } else {
                ""
            }
            put(
                JSONObject().apply {
                    put("text", "$editPrefix$prompt".take(2000))
                }
            )
        }

        val reqBodyJson = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", partsArr)
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
                    put(
                        "imageConfig",
                        JSONObject().apply {
                            put(
                                "aspectRatio",
                                when (aspectRatio.trim()) {
                                    "16:9" -> "16:9"
                                    "9:16" -> "9:16"
                                    else -> "1:1"
                                }
                            )
                        }
                    )
                }
            )
        }.toString()

        for (modelId in candidateModels) {
            try {
                val url = "$baseUrl/v1beta/models/$modelId:generateContent"
                val request = Request.Builder()
                    .url(url)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("x-goog-api-key", cleanKey)
                    .post(reqBodyJson.toRequestBody("application/json".toMediaType()))
                    .build()

                executeChecked(activeClient, request, allowTestHttp, urlValidator).use { resp ->
                    val raw = resp.readBounded(NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES)
                    if (!resp.isSuccessful) {
                        val msg = extractErrorMessage(raw).ifBlank { "HTTP ${resp.code}" }
                        reasons.add("Gemini ($modelId): $msg")
                        if (resp.code == 401) {
                            return@withContext DirectImageResult.Failure(reasons)
                        }
                        continue
                    }

                    val json = JSONObject(raw)
                    val respParts = json.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?: JSONArray()

                    var caption = ""
                    var imageB64: String? = null
                    for (i in 0 until respParts.length()) {
                        val part = respParts.optJSONObject(i) ?: continue
                        val txt = part.optString("text", "").trim()
                        if (txt.isNotBlank()) {
                            caption = if (caption.isBlank()) txt else "$caption\n$txt"
                        }
                        val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                        val b64 = inline?.optString("data", "")?.trim().orEmpty()
                        if (b64.isNotBlank()) {
                            imageB64 = b64
                            break
                        }
                    }

                    if (!imageB64.isNullOrBlank()) {
                        val saved = decodeAndSaveVerifiedImage(context, imageB64, "gemini_byok")
                        if (saved != null) {
                            return@withContext DirectImageResult.Success(
                                file = saved,
                                caption = caption.take(280),
                                engineName = "Gemini API Studio ($modelId)",
                                modelUsed = "$modelId (BYOK) 🎨"
                            )
                        }
                    }
                    reasons.add("Gemini ($modelId): returned no valid image bytes.")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Gemini direct image attempt failed for $modelId: ${e.message}")
                reasons.add("Gemini ($modelId): ${e.message ?: "Request failed"}")
            }
        }

        DirectImageResult.Failure(reasons.ifEmpty { listOf("Gemini BYOK image generation failed.") })
    }

    @JvmOverloads
    suspend fun generateOrEditWithOpenAiKey(
        context: Context,
        apiKey: String,
        prompt: String,
        aspectRatio: String = "1:1",
        attachedImageBase64: String? = null,
        baseUrlOverride: String? = null,
        httpClientOverride: OkHttpClient? = null,
        urlValidator: (String) -> UrlValidationResult = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
    ): DirectImageResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) return@withContext DirectImageResult.NoKeysConfigured

        val activeClient = httpClientOverride ?: client
        val baseUrl = (baseUrlOverride ?: DEFAULT_OPENAI_BASE_URL).trimEnd('/')
        val allowTestHttp = isLoopbackTestHttp(baseUrlOverride, baseUrl)
        val reasons = mutableListOf<String>()

        val cleanRefBytes = attachedImageBase64
            ?.substringAfter("base64,", attachedImageBase64)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { b64 ->
                runCatching {
                    val decoded = Base64.decode(b64, Base64.DEFAULT)
                    val bmp = BitmapFactory.decodeByteArray(decoded, 0, decoded.size)
                    if (bmp != null) {
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.PNG, 92, baos)
                        bmp.recycle()
                        baos.toByteArray()
                    } else null
                }.getOrNull()
            }

        if (cleanRefBytes != null && cleanRefBytes.isNotEmpty()) {
            val editSize = when (aspectRatio.trim()) {
                "16:9" -> "1536x1024"
                "9:16" -> "1024x1536"
                else -> "1024x1024"
            }
            try {
                val multipart = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("model", ModelCatalog.OPENAI_IMAGE_MODEL)
                    .addFormDataPart("prompt", prompt.take(2000))
                    .addFormDataPart("size", editSize)
                    .addFormDataPart(
                        "image",
                        "reference.png",
                        cleanRefBytes.toRequestBody("image/png".toMediaType())
                    )
                    .build()

                val editReq = Request.Builder()
                    .url("$baseUrl/v1/images/edits")
                    .addHeader("Authorization", "Bearer $cleanKey")
                    .post(multipart)
                    .build()

                executeChecked(activeClient, editReq, allowTestHttp, urlValidator).use { resp ->
                    val raw = resp.readBounded(NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES)
                    if (resp.isSuccessful) {
                        val file = extractAndSaveOpenAiImage(
                            context = context,
                            rawJson = raw,
                            prefix = "openai_edit",
                            activeClient = activeClient,
                            urlValidator = urlValidator
                        )
                        if (file != null) {
                            return@withContext DirectImageResult.Success(
                                file = file,
                                caption = "",
                                engineName = "OpenAI ${ModelCatalog.OPENAI_IMAGE_MODEL}",
                                modelUsed = "${ModelCatalog.OPENAI_IMAGE_MODEL} Edit 🎨"
                            )
                        }
                        reasons.add("OpenAI Edit returned invalid image payload.")
                    } else {
                        val msg = extractErrorMessage(raw).ifBlank { "HTTP ${resp.code}" }
                        reasons.add("OpenAI Edit: $msg")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "OpenAI image edit failed: ${e.message}")
                reasons.add("OpenAI Edit: ${e.message ?: "Request failed"}")
            }
        }

        val models = listOf(
            ModelCatalog.OPENAI_IMAGE_MODEL,
            ModelCatalog.OPENAI_IMAGE_FAST_MODEL,
            ModelCatalog.OPENAI_DALLE3_MODEL
        )
        for (modelId in models) {
            val size = when {
                modelId == ModelCatalog.OPENAI_DALLE3_MODEL && aspectRatio.trim() == "16:9" -> "1792x1024"
                modelId == ModelCatalog.OPENAI_DALLE3_MODEL && aspectRatio.trim() == "9:16" -> "1024x1792"
                aspectRatio.trim() == "16:9" -> "1536x1024"
                aspectRatio.trim() == "9:16" -> "1024x1536"
                else -> "1024x1024"
            }

            val bodyJson = JSONObject().apply {
                put("model", modelId)
                put("prompt", prompt.take(3500))
                put("n", 1)
                put("size", size)
                if (modelId == ModelCatalog.OPENAI_DALLE3_MODEL) {
                    put("response_format", "b64_json")
                }
            }.toString()

            try {
                val req = Request.Builder()
                    .url("$baseUrl/v1/images/generations")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Authorization", "Bearer $cleanKey")
                    .post(bodyJson.toRequestBody("application/json".toMediaType()))
                    .build()

                executeChecked(activeClient, req, allowTestHttp, urlValidator).use { resp ->
                    val raw = resp.readBounded(NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES)
                    if (!resp.isSuccessful) {
                        val msg = extractErrorMessage(raw).ifBlank { "HTTP ${resp.code}" }
                        reasons.add("OpenAI ($modelId): $msg")
                        if (resp.code == 401 || resp.code == 403) {
                            return@withContext DirectImageResult.Failure(reasons)
                        }
                        continue
                    }

                    val file = extractAndSaveOpenAiImage(
                        context = context,
                        rawJson = raw,
                        prefix = "openai_img",
                        activeClient = activeClient,
                        urlValidator = urlValidator
                    )
                    if (file != null) {
                        return@withContext DirectImageResult.Success(
                            file = file,
                            caption = "",
                            engineName = "OpenAI ($modelId)",
                            modelUsed = "$modelId 🎨"
                        )
                    }
                    reasons.add("OpenAI ($modelId): response lacked valid image output.")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "OpenAI image generation failed ($modelId): ${e.message}")
                reasons.add("OpenAI ($modelId): ${e.message ?: "Request failed"}")
            }
        }

        DirectImageResult.Failure(reasons.ifEmpty { listOf("OpenAI image generation failed.") })
    }

    @JvmOverloads
    suspend fun generateWithHuggingFaceKey(
        context: Context,
        apiKey: String,
        prompt: String,
        aspectRatio: String = "1:1",
        baseUrlOverride: String? = null,
        httpClientOverride: OkHttpClient? = null,
        urlValidator: (String) -> UrlValidationResult = { NetworkSecurityHelper.validatePublicHttpsUrl(it) }
    ): DirectImageResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) return@withContext DirectImageResult.NoKeysConfigured

        val activeClient = httpClientOverride ?: client
        val baseUrl = (baseUrlOverride ?: DEFAULT_HF_BASE_URL).trimEnd('/')
        val allowTestHttp = isLoopbackTestHttp(baseUrlOverride, baseUrl)

        val (width, height) = when (aspectRatio.trim()) {
            "16:9" -> 1024 to 576
            "9:16" -> 576 to 1024
            else -> 768 to 768
        }

        val bodyJson = JSONObject().apply {
            put("inputs", prompt.take(1200))
            put(
                "parameters",
                JSONObject().apply {
                    put("width", width)
                    put("height", height)
                }
            )
        }.toString()

        val url = "$baseUrl/hf-inference/models/${ModelCatalog.HF_FLUX_IMAGE_MODEL}"
        val outDir = File(context.filesDir, "generated_images").apply { if (!exists()) mkdirs() }
        val outFile = File(outDir, "ayra_flux_${System.currentTimeMillis()}.png")

        return@withContext try {
            val req = Request.Builder()
                .url(url)
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "image/png")
                .addHeader("Authorization", "Bearer $cleanKey")
                .post(bodyJson.toRequestBody("application/json".toMediaType()))
                .build()

            executeChecked(activeClient, req, allowTestHttp, urlValidator).use { resp ->
                if (!resp.isSuccessful) {
                    val errRaw = runCatching { resp.readBounded(64 * 1024L, truncateOnOverflow = true) }.getOrDefault("")
                    val msg = extractErrorMessage(errRaw).ifBlank { "HTTP ${resp.code}" }
                    return@withContext DirectImageResult.Failure(listOf("Hugging Face FLUX.1: $msg"))
                }
                val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
                if (contentType.contains("json") || contentType.startsWith("text/")) {
                    val errRaw = runCatching { resp.readBounded(64 * 1024L, truncateOnOverflow = true) }.getOrDefault("")
                    val msg = extractErrorMessage(errRaw).ifBlank { "Unexpected text/JSON response" }
                    return@withContext DirectImageResult.Failure(listOf("Hugging Face FLUX.1: $msg"))
                }
                NetworkSecurityHelper.copyBoundedToFile(
                    response = resp,
                    destFile = outFile,
                    maxBytes = NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES
                )
            }

            if (isVerifiedBitmapFile(outFile)) {
                DirectImageResult.Success(
                    file = outFile,
                    caption = "",
                    engineName = "Hugging Face FLUX.1-schnell",
                    modelUsed = "FLUX.1-schnell (HF) 🎨"
                )
            } else {
                outFile.delete()
                DirectImageResult.Failure(listOf("Hugging Face returned corrupted or empty image bytes."))
            }
        } catch (ce: CancellationException) {
            outFile.delete()
            throw ce
        } catch (e: Exception) {
            outFile.delete()
            Log.w(TAG, "HuggingFace image generation failed: ${e.message}")
            DirectImageResult.Failure(listOf("Hugging Face FLUX.1: ${e.message ?: "Request failed"}"))
        }
    }

    private fun extractAndSaveOpenAiImage(
        context: Context,
        rawJson: String,
        prefix: String,
        activeClient: OkHttpClient,
        urlValidator: (String) -> UrlValidationResult
    ): File? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val first = root.optJSONArray("data")?.optJSONObject(0) ?: return null
        val b64 = first.optString("b64_json", "").trim()
        if (b64.isNotBlank()) {
            return decodeAndSaveVerifiedImage(context, b64, prefix)
        }
        val imageUrl = first.optString("url", "").trim()
        if (imageUrl.isNotBlank()) {
            return AiMediaPromptSynthesizer.downloadAndVerifyImageToLocalFile(
                context = context,
                imageUrl = imageUrl,
                httpClient = activeClient,
                urlValidator = urlValidator
            ).getOrNull()
        }
        return null
    }

    private fun decodeAndSaveVerifiedImage(
        context: Context,
        base64Payload: String,
        prefix: String
    ): File? {
        val outDir = File(context.filesDir, "generated_images").apply { if (!exists()) mkdirs() }
        val outFile = File(outDir, "ayra_${prefix}_${System.currentTimeMillis()}.png")
        return try {
            val cleanB64 = base64Payload.substringAfter("base64,", base64Payload).trim()
            val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
            if (bytes.isEmpty()) return null
            FileOutputStream(outFile).use { fos -> fos.write(bytes) }
            if (isVerifiedBitmapFile(outFile)) {
                outFile
            } else {
                outFile.delete()
                null
            }
        } catch (e: Exception) {
            outFile.delete()
            Log.w(TAG, "Failed decoding generated image bytes ($prefix): ${e.message}")
            null
        }
    }

    private fun isVerifiedBitmapFile(file: File): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private fun extractErrorMessage(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val obj = JSONObject(trimmed)
            obj.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
                ?: obj.optString("error").takeIf { it.isNotBlank() }
                ?: ""
        }.getOrDefault("").take(140)
    }

    private fun isLoopbackTestHttp(baseUrlOverride: String?, baseUrl: String): Boolean {
        return !baseUrlOverride.isNullOrBlank() &&
            (baseUrl.startsWith("http://127.0.0.1") || baseUrl.startsWith("http://localhost"))
    }

    private fun executeChecked(
        client: OkHttpClient,
        request: Request,
        allowTestHttp: Boolean,
        urlValidator: (String) -> UrlValidationResult
    ): okhttp3.Response {
        return if (allowTestHttp) {
            client.newCall(request).execute()
        } else {
            NetworkSecurityHelper.executePublicHttpsWithValidatedRedirects(
                client = client,
                initialRequest = request,
                urlValidator = urlValidator
            )
        }
    }
}
