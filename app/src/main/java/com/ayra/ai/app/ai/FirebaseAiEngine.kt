package com.ayra.ai.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.AiUsageTracker
import com.ayra.ai.app.ai.providers.ModelCatalog
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.security.NetworkConnectivityManager
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AspectRatio
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.GenerationConfig
import com.google.firebase.ai.type.ImageConfig
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ImageSize
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream

data class FirebaseTextResult(
    val text: String,
    val error: Exception? = null,
    val usedGoogleSearchGrounding: Boolean = false
)

sealed class FirebaseImageResult {
    data class Success(
        val file: File,
        val caption: String,
        val modelUsed: String
    ) : FirebaseImageResult()

    data class Failure(
        val userMessage: String,
        val isQuotaOrBilling: Boolean = false
    ) : FirebaseImageResult()
}

enum class FirebaseSelfTestOutcome {
    PASS,
    QUOTA_EXCEEDED,
    TIMEOUT,
    AUTH_FAILED,
    APP_CHECK_FAILED,
    NETWORK_ERROR,
    OFFLINE,
    API_DISABLED,
    UNAVAILABLE
}

data class FirebaseSelfTestResult(
    val outcome: FirebaseSelfTestOutcome,
    val latencyMs: Long,
    val detail: String
)

/**
 * Unified Firebase AI Logic engine providing Gemini frontier models
 * (text, streaming, Google Search grounding, multimodal vision, audio transcription,
 * and Nano Banana 2.1 / Gemini 3 Pro / Flash-Lite Image generation & editing).
 */
class FirebaseAiEngine(private val context: Context?) {

    companion object {
        private const val TAG = "FirebaseAiEngine"

        const val MODEL_FLASH = ModelCatalog.GEMINI_FLASH_MODEL
        const val MODEL_HYDROGEN = ModelCatalog.GEMINI_HYDROGEN_MODEL
        const val MODEL_FAST_LITE = ModelCatalog.GEMINI_FAST_LITE_MODEL
        const val MODEL_PRO_REASONING = ModelCatalog.GEMINI_PRO_MODEL
        const val MODEL_IMAGE = ModelCatalog.GEMINI_IMAGE_MODEL
        const val MODEL_PRO_IMAGE = ModelCatalog.GEMINI_PRO_IMAGE_MODEL
        const val MODEL_IMAGE_LITE = ModelCatalog.GEMINI_FLASH_LITE_IMAGE_MODEL
        const val MODEL_LIVE = ModelCatalog.GEMINI_LIVE_MODEL

        private const val STREAM_SEARCH_TIMEOUT_MS = 25_000L
        private const val UNARY_SEARCH_TIMEOUT_MS = 22_000L
        private const val TEXT_TIMEOUT_MS = 45_000L
        private const val IMAGE_TIMEOUT_MS = 60_000L
        private const val SELF_TEST_TIMEOUT_MS = 10_000L

        fun isAvailable(context: Context?): Boolean {
            if (context == null) return false
            if (com.ayra.ai.app.data.AyraPreferences.isLocalOnlyAiModeEnabled(context)) return false
            return runCatching {
                FirebaseApp.getApps(context.applicationContext).isNotEmpty()
            }.getOrDefault(false)
        }

        fun decodeBase64ToBitmap(base64: String?): Bitmap? {
            if (base64.isNullOrBlank()) return null
            return runCatching {
                val cleanB64 = base64.substringAfter("base64,", base64).trim()
                val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
                if (bytes.isEmpty()) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                val maxEdge = 2048
                while ((bounds.outWidth / sample) > maxEdge || (bounds.outHeight / sample) > maxEdge) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            }.getOrNull()
        }

        internal fun isFatalNonRecoverableError(
            e: Throwable,
            candidateModel: String = MODEL_FLASH,
            useSearchGrounding: Boolean = false
        ): Boolean {
            if (e is java.net.UnknownHostException || e is java.net.ConnectException) return true
            val msg = (e.message ?: e.localizedMessage ?: "").lowercase()
            if (msg.contains("unable to resolve host") ||
                msg.contains("no address associated with hostname") ||
                msg.contains("401") ||
                msg.contains("appcheck") ||
                msg.contains("app check") ||
                msg.contains("attestation") ||
                msg.contains("api key not valid")
            ) {
                return true
            }
            // Blaze-gated Pro/Hydrogen models, 404/NOT_FOUND, or Search Grounding must gracefully fall back to Spark Flash/Lite ungrounded
            if (useSearchGrounding ||
                candidateModel == MODEL_PRO_REASONING ||
                candidateModel == MODEL_HYDROGEN ||
                candidateModel == MODEL_FLASH ||
                msg.contains("404") ||
                msg.contains("not found") ||
                msg.contains("not_found")
            ) {
                return false
            }
            return msg.contains("403") || msg.contains("billing") || msg.contains("permission denied")
        }

        internal fun isImageConfigUnsupportedError(e: Throwable): Boolean {
            val msg = (e.message ?: e.localizedMessage ?: "").lowercase()
            if (msg.contains("quota") ||
                msg.contains("billing") ||
                msg.contains("permission_denied") ||
                msg.contains("resource_exhausted") ||
                msg.contains("429") ||
                msg.contains("403") ||
                msg.contains("401") ||
                msg.contains("appcheck") ||
                msg.contains("app check") ||
                msg.contains("attestation")
            ) {
                return false
            }
            return msg.contains("400") ||
                msg.contains("invalid_argument") ||
                msg.contains("invalid argument") ||
                msg.contains("image_config") ||
                msg.contains("imageconfig") ||
                msg.contains("aspect_ratio") ||
                msg.contains("aspectratio") ||
                msg.contains("image_size") ||
                msg.contains("imagesize") ||
                msg.contains("unsupported") ||
                msg.contains("response_modalities")
        }
    }

