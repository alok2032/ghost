package com.ayra.ai.app.ai.studios

import android.content.Context
import com.ayra.ai.app.ai.AiMediaPromptSynthesizer
import com.ayra.ai.app.ai.FirebaseAiEngine
import com.ayra.ai.app.ai.providers.ChatRequest
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ProviderPool
import com.ayra.ai.app.ai.providers.ProviderPoolMode
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.security.NetworkConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Coordinates prompt refinement (including bilingual Bengali/Banglish -> English diffusion prompts)
 * and Spark-tier compatible AI Vector-to-PNG artwork generation when raster diffusion quotas or
 * remote queues are unavailable.
 */
internal object AiStudioImageFallbackHelper {

    suspend fun expandVisualPromptSmart(
        context: Context?,
        externalAiProviders: ExternalAiProviders,
        firebaseAiEngine: FirebaseAiEngine,
        prompt: String,
        type: String,
        attachedImageBase64: String? = null,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        val (cleanSubject, baselineExpanded) = AiMediaPromptSynthesizer.synthesizeVisualPrompt(
            rawPrompt = prompt,
            type = type,
            context = context,
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        if (context == null || AyraPreferences.isLocalOnlyAiModeEnabled(context)) {
            return@withContext cleanSubject to baselineExpanded
        }

        val isEdit = !attachedImageBase64.isNullOrBlank()
        val hasAi = FirebaseAiEngine.isAvailable(context) || externalAiProviders.hasAnyConfiguredProvider()
        if (!hasAi) {
            return@withContext cleanSubject to baselineExpanded
        }

        val contextBlock = AiMediaPromptSynthesizer.formatConversationAndDocContext(
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val contextSection = if (contextBlock.isNotBlank()) {
            "\n\nPrior Chat & Document Context (analyze carefully if the request refers to earlier turns or uploaded content):\n$contextBlock"
        } else ""

        val instruction = if (isEdit) {
            "Inspect the attached image$contextSection and write ONE concise photorealistic Stable Diffusion English prompt applying this edit request: \"$prompt\" (subject hint: \"$cleanSubject\"). Output ONLY the single English prompt."
        } else {
            "Analyze the user's request and any prior context below, then synthesize ONE vivid, detailed, self-contained English Stable Diffusion / Flux prompt (include specific subject, posture/action, setting, lighting, lens, texture; max 50 words). User request: \"$prompt\". Resolved subject hint: \"$cleanSubject\".$contextSection\n\nOutput ONLY the English prompt."
        }

        val refined = withTimeoutOrNull(4_800L) {
            if (FirebaseAiEngine.isAvailable(context)) {
                try {
                    val fb = firebaseAiEngine.generateTextDetailed(
                        prompt = instruction,
                        systemPrompt = "You are a master diffusion prompt engineer. Resolve all references from prior conversation or attached documents cleanly into a single self-contained English prompt without quotes or markdown.",
                        imageBase64 = attachedImageBase64,
                        enableSearchGrounding = false
                    ).text.trim()
                    if (fb.isNotBlank()) return@withTimeoutOrNull fb.lineSequence().first().trim()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.d("AiStudioFallback", "Firebase prompt expand fallback: ${e.message}")
                }
            }

            if (externalAiProviders.hasAnyConfiguredProvider()) {
                try {
                    val pool = ProviderPool(context, externalAiProviders).executeSync(
                        ChatRequest(
                            prompt = instruction,
                            persona = "PROFESSIONAL",
                            mode = ProviderPoolMode.FAST,
                            history = conversationHistory,
                            imageBase64 = attachedImageBase64,
                            documentText = attachedDocumentText,
                            systemPromptOverride = "You are a master diffusion prompt engineer. Resolve all references from prior conversation or attached documents cleanly into a single self-contained English prompt without quotes or markdown."
                        )
                    ).text.trim()
                    if (pool.isNotBlank()) return@withTimeoutOrNull pool.lineSequence().first().trim()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.d("AiStudioFallback", "ProviderPool prompt expand fallback: ${e.message}")
                }
            }
            ""
        }.orEmpty()

        val finalPrompt = refined
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .takeIf { it.length >= 10 }
            ?: baselineExpanded

        cleanSubject to finalPrompt
    }

    suspend fun generateSvgArtworkPng(
        context: Context,
        externalAiProviders: ExternalAiProviders,
        firebaseAiEngine: FirebaseAiEngine,
        cleanSubject: String,
        prompt: String,
        aspectRatio: String,
        attachedImageBase64: String? = null,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): File? = withContext(Dispatchers.IO) {
        if (AyraPreferences.isLocalOnlyAiModeEnabled(context)) return@withContext null
        val canRunTextAi = FirebaseAiEngine.isAvailable(context) || externalAiProviders.hasAnyConfiguredProvider()
        if (!canRunTextAi) return@withContext null

        val (width, height) = when (aspectRatio.trim()) {
            "16:9" -> 1024 to 576
            "9:16" -> 576 to 1024
            else -> 1024 to 1024
        }

        val contextBlock = AiMediaPromptSynthesizer.formatConversationAndDocContext(
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val contextHint = if (contextBlock.isNotBlank()) "\nPrior context:\n$contextBlock\n" else ""

        val svgPrompt = """
            Create a visually rich, finely shaded multi-layer SVG illustration depicting: "$cleanSubject" (original user request: "$prompt").$contextHint
            Requirements:
            - Root element: <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $width $height" width="$width" height="$height">
            - Define rich lighting gradients in <defs> using <linearGradient> and <radialGradient>.
            - Group foreground, midground, and lighting highlights cleanly using <g transform="translate(...) scale(...) rotate(...)"> layers and at least 14 expressive vector shapes (<path>, <circle>, <ellipse>, <polygon>, <rect>, <polyline>).
            - Do NOT embed external URLs, scripts, or <image> tags.
            - Output ONLY raw valid `<svg ...>...</svg>` XML without markdown code fences or commentary.
        """.trimIndent()

        val rawSvg = withTimeoutOrNull(24_000L) {
            if (FirebaseAiEngine.isAvailable(context)) {
                val fbSvg = withTimeoutOrNull(12_000L) {
                    try {
                        val fb = firebaseAiEngine.generateTextDetailed(
                            prompt = svgPrompt,
                            systemPrompt = "You are a digital vector illustrator. Respond strictly with pure self-contained <svg>...</svg> markup.",
                            imageBase64 = attachedImageBase64,
                            enableSearchGrounding = false
                        ).text
                        if (AyraVectorRasterizer.extractSvgMarkup(fb) != null) fb else ""
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        android.util.Log.d("AiStudioFallback", "Firebase SVG generation error: ${e.message}")
                        ""
                    }
                }.orEmpty()
                if (fbSvg.isNotBlank()) return@withTimeoutOrNull fbSvg
            }

            if (externalAiProviders.hasAnyConfiguredProvider()) {
                try {
                    val pool = ProviderPool(context, externalAiProviders).executeSync(
                        ChatRequest(
                            prompt = svgPrompt,
                            mode = ProviderPoolMode.FAST,
                            history = conversationHistory,
                            imageBase64 = attachedImageBase64,
                            documentText = attachedDocumentText,
                            systemPromptOverride = "You are a digital vector illustrator. Respond strictly with pure self-contained <svg>...</svg> markup."
                        )
                    ).text
                    if (AyraVectorRasterizer.extractSvgMarkup(pool) != null) {
                        return@withTimeoutOrNull pool
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.d("AiStudioFallback", "ProviderPool SVG generation error: ${e.message}")
                }
            }
            ""
        }.orEmpty()

        if (rawSvg.isBlank()) return@withContext null
        AyraVectorRasterizer.rasterizeSvgToPng(context, rawSvg, width, height)
    }

    fun resolveStudioFailureLabel(context: Context?): String {
        if (context == null) return "Offline Status"
        if (AyraPreferences.isLocalOnlyAiModeEnabled(context)) return "Local-Only Privacy Mode"
        return if (NetworkConnectivityManager.canAttemptNetworkRequests(context)) {
            "Image Studio Notice"
        } else {
            "Offline Status"
        }
    }
}