    private val aiClient by lazy {
        Firebase.ai(backend = GenerativeBackend.googleAI())
    }

    fun selectModelForTask(
        modelTier: String,
        prompt: String,
        preferReasoning: Boolean = false
    ): String {
        val tierLower = modelTier.trim().lowercase()
        return when {
            tierLower in setOf("gemini_pro", "reasoning", "quality", "best_quality", "deep_analysis") -> MODEL_PRO_REASONING
            tierLower in setOf("fast", "flash_lite", "lite") -> MODEL_FAST_LITE
            tierLower == "gemini_flash" -> MODEL_FLASH
            else -> MODEL_HYDROGEN
        }
    }

    internal fun modelFallbackChain(requestedModel: String): List<String> {
        val clean = requestedModel.trim().ifBlank { MODEL_FLASH }
        return when (clean) {
            MODEL_PRO_REASONING -> listOf(MODEL_PRO_REASONING, MODEL_HYDROGEN, MODEL_FLASH, MODEL_FAST_LITE, ModelCatalog.GEMINI_GEMMA4_MODEL)
            MODEL_HYDROGEN -> listOf(MODEL_HYDROGEN, MODEL_FLASH, MODEL_FAST_LITE, ModelCatalog.GEMINI_GEMMA4_MODEL)
            MODEL_FLASH -> listOf(MODEL_FLASH, MODEL_FAST_LITE, ModelCatalog.GEMINI_GEMMA4_MODEL)
            MODEL_FAST_LITE -> listOf(MODEL_FAST_LITE, MODEL_FLASH, ModelCatalog.GEMINI_GEMMA4_MODEL)
            else -> listOf(clean, MODEL_FLASH, MODEL_FAST_LITE, ModelCatalog.GEMINI_GEMMA4_MODEL).distinct()
        }
    }

    private fun buildTextGenerationConfig(candidateModel: String): GenerationConfig? {
        if (candidateModel.startsWith("gemma", ignoreCase = true)) return null
        val level = if (candidateModel == MODEL_FAST_LITE) ThinkingLevel.MINIMAL else ThinkingLevel.LOW
        return generationConfig {
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        }
    }

    suspend fun runStartupSelfTest(appContext: Context): FirebaseSelfTestResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        if (!NetworkConnectivityManager.canAttemptNetworkRequests(appContext)) {
            return@withContext FirebaseSelfTestResult(
                outcome = FirebaseSelfTestOutcome.OFFLINE,
                latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                detail = "OS reports offline or captive portal connection."
            )
        }
        if (!isAvailable(appContext)) {
            return@withContext FirebaseSelfTestResult(
                outcome = FirebaseSelfTestOutcome.UNAVAILABLE,
                latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                detail = "FirebaseApp unavailable or blocked by Local-Only mode."
            )
        }
        val probeModels = listOf(MODEL_FAST_LITE, MODEL_FLASH, MODEL_HYDROGEN)
        var lastError: Exception? = null
        for (probeModel in probeModels) {
            try {
                val reply = withTimeout(SELF_TEST_TIMEOUT_MS) {
                    val model = aiClient.generativeModel(
                        modelName = probeModel,
                        generationConfig = buildTextGenerationConfig(probeModel)
                    )
                    model.generateContent(content { text("Reply ONLY with: OK") }).text?.trim().orEmpty()
                }
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (reply.isNotBlank()) {
                    AiUsageTracker.recordCall(appContext, AiProviderType.GEMINI, true, elapsed)
                    return@withContext FirebaseSelfTestResult(
                        outcome = FirebaseSelfTestOutcome.PASS,
                        latencyMs = elapsed,
                        detail = "Firebase AI Logic reachable ($probeModel)"
                    )
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastError = com.ayra.ai.app.ai.providers.ProviderError.Timeout("Self-test timed out ($probeModel).")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val msg = (e.message ?: e.localizedMessage ?: "").lowercase()
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                when {
                    msg.contains("appcheck") || msg.contains("app check") || msg.contains("attestation") ->
                        return@withContext FirebaseSelfTestResult(FirebaseSelfTestOutcome.APP_CHECK_FAILED, elapsed, e.message ?: "App Check failed")
                    msg.contains("401") || msg.contains("api key") || msg.contains("unauthenticated") ->
                        return@withContext FirebaseSelfTestResult(FirebaseSelfTestOutcome.AUTH_FAILED, elapsed, e.message ?: "Firebase auth failed")
                    msg.contains("429") || msg.contains("quota") || msg.contains("resource_exhausted") ->
                        return@withContext FirebaseSelfTestResult(FirebaseSelfTestOutcome.QUOTA_EXCEEDED, elapsed, e.message ?: "Quota exceeded")
                    msg.contains("api has not been used") || msg.contains("disabled") || msg.contains("service_disabled") ->
                        return@withContext FirebaseSelfTestResult(FirebaseSelfTestOutcome.API_DISABLED, elapsed, e.message ?: "Firebase AI API disabled")
                    e is java.net.UnknownHostException || e is java.net.ConnectException || msg.contains("unable to resolve host") ->
                        return@withContext FirebaseSelfTestResult(FirebaseSelfTestOutcome.NETWORK_ERROR, elapsed, e.message ?: "Network resolution failed")
                }
            }
        }
        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val outcome = if (lastError is com.ayra.ai.app.ai.providers.ProviderError.Timeout) {
            FirebaseSelfTestOutcome.TIMEOUT
        } else {
            FirebaseSelfTestOutcome.UNAVAILABLE
        }
        FirebaseSelfTestResult(
            outcome = outcome,
            latencyMs = elapsed,
            detail = lastError?.localizedMessage ?: lastError?.message ?: "Empty probe response"
        )
    }

    suspend fun generateText(
        prompt: String,
        systemPrompt: String = "",
        history: List<ChatMessage> = emptyList(),
        imageBase64: String? = null,
        modelName: String = MODEL_FLASH,
        enableSearchGrounding: Boolean = false
    ): String = generateTextDetailed(
        prompt = prompt,
        systemPrompt = systemPrompt,
        history = history,
        imageBase64 = imageBase64,
        modelName = modelName,
        enableSearchGrounding = enableSearchGrounding
    ).text

    suspend fun generateTextDetailed(
        prompt: String,
        systemPrompt: String = "",
        history: List<ChatMessage> = emptyList(),
        imageBase64: String? = null,
        modelName: String = MODEL_FLASH,
        enableSearchGrounding: Boolean = false
    ): FirebaseTextResult = withContext(Dispatchers.IO) {
        if (!isAvailable(context)) {
            return@withContext FirebaseTextResult(
                text = "",
                error = IllegalStateException("Firebase AI Logic is not available in this session.")
            )
        }
        val bitmap = decodeBase64ToBitmap(imageBase64)
        val fullPrompt = buildHistoryAugmentedPrompt(prompt, history)
        val candidates = modelFallbackChain(modelName)
        var lastError: Exception? = null

        candidateLoop@ for (candidateModel in candidates) {
            val groundingAttempts = if (enableSearchGrounding) listOf(true, false) else listOf(false)
            for (useSearch in groundingAttempts) {
                val startMs = System.currentTimeMillis()
                val attemptTimeout = if (useSearch) UNARY_SEARCH_TIMEOUT_MS else TEXT_TIMEOUT_MS
                try {
                    val response = withTimeout(attemptTimeout) {
                        val tools = if (useSearch) listOf(Tool.googleSearch()) else null
                        val model = aiClient.generativeModel(
                            modelName = candidateModel,
                            generationConfig = buildTextGenerationConfig(candidateModel),
                            systemInstruction = if (systemPrompt.isNotBlank()) content { text(systemPrompt) } else null,
                            tools = tools
                        )
                        val inputContent = content {
                            text(fullPrompt)
                            if (bitmap != null) {
                                image(bitmap)
                            }
                        }
                        model.generateContent(inputContent)
                    }
                    val rawText = response.text?.trim().orEmpty()
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    if (rawText.isNotBlank()) {
                        val sourcesSuffix = formatGroundingSourcesBlock(response, existingText = rawText)
                        val finalText = if (sourcesSuffix.isNotBlank()) "$rawText$sourcesSuffix" else rawText
                        AiUsageTracker.recordCall(context, AiProviderType.GEMINI, true, elapsed)
                        return@withContext FirebaseTextResult(
                            text = finalText,
                            error = null,
                            usedGoogleSearchGrounding = useSearch
                        )
                    }
                } catch (e: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    lastError = com.ayra.ai.app.ai.providers.ProviderError.Timeout(
                        "Firebase AI request timed out for $candidateModel (search=$useSearch)."
                    )
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    AiUsageTracker.recordCall(context, AiProviderType.GEMINI, false, elapsed)
                    Log.w(TAG, "generateText timed out for $candidateModel (search=$useSearch)")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    AiUsageTracker.recordCall(context, AiProviderType.GEMINI, false, elapsed)
                    Log.w(TAG, "generateText failed for $candidateModel (search=$useSearch): ${e.message}")
                    if (isFatalNonRecoverableError(e, candidateModel, useSearch)) {
                        break@candidateLoop
                    }
                }
            }
        }
        FirebaseTextResult(text = "", error = lastError)
    }

    private fun formatGroundingSourcesBlock(
        response: com.google.firebase.ai.type.GenerateContentResponse?,
        existingText: String
    ): String {
        val metadata = response?.candidates?.firstOrNull()?.groundingMetadata ?: return ""
        val webChunks = metadata.groundingChunks
            .mapNotNull { it.web }
            .filter { !it.uri.isNullOrBlank() && (it.uri!!.startsWith("https://") || it.uri!!.startsWith("http://")) }
            .distinctBy { it.uri }
            .take(5)
        if (webChunks.isEmpty()) return ""
        // Skip duplicate block if model or wiki context already included clickable links for these URLs
        if (webChunks.all { existingText.contains(it.uri!!, ignoreCase = true) }) return ""
        return buildString {
            append("\n\n### 🌐 Verified Live Web Sources\n")
            webChunks.forEach { web ->
                val uri = web.uri!!.trim()
                val title = web.title?.trim()?.takeIf { it.isNotBlank() }
                    ?: web.domain?.trim()?.takeIf { it.isNotBlank() }
                    ?: uri
                append("• [").append(title.replace("[", "(").replace("]", ")")).append("](").append(uri).append(")\n")
            }
        }.trimEnd()
    }

    fun streamText(
        prompt: String,
        systemPrompt: String = "",
        history: List<ChatMessage> = emptyList(),
        imageBase64: String? = null,
        modelName: String = MODEL_FLASH,
        enableSearchGrounding: Boolean = false,
        onSearchGroundingOutcome: ((Boolean) -> Unit)? = null
    ): Flow<String> = flow {
        if (!isAvailable(context)) {
            throw IllegalStateException("Firebase AI Logic is not available or disabled in Local-Only mode.")
        }
        val bitmap = decodeBase64ToBitmap(imageBase64)
        val fullPrompt = buildHistoryAugmentedPrompt(prompt, history)
        val candidates = modelFallbackChain(modelName)
        var lastError: Exception? = null
        var hitFatalError = false
        var emittedAnyChunkGlobally = false

        suspend fun collectStream(candidateModel: String, useSearch: Boolean): Boolean {
            val startMs = System.currentTimeMillis()
            val tools = if (useSearch) listOf(Tool.googleSearch()) else null
            val model = aiClient.generativeModel(
                modelName = candidateModel,
                generationConfig = buildTextGenerationConfig(candidateModel),
                systemInstruction = if (systemPrompt.isNotBlank()) content { text(systemPrompt) } else null,
                tools = tools
            )
            val inputContent = content {
                text(fullPrompt)
                if (bitmap != null) {
                    image(bitmap)
                }
            }
            var emittedAny = false
            val streamedSoFar = StringBuilder()
            var lastChunkResponse: com.google.firebase.ai.type.GenerateContentResponse? = null
            var bestGroundingResponse: com.google.firebase.ai.type.GenerateContentResponse? = null
            val attemptTimeout = if (useSearch) STREAM_SEARCH_TIMEOUT_MS else TEXT_TIMEOUT_MS
            withTimeout(attemptTimeout) {
                model.generateContentStream(inputContent).collect { chunk ->
                    lastChunkResponse = chunk
                    if (chunk.candidates.firstOrNull()?.groundingMetadata?.groundingChunks?.isNotEmpty() == true) {
                        bestGroundingResponse = chunk
                    }
                    val txt = chunk.text
                    if (!txt.isNullOrEmpty()) {
                        emittedAny = true
                        emittedAnyChunkGlobally = true
                        streamedSoFar.append(txt)
                        emit(txt)
                    }
                }
            }
            if (emittedAny && useSearch) {
                val sourcesSuffix = formatGroundingSourcesBlock(
                    bestGroundingResponse ?: lastChunkResponse,
                    existingText = streamedSoFar.toString()
                )
                if (sourcesSuffix.isNotBlank()) {
                    emit(sourcesSuffix)
                }
            }
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            if (emittedAny) {
                AiUsageTracker.recordCall(context, AiProviderType.GEMINI, true, elapsed)
                onSearchGroundingOutcome?.invoke(useSearch)
            }
            return emittedAny
        }

        candidateLoop@ for (candidateModel in candidates) {
            val groundingAttempts = if (enableSearchGrounding) listOf(true, false) else listOf(false)
            for (useSearch in groundingAttempts) {
                val attemptStart = System.currentTimeMillis()
                try {
                    if (collectStream(candidateModel, useSearch)) {
                        return@flow
                    }
                } catch (e: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    val elapsed = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                    AiUsageTracker.recordCall(context, AiProviderType.GEMINI, emittedAnyChunkGlobally, elapsed)
                    if (emittedAnyChunkGlobally) {
                        Log.w(TAG, "streamText timed out after partial emission; completing cleanly without duplicate fallback")
                        return@flow
                    }
                    lastError = com.ayra.ai.app.ai.providers.ProviderError.Timeout(
                        "Firebase AI stream timed out for $candidateModel (search=$useSearch)."
                    )
                    Log.w(TAG, "streamText timed out for $candidateModel (search=$useSearch)")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val elapsed = (System.currentTimeMillis() - attemptStart).coerceAtLeast(1L)
                    AiUsageTracker.recordCall(context, AiProviderType.GEMINI, emittedAnyChunkGlobally, elapsed)
                    if (emittedAnyChunkGlobally) {
                        Log.w(TAG, "streamText ended mid-stream after partial emission (${e.message}); completing cleanly")
                        return@flow
                    }
                    lastError = e
                    Log.e(TAG, "streamText failed for $candidateModel (search=$useSearch): ${e.message}", e)
                    if (isFatalNonRecoverableError(e, candidateModel, useSearch)) {
                        hitFatalError = true
                        break@candidateLoop
                    }
                }
            }
        }

        // Unary fallback on default free-tier Flash without search ONLY if nothing was emitted yet
        if (!hitFatalError && !emittedAnyChunkGlobally) {
            val unaryStart = System.currentTimeMillis()
            try {
                val fallbackModel = aiClient.generativeModel(
                    modelName = MODEL_FLASH,
                    generationConfig = buildTextGenerationConfig(MODEL_FLASH),
                    systemInstruction = if (systemPrompt.isNotBlank()) content { text(systemPrompt) } else null
                )
                val unaryInput = content {
                    text(fullPrompt)
                    if (bitmap != null) {
                        image(bitmap)
                    }
                }
                val unaryText = withTimeout(TEXT_TIMEOUT_MS) {
                    fallbackModel.generateContent(unaryInput).text?.trim().orEmpty()
                }
                if (unaryText.isNotBlank()) {
                    val elapsed = (System.currentTimeMillis() - unaryStart).coerceAtLeast(1L)
                    AiUsageTracker.recordCall(context, AiProviderType.GEMINI, true, elapsed)
                    onSearchGroundingOutcome?.invoke(false)
                    emit(unaryText)
                    return@flow
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastError = com.ayra.ai.app.ai.providers.ProviderError.Timeout(
                    "Firebase AI unary fallback timed out for $MODEL_FLASH."
                )
                val elapsed = (System.currentTimeMillis() - unaryStart).coerceAtLeast(1L)
                AiUsageTracker.recordCall(context, AiProviderType.GEMINI, false, elapsed)
                Log.w(TAG, "unary fallback timed out for $MODEL_FLASH")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val elapsed = (System.currentTimeMillis() - unaryStart).coerceAtLeast(1L)
                AiUsageTracker.recordCall(context, AiProviderType.GEMINI, false, elapsed)
                Log.e(TAG, "unary fallback failed for $MODEL_FLASH: ${e.message}", e)
            }
        }

        throw (lastError ?: IllegalStateException("Gemini returned an empty response."))
    }.flowOn(Dispatchers.IO)

    /**
     * Generates a brand-new image or edits an attached photo using Nano Banana 2.1, Gemini 3 Pro Image,
     * and Gemini 3.1 Flash-Lite Image fallback. Automatically retries once with minimal IMAGE-only
     * config when a model rejects imageConfig (HTTP 400 / invalid_argument).
     */
    suspend fun generateOrEditImage(
        prompt: String,
        attachedImageBase64: String? = null,
        aspectRatio: String = "1:1"
    ): FirebaseImageResult = withContext(Dispatchers.IO) {
        val appContext = context?.applicationContext
            ?: return@withContext FirebaseImageResult.Failure("Context unavailable for Firebase AI image generation.")

        if (!isAvailable(appContext)) {
            return@withContext FirebaseImageResult.Failure("Firebase AI Logic is not initialized.")
        }

        val resolvedAspect = when (aspectRatio.trim()) {
            "16:9" -> AspectRatio.LANDSCAPE_16x9
            "9:16" -> AspectRatio.PORTRAIT_9x16
            else -> AspectRatio.SQUARE_1x1
        }

        val imageCandidates = listOf(MODEL_IMAGE, MODEL_PRO_IMAGE, MODEL_IMAGE_LITE)
        var lastFailure: FirebaseImageResult.Failure? = null
        val sourceBitmap = decodeBase64ToBitmap(attachedImageBase64)

        suspend fun attemptModel(imgModel: String, includeImageConfig: Boolean): FirebaseImageResult {
            val config = if (includeImageConfig) {
                generationConfig {
                    responseModalities = listOf(ResponseModality.TEXT, ResponseModality.IMAGE)
                    imageConfig = ImageConfig.builder()
                        .setAspectRatio(resolvedAspect)
                        .setImageSize(ImageSize.SIZE_1K)
                        .build()
                }
            } else {
                generationConfig {
                    responseModalities = listOf(ResponseModality.IMAGE)
                }
            }
            return withTimeout(IMAGE_TIMEOUT_MS) {
                val startMs = System.currentTimeMillis()
                val model = aiClient.generativeModel(
                    modelName = imgModel,
                    generationConfig = config
                )
                val inputContent = content {
                    text(
                        if (sourceBitmap != null) {
                            "Edit and transform the provided image according to this instruction cleanly and photorealistically: $prompt"
                        } else {
                            prompt
                        }
                    )
                    if (sourceBitmap != null) {
                        image(sourceBitmap)
                    }
                }
                val response = model.generateContent(inputContent)
                val imagePart = response.candidates.firstOrNull()
                    ?.content?.parts
                    ?.filterIsInstance<ImagePart>()
                    ?.firstOrNull()

                val bitmap: Bitmap? = imagePart?.image
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (bitmap != null) {
                    val outDir = File(appContext.filesDir, "generated_images").apply {
                        if (!exists()) mkdirs()
                    }
                    val outFile = File(outDir, "ayra_img_${System.currentTimeMillis()}.png")
                    FileOutputStream(outFile).use { fos ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
                    }
                    AiUsageTracker.recordCall(appContext, AiProviderType.GEMINI, true, elapsed)
                    val label = when (imgModel) {
                        MODEL_IMAGE -> "Nano Banana 2.1 🎨"
                        MODEL_PRO_IMAGE -> "Gemini 3 Pro Image 🎨"
                        else -> "Gemini 3.1 Flash-Lite Image 🎨"
                    }
                    FirebaseImageResult.Success(
                        file = outFile,
                        caption = response.text?.trim().orEmpty(),
                        modelUsed = label
                    )
                } else {
                    AiUsageTracker.recordCall(appContext, AiProviderType.GEMINI, false, elapsed)
                    val textReason = response.text?.trim().orEmpty()
                    FirebaseImageResult.Failure(
                        userMessage = textReason.ifBlank {
                            "Image model did not return an image frame for this prompt."
                        }
                    )
                }
            }
        }

        for (imgModel in imageCandidates) {
            val startMs = System.currentTimeMillis()
            var configMode = true
            try {
                val res = attemptModel(imgModel, includeImageConfig = true)
                if (res is FirebaseImageResult.Success) return@withContext res
                lastFailure = res as FirebaseImageResult.Failure
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                AiUsageTracker.recordCall(appContext, AiProviderType.GEMINI, false, elapsed)
                lastFailure = FirebaseImageResult.Failure("Image generation timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (configMode && isImageConfigUnsupportedError(e)) {
                    configMode = false
                    try {
                        val fallbackRes = attemptModel(imgModel, includeImageConfig = false)
                        if (fallbackRes is FirebaseImageResult.Success) return@withContext fallbackRes
                        lastFailure = fallbackRes as FirebaseImageResult.Failure
                        continue
                    } catch (e2: CancellationException) {
                        throw e2
                    } catch (e2: Exception) {
                        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        AiUsageTracker.recordCall(appContext, AiProviderType.GEMINI, false, elapsed)
                        val msg2 = e2.localizedMessage ?: e2.message ?: "Image generation failed"
                        Log.w(TAG, "generateOrEditImage minimal retry error ($imgModel): $msg2", e2)
                        lastFailure = FirebaseImageResult.Failure(userMessage = msg2)
                        continue
                    }
                }
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                AiUsageTracker.recordCall(appContext, AiProviderType.GEMINI, false, elapsed)
                val msg = e.localizedMessage ?: e.message ?: "Image generation failed"
                val isQuotaOrBilling = msg.contains("quota", ignoreCase = true) ||
                    msg.contains("billing", ignoreCase = true) ||
                    msg.contains("permission_denied", ignoreCase = true) ||
                    msg.contains("resource_exhausted", ignoreCase = true) ||
                    msg.contains("429") ||
                    msg.contains("403") ||
                    msg.contains("AppCheck", ignoreCase = true) ||
                    msg.contains("app check", ignoreCase = true)
                Log.w(TAG, "generateOrEditImage error ($imgModel): $msg", e)
                lastFailure = FirebaseImageResult.Failure(
                    userMessage = msg,
                    isQuotaOrBilling = isQuotaOrBilling
                )
                if (isQuotaOrBilling) break
            }
        }
        lastFailure ?: FirebaseImageResult.Failure("Image generation unavailable.")
    }

    /**
     * Transcribes or analyzes recorded audio via Gemini 3.8 Flash multimodal inlineData.
     */
    suspend fun transcribeAudioFile(
        audioFile: File,
        mimeType: String = "audio/mp4",
        instruction: String = "Transcribe this audio accurately in its original spoken language (Bengali, Banglish, Hindi, or English). Output ONLY the clean transcription text without extra commentary."
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!isAvailable(context)) {
            return@withContext Result.failure(IllegalStateException("Firebase AI Logic is not initialized."))
        }
        if (!audioFile.exists() || audioFile.length() == 0L) {
            return@withContext Result.failure(IllegalArgumentException("Recorded audio clip is empty."))
        }
        if (audioFile.length() > 19L * 1024L * 1024L) {
            return@withContext Result.failure(IllegalArgumentException("Audio recording exceeds 19 MB limit."))
        }

        val startMs = System.currentTimeMillis()
        try {
            withTimeout(TEXT_TIMEOUT_MS) {
                val bytes = audioFile.readBytes()
                val model = aiClient.generativeModel(modelName = MODEL_FLASH)
                val input = content {
                    inlineData(bytes, mimeType)
                    text(instruction)
                }
                val response = model.generateContent(input)
                val transcript = response.text?.trim().orEmpty()
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (transcript.isBlank()) {
                    AiUsageTracker.recordCall(context, AiProviderType.GEMINI, false, elapsed)
                    Result.failure(IllegalStateException("No speech detected in audio clip."))
                } else {
                    AiUsageTracker.recordCall(context, AiProviderType.GEMINI, true, elapsed)
                    Result.success(transcript)
                }
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            AiUsageTracker.recordCall(context, AiProviderType.GEMINI, false, System.currentTimeMillis() - startMs)
            Result.failure(com.ayra.ai.app.ai.providers.ProviderError.Timeout("Audio transcription timed out."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiUsageTracker.recordCall(context, AiProviderType.GEMINI, false, System.currentTimeMillis() - startMs)
            Log.e(TAG, "transcribeAudioFile error", e)
            Result.failure(e)
        }
    }

    private fun buildHistoryAugmentedPrompt(prompt: String, history: List<ChatMessage>): String {
        if (history.isEmpty()) return prompt
        val recent = history.takeLast(8)
        return buildString {
            append("=== CONVERSATION CONTEXT ===\n")
            recent.forEach { msg ->
                val speaker = if (msg.role == "user") "User" else "Ayra AI"
                append("$speaker: ${msg.content.take(900)}\n")
            }
            append("=== CURRENT REQUEST ===\n")
            append(prompt)
        }
    }
}
