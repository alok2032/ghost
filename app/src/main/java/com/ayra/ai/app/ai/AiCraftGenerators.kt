package com.ayra.ai.app.ai

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.ayra.ai.app.ai.higgsfield.OpenHiggsfieldEngine
import com.ayra.ai.app.ai.providers.ChatRequest
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ProviderPool
import com.ayra.ai.app.ai.providers.ProviderPoolMode
import com.ayra.ai.app.ai.studios.AiHordeImageClient
import com.ayra.ai.app.ai.studios.AiHordeImageResult
import com.ayra.ai.app.ai.studios.AiStudioImageFallbackHelper
import com.ayra.ai.app.ai.studios.ComfyUiClient
import com.ayra.ai.app.ai.studios.ComfyUiResult
import com.ayra.ai.app.ai.studios.DirectImageProvidersClient
import com.ayra.ai.app.ai.studios.DirectImageResult
import com.ayra.ai.app.ai.studios.HyperframesEngine
import com.ayra.ai.app.ai.studios.OpenGenAiResult
import com.ayra.ai.app.ai.studios.OpenGenerativeAiClient
import com.ayra.ai.app.ai.studios.OpenMontagePipelineEngine
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.data.ExportPaths
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.security.EncryptedVaultStorage
import com.ayra.ai.app.security.NetworkConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Multimodal Generative Craft Studio executors (Photo, Hyperframes×OpenMontage×Higgsfield Video,
 * Song/Lyrics, and 3D Wavefront OBJ).
 */
internal class AiCraftGenerators(
    private val context: Context?,
    private val externalAiProviders: ExternalAiProviders,
    private val higgsfieldEngine: OpenHiggsfieldEngine,
    private val firebaseAiEngine: FirebaseAiEngine
) {

    private fun hasCloudOrFirebaseAi(): Boolean =
        context != null && !AyraPreferences.isLocalOnlyAiModeEnabled(context) && (
            externalAiProviders.hasAnyConfiguredProvider() ||
                FirebaseAiEngine.isAvailable(context)
            )

    fun extractSubject(prompt: String, type: String): String {
        var clean = prompt
            .replace(Regex("(?i)^(please\\s+)?(can\\s+you\\s+)?(make|create|generate|draw|paint|render|show\\s+me|give\\s+me)\\s*(a|an|the)?\\s*"), "")
            .replace(Regex("(?i)^(photo|image|picture|pic|wallpaper|video|animation|clip|chobi|ছবি|ফটো|পিক|ভিডিও)\\s*(of|about|for|er|এর)?\\s*"), "")
            .replace(Regex("(?i)(photo|image|picture|pic|video|animation|chobi|ছবি|ফটো|পিক|ভিডিও)\\s*(banao|toiri\\s+koro|akho|enke\\s+dao|banai\\s+dao|banie\\s+dao|বানাও|আঁকো|তৈরি\\s+করো|এঁকে\\s+দাও|বানিয়ে\\s+দাও)"), "")
            .replace(Regex("(?i)^(ekta|akta|একটি|একটা|একটি\\s+সুন্দর|একটা\\s+সুন্দর)\\s*"), "")
            .replace(Regex("^(ছবি:|ফটো:|পিক:|ভিডিও:|image:|photo:|pic:|video:)"), "")
            .trim()

        if (clean.isBlank()) {
            clean = if (type == "VIDEO") "Cinematic futuristic cosmic motion in 4k" else "Ultra detailed futuristic cyberpunk neon city 8k"
        }
        return clean
    }

    private fun readVideoDurationText(file: File): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            val totalSecs = (ms / 1000L).coerceAtLeast(1L)
            val mins = totalSecs / 60L
            val secs = totalSecs % 60L
            String.format(Locale.US, "%d:%02d", mins, secs)
        } catch (e: Exception) {
            Log.d("AiCraftGenerators", "Video metadata probe failed: ${e.message}")
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    suspend fun generateVideoCraft(
        prompt: String,
        currentPersona: String,
        attachedImageBase64: String? = null,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): AiResponse {
        val contextualPrompt = AiMediaPromptSynthesizer.resolveContextAwarePrompt(
            rawPrompt = prompt,
            type = "VIDEO",
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val effectiveAspect = if (
            prompt.contains("9:16") ||
            prompt.contains("portrait", ignoreCase = true) ||
            prompt.contains("reels", ignoreCase = true) ||
            prompt.contains("shorts", ignoreCase = true)
        ) {
            "9:16"
        } else {
            "16:9"
        }

        val higgsfieldPayload = higgsfieldEngine.synthesizeVideoCraftWithAi(
            prompt = prompt,
            aspectRatio = effectiveAspect,
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val cleanSubject = extractSubject(contextualPrompt, "VIDEO")
        var finalJsonPayload = higgsfieldPayload.jsonPayload
        var modelLabel = "Hyperframes × OpenMontage × Higgsfield Motion Storyboard 🎬"
        var hasRenderedVideo = false
        val localKeyframeFiles = mutableListOf<File>()

        // 0. Open-Generative-AI (Anil-matcha/Open-Generative-AI / Muapi Wan 2.1 T2V / I2V MP4)
        val isLocalOnlyAtStart = context != null && AyraPreferences.isLocalOnlyAiModeEnabled(context)
        val allowExternalAtStart = context != null && !isLocalOnlyAtStart && AyraPreferences.hasExternalAiConsent(context)
        val customOpenGenUrl = context?.let { AyraPreferences.getOpenGenAiBaseUrl(it) }.orEmpty()
        val canUseOpenGenAi = context != null && !isLocalOnlyAtStart &&
            OpenGenerativeAiClient.isConfigured(context) &&
            (allowExternalAtStart || (customOpenGenUrl.isNotBlank() && !customOpenGenUrl.startsWith("https://", ignoreCase = true)))

        var refinedVideoPrompt: String = cleanSubject
        if (context != null && !isLocalOnlyAtStart) {
            val (_, expandedVid) = AiStudioImageFallbackHelper.expandVisualPromptSmart(
                context = context,
                externalAiProviders = externalAiProviders,
                firebaseAiEngine = firebaseAiEngine,
                prompt = "$contextualPrompt, ${higgsfieldPayload.lighting}, ${higgsfieldPayload.lensType}",
                type = "VIDEO",
                attachedImageBase64 = attachedImageBase64,
                conversationHistory = conversationHistory,
                attachedDocumentText = attachedDocumentText,
                attachedDocumentName = attachedDocumentName
            )
            refinedVideoPrompt = expandedVid
        }

        if (context != null && canUseOpenGenAi) {
            val openGenVid = OpenGenerativeAiClient.generateVideo(
                context = context,
                prompt = refinedVideoPrompt,
                aspectRatio = effectiveAspect,
                attachedImageBase64 = attachedImageBase64,
                durationSec = 5
            )
            if (openGenVid is OpenGenAiResult.MediaSuccess) {
                val measuredDuration = readVideoDurationText(openGenVid.file)
                if (measuredDuration != null) {
                    finalJsonPayload = runCatching {
                        JSONObject(higgsfieldPayload.jsonPayload).apply {
                            put("localVideoPath", openGenVid.file.absolutePath)
                            put("isStoryboardOnly", false)
                            put("duration", measuredDuration)
                            put("cameraMotion", "Wan 2.1 Neural Video MP4")
                            put("studioStack", "Anil-matcha/Open-Generative-AI (${openGenVid.modelUsed})")
                        }.toString()
                    }.getOrDefault(higgsfieldPayload.jsonPayload)
                    modelLabel = "Open-Generative-AI × Wan 2.1 Video 🎬"
                    hasRenderedVideo = true
                } else {
                    runCatching { openGenVid.file.delete() }
                }
            }
        }

        // 1. Direct ComfyUI Wan 2.1 MP4 if user runs a local/LAN ComfyUI server
        val comfyUrl = context?.let { AyraPreferences.getComfyUiUrl(it) }.orEmpty()
        if (!hasRenderedVideo && context != null && comfyUrl.isNotBlank()) {
            val outDir = File(context.filesDir, "generated_images")
            val comfyVid = ComfyUiClient(context = context).generateVideo(
                baseUrl = comfyUrl,
                prompt = refinedVideoPrompt,
                outputDir = outDir
            )
            if (comfyVid is ComfyUiResult.VideoSuccess) {
                val measuredDuration = readVideoDurationText(comfyVid.file)
                if (measuredDuration != null) {
                    finalJsonPayload = runCatching {
                        JSONObject(higgsfieldPayload.jsonPayload).apply {
                            put("localVideoPath", comfyVid.file.absolutePath)
                            put("isStoryboardOnly", false)
                            put("duration", measuredDuration)
                            put("cameraMotion", "Wan 2.1 ComfyUI MP4")
                        }.toString()
                    }.getOrDefault(higgsfieldPayload.jsonPayload)
                    modelLabel = "ComfyUI Wan 2.1 Neural Video MP4 🎬"
                    hasRenderedVideo = true
                } else {
                    runCatching { comfyVid.file.delete() }
                }
            }
        }

        // 2. OpenMontage multi-stage shot breakdown + Hyperframes deterministic 60fps HTML5 composition
        val montagePlan = OpenMontagePipelineEngine(
            context = context,
            externalAiProviders = externalAiProviders,
            firebaseAiEngine = firebaseAiEngine
        ).planMontage(
            prompt = contextualPrompt,
            higgsfield = higgsfieldPayload,
            aspectRatio = effectiveAspect,
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )

        if (!hasRenderedVideo && context != null) {
            val isLocalOnly = AyraPreferences.isLocalOnlyAiModeEnabled(context)
            val allowExternal = !isLocalOnly && AyraPreferences.hasExternalAiConsent(context)
            val pollinationsKey = if (allowExternal && AyraPreferences.isFreeAiPoolEnabled(context)) {
                AyraPreferences.getPollinationsKey(context).trim()
            } else {
                ""
            }

            if (!isLocalOnly) {
                val refinedFramePrompt = refinedVideoPrompt

                val keyframeDeadlineMs = System.currentTimeMillis() + 32_000L
                var firebaseImageHealthy = FirebaseAiEngine.isAvailable(context)
                var directByokHealthy = allowExternal
                var openGenHealthy = canUseOpenGenAi
                val targetShots = montagePlan.shots.take(4)

                for ((shotIdx, shot) in targetShots.withIndex()) {
                    if (localKeyframeFiles.isNotEmpty() && System.currentTimeMillis() >= keyframeDeadlineMs) {
                        break
                    }
                    val shotPrompt = if (shotIdx == 0) {
                        refinedFramePrompt
                    } else {
                        "$refinedFramePrompt, ${shot.title}, ${shot.subtitle}, ${shot.cameraMove}"
                    }
                    var frameFile: File? = null

                    // 2a0. Open-Generative-AI Studio keyframe when configured
                    if (openGenHealthy) {
                        val ogFrame = OpenGenerativeAiClient.generateOrEditImage(
                            context = context,
                            prompt = shotPrompt,
                            aspectRatio = effectiveAspect,
                            attachedImageBase64 = if (shotIdx == 0) attachedImageBase64 else null
                        )
                        if (ogFrame is OpenGenAiResult.MediaSuccess) {
                            frameFile = ogFrame.file
                        } else {
                            openGenHealthy = false
                        }
                    }

                    // 2a. Firebase AI Image keyframe (Blaze projects)
                    if (frameFile == null && firebaseImageHealthy) {
                        val fbFrame = firebaseAiEngine.generateOrEditImage(
                            prompt = shotPrompt,
                            attachedImageBase64 = if (shotIdx == 0) attachedImageBase64 else null,
                            aspectRatio = effectiveAspect
                        )
                        if (fbFrame is FirebaseImageResult.Success) {
                            frameFile = fbFrame.file
                        } else {
                            firebaseImageHealthy = false
                        }
                    }

                    // 2b. Direct BYOK image providers (Gemini Studio / OpenAI / Hugging Face)
                    if (frameFile == null && directByokHealthy) {
                        when (
                            val directFrame = DirectImageProvidersClient.generateBestDirectImage(
                                context = context,
                                prompt = shotPrompt,
                                aspectRatio = effectiveAspect,
                                attachedImageBase64 = if (shotIdx == 0) attachedImageBase64 else null
                            )
                        ) {
                            is DirectImageResult.Success -> frameFile = directFrame.file
                            DirectImageResult.NoKeysConfigured -> directByokHealthy = false
                            is DirectImageResult.Failure -> {
                                Log.d("AiCraftGenerators", "Video keyframe BYOK error: ${directFrame.reasons.joinToString("; ")}")
                                directByokHealthy = false
                            }
                        }
                    }

                    // 2c. Keyed Pollinations (only when user explicitly holds a key, avoids HTTP 401)
                    if (frameFile == null && pollinationsKey.isNotBlank()) {
                        val url = AiMediaPromptSynthesizer.buildImageUrl(
                            prompt = cleanSubject,
                            seed = (100000..999999).random().toLong() + shotIdx * 31L,
                            context = context,
                            preExpandedPrompt = shotPrompt,
                            aspectRatio = effectiveAspect
                        )
                        frameFile = withContext(Dispatchers.IO) {
                            AiMediaPromptSynthesizer.downloadAndVerifyImageToLocalFile(
                                context = context,
                                imageUrl = url,
                                bearerToken = pollinationsKey
                            )
                        }.getOrNull()
                    }

                    // 2d. Keyless AI Horde public SDXL diffusion keyframe (shot 1 only, 18s cap for real raster frame)
                    if (frameFile == null && shotIdx == 0 && allowExternal) {
                        val hordeFrame = AiHordeImageClient.generateImage(
                            context = context,
                            prompt = shotPrompt,
                            aspectRatio = effectiveAspect,
                            maxWaitMs = 18_000L,
                            attachedImageBase64 = attachedImageBase64
                        )
                        if (hordeFrame is AiHordeImageResult.Success) {
                            frameFile = hordeFrame.file
                        }
                    }

                    // 2e. Spark-free Gemini Flash SVG poster keyframe embedded cleanly into Hyperframes
                    if (frameFile == null && hasCloudOrFirebaseAi()) {
                        frameFile = AiStudioImageFallbackHelper.generateSvgArtworkPng(
                            context = context,
                            externalAiProviders = externalAiProviders,
                            firebaseAiEngine = firebaseAiEngine,
                            cleanSubject = "$cleanSubject — ${shot.title}",
                            prompt = "$contextualPrompt (${shot.subtitle})",
                            aspectRatio = effectiveAspect,
                            attachedImageBase64 = if (shotIdx == 0) attachedImageBase64 else null,
                            conversationHistory = conversationHistory,
                            attachedDocumentText = attachedDocumentText,
                            attachedDocumentName = attachedDocumentName
                        )
                    }

                    if (frameFile != null) {
                        localKeyframeFiles.add(frameFile)
                    }
                }
            }

            val hyperframesHtml = HyperframesEngine.compileHtmlComposition(
                plan = montagePlan,
                keyframeFiles = localKeyframeFiles
            )
            val localFrameUris = localKeyframeFiles.map { Uri.fromFile(it).toString() }

            finalJsonPayload = runCatching {
                JSONObject(higgsfieldPayload.jsonPayload).apply {
                    put("title", montagePlan.title)
                    put("aspectRatio", effectiveAspect)
                    put("duration", String.format(Locale.US, "0:%02d", montagePlan.totalDurationSec))
                    put("cameraMotion", montagePlan.cameraMotion)
                    put("lensType", montagePlan.lensType)
                    put("lighting", montagePlan.lighting)
                    put("montageShots", montagePlan.toShotsJsonArray())
                    put("studioStack", "Hyperframes × OpenMontage × Higgsfield")
                    put("hyperframesHtml", hyperframesHtml)
                    put("isStoryboardOnly", false)
                    // Replace any unverified remote URLs with verified local files so playback never throws HTTP 401
                    if (localFrameUris.isNotEmpty()) {
                        put("previewUrl", localFrameUris.first())
                        put("keyframes", JSONArray(localFrameUris))
                        put("frameCount", localFrameUris.size)
                    } else {
                        remove("previewUrl")
                        remove("keyframes")
                        put("frameCount", 0)
                    }
                }.toString()
            }.getOrDefault(higgsfieldPayload.jsonPayload)

            modelLabel = if (localKeyframeFiles.isNotEmpty()) {
                "Hyperframes × OpenMontage × Higgsfield HD Storyboard 🎬"
            } else {
                "Hyperframes × OpenMontage Kinetic Storyboard 🎬"
            }
        }

        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val shotSummary = montagePlan.shots.joinToString(" -> ") { it.title }
        val hasFramesNoteBn = if (!hasRenderedVideo && localKeyframeFiles.isEmpty()) {
            "\n_(নোট: রিয়েল MP4 ভিডিও রেন্ডার করতে Settings থেকে Open-Generative-AI (Muapi) বা ComfyUI সার্ভার যোগ করুন; আপাতত ৬০fps ইন্টারঅ্যাক্টিভ মোশন স্টোরিবোর্ড দেখানো হয়েছে)_"
        } else ""
        val hasFramesNoteEn = if (!hasRenderedVideo && localKeyframeFiles.isEmpty()) {
            "\n_(Note: Add an Open-Generative-AI (Muapi) key or ComfyUI URL in Settings for real MP4 video rendering; displaying the interactive 60fps Hyperframes storyboard)_"
        } else ""

        val replyText = if (isBengali) {
            when {
                hasRenderedVideo -> "🎬 **${modelLabel}** থেকে রেন্ডার করা আসল MP4 ভিডিও তৈরি হয়েছে:\n**${montagePlan.title}**\nনিচে ভিডিও প্লেয়ারে প্লে করুন।"
                isGfMode -> "🎬 সোনা, Hyperframes × OpenMontage × Higgsfield দিয়ে ৪-শটের ৬০fps ইন্টারঅ্যাক্টিভ মোশন স্টোরিবোর্ড তৈরি করেছি:\n**${montagePlan.title}**\nসিন: $shotSummary ❤️$hasFramesNoteBn"
                else -> "🎬 **Hyperframes × OpenMontage × Higgsfield** ইন্টারঅ্যাক্টিভ মোশন স্টোরিবোর্ড রেডি:\n**${montagePlan.title}**\nসিন প্ল্যান: $shotSummary\nক্যামেরা: ${montagePlan.cameraMotion} • লেন্স: ${montagePlan.lensType}$hasFramesNoteBn"
            }
        } else {
            when {
                hasRenderedVideo -> "🎬 Real MP4 video rendered via **$modelLabel** for:\n**${montagePlan.title}**"
                isGfMode -> "🎬 Sweetheart, crafted a 60fps interactive motion storyboard via Hyperframes × OpenMontage × Higgsfield:\n**${montagePlan.title}**\nShots: $shotSummary ❤️$hasFramesNoteEn"
                else -> "🎬 Interactive 60fps motion storyboard built via **Hyperframes × OpenMontage × Higgsfield**:\n**${montagePlan.title}**\nShots: $shotSummary\nCamera: ${montagePlan.cameraMotion} • Optics: ${montagePlan.lensType}$hasFramesNoteEn"
            }
        }

        context?.let { ctx ->
            runCatching {
                val safeTitle = StorageHelper.sanitizeFileName("${cleanSubject}_hyperframes_${System.currentTimeMillis()}.json")
                val payloadBytes = finalJsonPayload.toByteArray(Charsets.UTF_8)
                EncryptedVaultStorage.storeEncryptedBytes(
                    context = ctx,
                    folder = ExportPaths.GENERATED_VIDEOS,
                    originalName = safeTitle,
                    mimeType = "application/json",
                    plaintextBytes = payloadBytes
                )
                payloadBytes.fill(0)

                val html = runCatching { JSONObject(finalJsonPayload).optString("hyperframesHtml", "") }.getOrDefault("")
                if (html.isNotBlank()) {
                    val htmlBytes = html.toByteArray(Charsets.UTF_8)
                    EncryptedVaultStorage.storeEncryptedBytes(
                        context = ctx,
                        folder = ExportPaths.GENERATED_VIDEOS,
                        originalName = StorageHelper.sanitizeFileName("${cleanSubject}_composition_${System.currentTimeMillis()}.html"),
                        mimeType = "text/html",
                        plaintextBytes = htmlBytes
                    )
                    htmlBytes.fill(0)
                }
            }.onFailure { err ->
                android.util.Log.w("AiCraftGenerators", "Could not persist video bundle to vault: ${err.message}")
            }
        }

        return AiResponse(
            text = replyText,
            craftType = if (hasRenderedVideo) "VIDEO" else "STORYBOARD",
            craftPayload = finalJsonPayload,
            modelUsed = modelLabel
        )
    }

    suspend fun generateImageCraft(
        prompt: String,
        currentPersona: String,
        attachedImageBase64: String? = null,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): AiResponse {
        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val isEditMode = !attachedImageBase64.isNullOrBlank()
        val aspectRatio = when {
            prompt.contains("16:9") || prompt.contains("landscape", ignoreCase = true) || prompt.contains("wallpaper", ignoreCase = true) -> "16:9"
            prompt.contains("9:16") || prompt.contains("portrait", ignoreCase = true) || prompt.contains("vertical", ignoreCase = true) -> "9:16"
            else -> "1:1"
        }

        // 1. Expand prompt smartly FIRST when cloud/Firebase is allowed (Chat/Doc context + Vision-aware edits + Bengali/Banglish -> photographic English)
        val ctx = context
        val isLocalOnly = ctx == null || AyraPreferences.isLocalOnlyAiModeEnabled(ctx)
        val expandedPair = if (ctx != null && !isLocalOnly) {
            AiStudioImageFallbackHelper.expandVisualPromptSmart(
                context = ctx,
                externalAiProviders = externalAiProviders,
                firebaseAiEngine = firebaseAiEngine,
                prompt = prompt,
                type = "IMAGE",
                attachedImageBase64 = attachedImageBase64,
                conversationHistory = conversationHistory,
                attachedDocumentText = attachedDocumentText,
                attachedDocumentName = attachedDocumentName
            )
        } else {
            AiMediaPromptSynthesizer.synthesizeVisualPrompt(
                rawPrompt = prompt,
                type = "IMAGE",
                context = ctx,
                conversationHistory = conversationHistory,
                attachedDocumentText = attachedDocumentText,
                attachedDocumentName = attachedDocumentName
            )
        }
        val cleanSubject = expandedPair.first
        val expandedPrompt = expandedPair.second

        if (ctx == null || isLocalOnly) {
            val comfyUrlOffline = ctx?.let { AyraPreferences.getComfyUiUrl(it) }.orEmpty()
            if (ctx != null && comfyUrlOffline.isNotBlank()) {
                val outDir = File(ctx.filesDir, "generated_images")
                val comfyClient = ComfyUiClient(context = ctx)
                val comfyRes = if (!attachedImageBase64.isNullOrBlank()) {
                    val refBytes = runCatching { Base64.decode(attachedImageBase64, Base64.DEFAULT) }.getOrNull()
                    if (refBytes != null && refBytes.isNotEmpty()) {
                        comfyClient.generateImageToImage(comfyUrlOffline, expandedPrompt, refBytes, outDir)
                    } else ComfyUiResult.Failure("Invalid reference image bytes")
                } else {
                    val (w, h) = when (aspectRatio) {
                        "16:9" -> 1024 to 576
                        "9:16" -> 576 to 1024
                        else -> 768 to 768
                    }
                    comfyClient.generateImage(comfyUrlOffline, expandedPrompt, outDir, width = w, height = h)
                }
                if (comfyRes is ComfyUiResult.ImageSuccess) {
                    val fileUri = Uri.fromFile(comfyRes.file).toString()
                    return AiResponse(
                        text = buildImageReplyText(cleanSubject, "ComfyUI", isBengali, isGfMode, isEditMode),
                        craftType = "IMAGE",
                        craftPayload = fileUri,
                        modelUsed = if (isEditMode) "ComfyUI Img2Img 🎨" else "ComfyUI Flux.1 🎨"
                    )
                }
            }
            val statusLabel = AiStudioImageFallbackHelper.resolveStudioFailureLabel(ctx)
            val errText = if (isBengali) {
                "⚠️ **ছবি তৈরি করা সম্ভব হয়নি**\n\nবর্তমানে Local-Only Privacy Mode চালু রয়েছে। ছবি তৈরির জন্য Tools & Keys থেকে External Cloud AI বা ComfyUI URL চালু করুন।"
            } else {
                "⚠️ **Image Generation Paused ($statusLabel)**\n\nLocal-Only Privacy Mode is active and no local ComfyUI server is configured."
            }
            return AiResponse(text = errText, modelUsed = statusLabel)
        }

        val allowExternal = AyraPreferences.hasExternalAiConsent(ctx)
        val customOpenGenUrl = AyraPreferences.getOpenGenAiBaseUrl(ctx)
        val canUseOpenGenAi = OpenGenerativeAiClient.isConfigured(ctx) &&
            (allowExternal || (customOpenGenUrl.isNotBlank() && !customOpenGenUrl.startsWith("https://", ignoreCase = true)))

        // 1a. Open-Generative-AI Studio (Anil-matcha/Open-Generative-AI / Muapi GPT Image 2 + Flux Dev + Img2Img)
        var openGenFailureReason: String? = null
        if (canUseOpenGenAi) {
            when (
                val openGenRes = OpenGenerativeAiClient.generateOrEditImage(
                    context = ctx,
                    prompt = expandedPrompt,
                    aspectRatio = aspectRatio,
                    attachedImageBase64 = attachedImageBase64
                )
            ) {
                is OpenGenAiResult.MediaSuccess -> {
                    return AiResponse(
                        text = buildImageReplyText(
                            cleanSubject = cleanSubject,
                            engineName = "Open-Generative-AI (${openGenRes.modelUsed})",
                            isBengali = isBengali,
                            isGfMode = isGfMode,
                            isEditMode = isEditMode
                        ),
                        craftType = "IMAGE",
                        craftPayload = Uri.fromFile(openGenRes.file).toString(),
                        modelUsed = "Open-Generative-AI (${openGenRes.modelUsed}) 🎨"
                    )
                }
                is OpenGenAiResult.Failure -> {
                    openGenFailureReason = openGenRes.reason
                }
                OpenGenAiResult.NotConfigured -> Unit
            }
        }

        // 2. Firebase AI Image (Blaze projects)
        var firebaseFailureReason: String? = null
        if (FirebaseAiEngine.isAvailable(ctx)) {
            when (val fbRes = firebaseAiEngine.generateOrEditImage(expandedPrompt, attachedImageBase64, aspectRatio)) {
                is FirebaseImageResult.Success -> {
                    val fileUri = Uri.fromFile(fbRes.file).toString()
                    val captionNote = if (fbRes.caption.isNotBlank()) "\n\n${fbRes.caption}" else ""
                    val replyText = buildImageReplyText(
                        cleanSubject = cleanSubject,
                        engineName = fbRes.modelUsed.removeSuffix(" 🎨").ifBlank { "Nano Banana 2.1" },
                        isBengali = isBengali,
                        isGfMode = isGfMode,
                        isEditMode = isEditMode,
                        note = captionNote
                    )
                    return AiResponse(
                        text = replyText,
                        craftType = "IMAGE",
                        craftPayload = fileUri,
                        modelUsed = fbRes.modelUsed
                    )
                }
                is FirebaseImageResult.Failure -> {
                    firebaseFailureReason = fbRes.userMessage
                }
            }
        }

        // 3. ComfyUI local/LAN GPU studio if configured
        val comfyUrl = AyraPreferences.getComfyUiUrl(ctx)
        if (comfyUrl.isNotBlank()) {
            val outDir = File(ctx.filesDir, "generated_images")
            val comfyClient = ComfyUiClient(context = ctx)
            val comfyRes = if (!attachedImageBase64.isNullOrBlank()) {
                val refBytes = runCatching { Base64.decode(attachedImageBase64, Base64.DEFAULT) }.getOrNull()
                if (refBytes != null && refBytes.isNotEmpty()) {
                    comfyClient.generateImageToImage(comfyUrl, expandedPrompt, refBytes, outDir)
                } else ComfyUiResult.Failure("Invalid reference image bytes")
            } else {
                val (w, h) = when (aspectRatio) {
                    "16:9" -> 1024 to 576
                    "9:16" -> 576 to 1024
                    else -> 768 to 768
                }
                comfyClient.generateImage(comfyUrl, expandedPrompt, outDir, width = w, height = h)
            }
            if (comfyRes is ComfyUiResult.ImageSuccess) {
                val fileUri = Uri.fromFile(comfyRes.file).toString()
                return AiResponse(
                    text = buildImageReplyText(cleanSubject, "ComfyUI", isBengali, isGfMode, isEditMode),
                    craftType = "IMAGE",
                    craftPayload = fileUri,
                    modelUsed = if (isEditMode) "ComfyUI Img2Img 🎨" else "ComfyUI Flux.1 🎨"
                )
            }
        }

        val pollinationsKey = AyraPreferences.getPollinationsKey(context).trim()

        // 4. Direct BYOK Image Studio (Gemini API Studio / OpenAI gpt-image-2.6-sunburst / Hugging Face FLUX.1)
        var directFailureReason: String? = null
        if (allowExternal) {
            when (
                val directRes = DirectImageProvidersClient.generateBestDirectImage(
                    context = context,
                    prompt = expandedPrompt,
                    aspectRatio = aspectRatio,
                    attachedImageBase64 = attachedImageBase64
                )
            ) {
                is DirectImageResult.Success -> {
                    val captionNote = if (directRes.caption.isNotBlank()) "\n\n${directRes.caption}" else ""
                    return AiResponse(
                        text = buildImageReplyText(
                            cleanSubject = cleanSubject,
                            engineName = directRes.engineName,
                            isBengali = isBengali,
                            isGfMode = isGfMode,
                            isEditMode = isEditMode,
                            note = captionNote
                        ),
                        craftType = "IMAGE",
                        craftPayload = Uri.fromFile(directRes.file).toString(),
                        modelUsed = directRes.modelUsed
                    )
                }
                is DirectImageResult.Failure -> {
                    directFailureReason = directRes.reasons.joinToString("; ")
                }
                DirectImageResult.NoKeysConfigured -> Unit
            }
        }

        // 4. Keyed Pollinations Flux (only when user explicitly entered a Pollinations key to prevent HTTP 401)
        if (allowExternal && AyraPreferences.isFreeAiPoolEnabled(context) && pollinationsKey.isNotBlank()) {
            val imageUrl = AiMediaPromptSynthesizer.buildImageUrl(
                prompt = prompt,
                context = context,
                preExpandedPrompt = expandedPrompt,
                aspectRatio = aspectRatio
            )
            val verifiedFile = withContext(Dispatchers.IO) {
                AiMediaPromptSynthesizer.downloadAndVerifyImageToLocalFile(
                    context = context,
                    imageUrl = imageUrl,
                    bearerToken = pollinationsKey
                )
            }.getOrNull()
            if (verifiedFile != null) {
                return AiResponse(
                    text = buildImageReplyText(cleanSubject, "Flux.1 AI", isBengali, isGfMode, isEditMode),
                    craftType = "IMAGE",
                    craftPayload = Uri.fromFile(verifiedFile).toString(),
                    modelUsed = "Flux.1 Neural Image Studio 🎨"
                )
            }
        }

        // 5. Keyless Public Diffusion via AI Horde (zero user API keys required, supports img2img when image attached!)
        var hordeFailureReason: String? = null
        if (allowExternal) {
            when (
                val hordeRes = AiHordeImageClient.generateImage(
                    context = context,
                    prompt = expandedPrompt,
                    aspectRatio = aspectRatio,
                    attachedImageBase64 = attachedImageBase64
                )
            ) {
                is AiHordeImageResult.Success -> {
                    return AiResponse(
                        text = buildImageReplyText(cleanSubject, "AI Horde (${hordeRes.workerModel})", isBengali, isGfMode, isEditMode),
                        craftType = "IMAGE",
                        craftPayload = Uri.fromFile(hordeRes.file).toString(),
                        modelUsed = if (isEditMode) "AI Horde Img2Img Studio 🎨" else "AI Horde Diffusion Studio 🎨"
                    )
                }
                is AiHordeImageResult.Failure -> {
                    hordeFailureReason = hordeRes.reason
                }
            }
        }

        // 6. Spark-tier Vector-to-PNG Studio using free Firebase Gemini 3.8 Flash / ProviderPool SVG rasterization
        val svgPng = AiStudioImageFallbackHelper.generateSvgArtworkPng(
            context = context,
            externalAiProviders = externalAiProviders,
            firebaseAiEngine = firebaseAiEngine,
            cleanSubject = cleanSubject,
            prompt = expandedPrompt,
            aspectRatio = aspectRatio,
            attachedImageBase64 = attachedImageBase64,
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        if (svgPng != null) {
            val vectorNote = if (isBengali) {
                "\n*(নোট: হাই-ডিফিউশন GPU কিউ/কোটা ব্যস্ত থাকায় **Gemini 3.8 Flash Vector-to-PNG** স্টুডিও দিয়ে উচ্চমানের ইলাস্ট্রেশন তৈরি হয়েছে)*"
            } else {
                "\n*(Rendered via **Gemini 3.8 Flash Vector-to-PNG Studio** while raster diffusion queue is unavailable)*"
            }
            return AiResponse(
                text = buildImageReplyText(cleanSubject, "Gemini Vector Studio", isBengali, isGfMode, isEditMode, vectorNote),
                craftType = "IMAGE",
                craftPayload = Uri.fromFile(svgPng).toString(),
                modelUsed = "Gemini 3.8 Flash Vector-to-PNG Studio 🎨"
            )
        }

        // 7. Honest diagnostic summary with accurate network label
        val statusLabel = AiStudioImageFallbackHelper.resolveStudioFailureLabel(context)
        val details = buildString {
            if (!allowExternal) {
                append("External Cloud AI Consent is OFF (enable 1-Tap Activate All AIs in Chat/Settings to unlock free AI Horde & BYOK image engines).")
            }
            if (!openGenFailureReason.isNullOrBlank()) {
                if (isNotEmpty()) append("\n")
                append("Open-Generative-AI: $openGenFailureReason")
            }
            if (!directFailureReason.isNullOrBlank()) {
                if (isNotEmpty()) append("\n")
                append("Direct API: $directFailureReason")
            }
            if (!hordeFailureReason.isNullOrBlank()) {
                if (isNotEmpty()) append("\n")
                append("AI Horde: $hordeFailureReason")
            }
            if (!firebaseFailureReason.isNullOrBlank()) {
                if (isNotEmpty()) append("\n")
                append("Gemini Image: $firebaseFailureReason")
            }
            if (isEmpty()) append("Check internet connectivity or configure Open-Generative-AI / OpenAI / Gemini / HF key or ComfyUI in Tools.")
        }
        val errText = if (isBengali) {
            "⚠️ **ছবি তৈরি করা সম্ভব হয়নি ($statusLabel)**\n\n$details"
        } else {
            "⚠️ **Image Generation Incomplete ($statusLabel)**\n\n$details"
        }
        return AiResponse(
            text = errText,
            craftType = null,
            craftPayload = null,
            modelUsed = statusLabel
        )
    }

    private fun buildImageReplyText(
        cleanSubject: String,
        engineName: String,
        isBengali: Boolean,
        isGfMode: Boolean,
        isEditMode: Boolean,
        note: String = ""
    ): String {
        val cleanNote = if (note.isBlank() || note.startsWith("\n")) note else "\n$note"
        return if (isBengali) {
            if (isGfMode) {
                "🎨 সোনা, **$engineName** দিয়ে তোমার ${if (isEditMode) "এডিট করা" else "তৈরি"} ছবিটি রেডি:\n**$cleanSubject** ❤️$cleanNote"
            } else {
                "🎨 **$engineName** দিয়ে ${if (isEditMode) "এডিট করা" else "তৈরি"} ছবি:\n**$cleanSubject**$cleanNote"
            }
        } else {
            if (isGfMode) {
                "🎨 Here is your ${if (isEditMode) "edited" else "generated"} image via **$engineName**, sweetie:\n**$cleanSubject** ❤️$cleanNote"
            } else {
                "🎨 Image ${if (isEditMode) "edited" else "generated"} via **$engineName**:\n**$cleanSubject**$cleanNote"
            }
        }
    }

    suspend fun generateSongCraft(
        prompt: String,
        currentPersona: String,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null,
        attachedImageBase64: String? = null
    ): AiResponse {
        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val resolvedTopic = AiMediaPromptSynthesizer.resolveContextAwarePrompt(
            rawPrompt = prompt,
            type = "SONG",
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val subject = resolvedTopic
            .replace(Regex("(?i)^(please\\s+)?(compose|write|make|gaan\\s+banao|গান\\s+বানাও|গান\\s+লিখ|song|music|গান)\\s*(a\\s+song|song|gaan)?\\s*(about|for)?\\s*"), "")
            .trim().ifEmpty { "Original Composition" }

        var jsonPayload = ""
        if (hasCloudOrFirebaseAi() && context != null) {
            val contextBlock = AiMediaPromptSynthesizer.formatConversationAndDocContext(
                conversationHistory = conversationHistory,
                attachedDocumentText = attachedDocumentText,
                attachedDocumentName = attachedDocumentName
            )
            val contextHint = if (contextBlock.isNotBlank()) "\nPrior Conversation / Document Context:\n$contextBlock\n" else ""
            val songPrompt = """
                Compose an original, soulful song about: "$subject" (original request: "$prompt").$contextHint
                Language: ${if (isBengali) "Bengali (বাংলা)" else "English"}.
                Output ONLY valid raw JSON (no markdown fences) with these exact string fields:
                {"title":"...", "genre":"...", "tempo":"...", "key":"...", "mood":"...", "instruments":"...", "chords":"...", "lyrics":"[Verse 1]\n...\n\n[Chorus]\n...\n\n[Verse 2]\n..."}
            """.trimIndent()

            var raw = try {
                ProviderPool(context, externalAiProviders).executeSync(
                    ChatRequest(
                        prompt = songPrompt,
                        persona = currentPersona,
                        mode = ProviderPoolMode.FAST,
                        history = conversationHistory,
                        imageBase64 = attachedImageBase64,
                        documentText = attachedDocumentText
                    )
                ).text.trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("AiCraftGenerators", "ProviderPool song fallback: ${e.message}")
                ""
            }

            if (raw.isBlank() && FirebaseAiEngine.isAvailable(context)) {
                raw = try {
                    firebaseAiEngine.generateTextDetailed(
                        prompt = songPrompt,
                        systemPrompt = "You are Sonic Melodic AI Composer. Respond ONLY with raw valid JSON.",
                        imageBase64 = attachedImageBase64,
                        enableSearchGrounding = false
                    ).text.trim()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ""
                }
            }

            jsonPayload = parseSongJsonOrWrap(raw, subject, isBengali)
        }

        if (jsonPayload.isBlank()) {
            val statusLabel = if (context != null && NetworkConnectivityManager.canAttemptNetworkRequests(context)) {
                "Sonic Studio Notice"
            } else {
                "Offline Status"
            }
            val offlineMsg = if (isBengali) {
                "⚠️ **গান ও লিরিক্স তৈরি করা যায়নি ($statusLabel)**\n\nইন্টারনেট সংযোগ বা AI সেশন পরীক্ষা করে আবার চেষ্টা করুন।"
            } else {
                "⚠️ **Song Composition Unavailable ($statusLabel)**\n\nUnable to reach an active AI composer right now. Please verify your internet connection and retry."
            }
            return AiResponse(
                text = offlineMsg,
                craftType = null,
                craftPayload = null,
                modelUsed = statusLabel
            )
        }

        // Optional real AI instrumental track generation via Open-Generative-AI (MMAudio v2)
        var songModelUsed = "Sonic Melodic Stereo Studio 🎵"
        if (context != null && !AyraPreferences.isLocalOnlyAiModeEnabled(context) && OpenGenerativeAiClient.isConfigured(context)) {
            val allowExternal = AyraPreferences.hasExternalAiConsent(context)
            val customUrl = AyraPreferences.getOpenGenAiBaseUrl(context)
            if (allowExternal || (customUrl.isNotBlank() && !customUrl.startsWith("https://", ignoreCase = true))) {
                val audioResult = withTimeoutOrNull(35_000L) {
                    val parsed = runCatching { JSONObject(jsonPayload) }.getOrNull()
                    val genre = parsed?.optString("genre", "").orEmpty()
                    val mood = parsed?.optString("mood", "").orEmpty()
                    val instruments = parsed?.optString("instruments", "warm electric piano, lush synth pads, bass, crisp drums").orEmpty()
                    val tempo = parsed?.optString("tempo", "105 BPM").orEmpty()
                    val audioPrompt = "Studio-quality musical instrumental track for $subject, $genre, $mood, $tempo, featuring $instruments"
                    OpenGenerativeAiClient.generateAudio(
                        context = context,
                        prompt = audioPrompt,
                        durationSec = 15
                    )
                }
                if (audioResult is OpenGenAiResult.MediaSuccess) {
                    jsonPayload = runCatching {
                        JSONObject(jsonPayload).apply {
                            put("localAudioPath", audioResult.file.absolutePath)
                            put("audioModelUsed", audioResult.modelUsed)
                        }.toString()
                    }.getOrDefault(jsonPayload)
                    songModelUsed = "Open-Generative-AI MMAudio × Sonic Studio 🎵"
                }
            }
        }

        val text = if (isBengali) {
            if (isGfMode) {
                "🎵 সোনা, তোমার অনুরোধ অনুযায়ী গানের লিরিক্স ও স্টুডিও অডিও প্রস্তুত:\n**$subject** ❤️"
            } else {
                "🎵 আপনার অনুরোধে গানের লিরিক্স, কর্ড ও মিউজিক ট্র্যাক তৈরি সম্পন্ন হয়েছে:\n**$subject**"
            }
        } else {
            if (isGfMode) {
                "🎵 Sweetheart, here is your custom song track & lyrics for:\n**$subject** ❤️"
            } else {
                "🎵 AI Song Composition & Studio Track generated:\n**$subject**"
            }
        }

        context?.let { ctx ->
            runCatching {
                val parsed = JSONObject(jsonPayload)
                val title = parsed.optString("title", subject).ifBlank { "ayra_song" }
                val safeName = StorageHelper.sanitizeFileName("${title}_${System.currentTimeMillis()}.txt")
                val sheetText = buildString {
                    append("Title: ").append(title).append("\n")
                    append("Genre: ").append(parsed.optString("genre", "")).append(" | ")
                    append("Tempo: ").append(parsed.optString("tempo", "")).append(" | ")
                    append("Key: ").append(parsed.optString("key", "")).append("\n")
                    append("Chords: ").append(parsed.optString("chords", "")).append("\n\n")
                    append(parsed.optString("lyrics", ""))
                }.toByteArray(Charsets.UTF_8)
                EncryptedVaultStorage.storeEncryptedBytes(
                    context = ctx,
                    folder = ExportPaths.GENERATED_AUDIO,
                    originalName = safeName,
                    mimeType = "text/plain",
                    plaintextBytes = sheetText
                )
                sheetText.fill(0)
            }
        }

        return AiResponse(
            text = text,
            craftType = "SONG",
            craftPayload = jsonPayload,
            modelUsed = songModelUsed
        )
    }

    internal fun parseSongJsonOrWrap(raw: String, fallbackSubject: String, isBengali: Boolean): String {
        val cleaned = raw
            .replace(Regex("```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        if (cleaned.isBlank()) return ""
        val startIdx = cleaned.indexOf('{')
        val endIdx = cleaned.lastIndexOf('}')
        if (startIdx >= 0 && endIdx > startIdx) {
            val parsed = runCatching { JSONObject(cleaned.substring(startIdx, endIdx + 1)) }.getOrNull()
            if (parsed != null && parsed.optString("lyrics").isNotBlank()) {
                parsed.put("artist", "Ayra AI Music Studio")
                if (parsed.optString("chords").isBlank()) parsed.put("chords", "Am - F - C - G")
                if (parsed.optString("tempo").isBlank()) parsed.put("tempo", "105 BPM")
                if (parsed.optString("key").isBlank()) parsed.put("key", "C Major")
                return parsed.toString()
            }
        }
        return if (cleaned.length >= 25) {
            JSONObject().apply {
                put("title", fallbackSubject.replaceFirstChar { it.uppercase() })
                put("artist", "Ayra AI Music Studio")
                put("genre", if (isBengali) "Adhunik / Acoustic" else "Modern Acoustic Pop")
                put("tempo", "105 BPM")
                put("key", "C Major")
                put("chords", "C - G - Am - F")
                put("lyrics", cleaned)
            }.toString()
        } else ""
    }

    suspend fun generate3dModelCraft(
        prompt: String,
        currentPersona: String,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null,
        attachedImageBase64: String? = null
    ): AiResponse {
        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val resolvedPrompt = AiMediaPromptSynthesizer.resolveContextAwarePrompt(
            rawPrompt = prompt,
            type = "3D",
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val lower = resolvedPrompt.lowercase(Locale.ROOT)
        val cleanedSubject = resolvedPrompt
            .replace(Regex("(?i)^(please\\s+)?(make|create|generate|build|3d\\s+model|3d\\s+বানাও|3d)\\s*(of|a|an)?\\s*"), "")
            .trim()
        val substantiveWords = cleanedSubject.split(Regex("\\s+")).filter { it.length > 1 && !it.all { ch -> ch.isDigit() } }
        val (modelKind, presetTitle) = when {
            lower.contains("car") || lower.contains("গাড়ি") || lower.contains("sports") -> Pair("CAR", "Cyber Sports Car 3D")
            lower.contains("ship") || lower.contains("space") || lower.contains("rocket") || lower.contains("মহাকাশ") -> Pair("SPACESHIP", "Interstellar Fighter 3D")
            lower.contains("robot") || lower.contains("রোবট") || lower.contains("droid") -> Pair("ROBOT", "Cyber Android Mech 3D")
            lower.contains("diamond") || lower.contains("crystal") || lower.contains("হীরা") -> Pair("DIAMOND", "Holographic Diamond 3D")
            lower.contains("sphere") || lower.contains("planet") || lower.contains("ball") || lower.contains("গোলক") -> Pair("SPHERE", "Geodesic Sphere 3D")
            else -> Pair("CUSTOM_AI", if (cleanedSubject.isNotBlank()) "3D ${cleanedSubject.replaceFirstChar { it.uppercase() }}" else "Holographic Cyber Core 3D")
        }
        val shouldTryAi3d = modelKind == "CUSTOM_AI" || substantiveWords.size >= 4
        val baseTitle = if (modelKind == "CUSTOM_AI" || substantiveWords.size < 4) presetTitle else "3D ${cleanedSubject.replaceFirstChar { it.uppercase() }}"

        var mesh = if (modelKind == "CUSTOM_AI") Model3dMeshCatalog.getMesh("CYBER_CORE") else Model3dMeshCatalog.getMesh(modelKind)
        var effectiveKind = if (modelKind == "CUSTOM_AI") "CYBER_CORE" else modelKind
        var usedFallbackPreset = false

        if (shouldTryAi3d && context != null && hasCloudOrFirebaseAi()) {
            val contextBlock = AiMediaPromptSynthesizer.formatConversationAndDocContext(
                conversationHistory = conversationHistory,
                attachedDocumentText = attachedDocumentText,
                attachedDocumentName = attachedDocumentName
            )
            val contextHint = if (contextBlock.isNotBlank()) "\nPrior context:\n$contextBlock\n" else ""
            val objPrompt = """
                Generate a clean, low-poly 3D geometric mesh in Wavefront .OBJ format representing: "$baseTitle" (request: "$prompt").$contextHint
                Output ONLY valid `v x y z` vertex lines (12-36 vertices, coordinates in -1.5..1.5) followed by `f i1 i2 i3` (or quad `f i1 i2 i3 i4`) 1-based face lines (at least 6 faces). No markdown, no explanations.
            """.trimIndent()

            var aiObj = withTimeoutOrNull(14_000L) {
                try {
                    ProviderPool(context, externalAiProviders).executeSync(
                        ChatRequest(
                            prompt = objPrompt,
                            mode = ProviderPoolMode.FAST,
                            history = conversationHistory,
                            imageBase64 = attachedImageBase64,
                            documentText = attachedDocumentText,
                            systemPromptOverride = "You are a 3D CAD geometry generator outputting strictly raw Wavefront .OBJ `v` and `f` lines."
                        )
                    ).text
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.d("AiCraftGenerators", "3D OBJ synthesis via ProviderPool unavailable: ${e.message}")
                    ""
                }
            }.orEmpty()

            if (Model3dMeshCatalog.parseWavefrontObj(aiObj, "CUSTOM_AI") == null && FirebaseAiEngine.isAvailable(context)) {
                aiObj = withTimeoutOrNull(14_000L) {
                    try {
                        firebaseAiEngine.generateTextDetailed(
                            prompt = objPrompt,
                            systemPrompt = "You are a 3D CAD geometry generator outputting strictly raw Wavefront .OBJ `v` and `f` lines.",
                            imageBase64 = attachedImageBase64,
                            enableSearchGrounding = false
                        ).text
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.d("AiCraftGenerators", "3D OBJ synthesis via Firebase AI unavailable: ${e.message}")
                        ""
                    }
                }.orEmpty()
            }

            val parsedMesh = Model3dMeshCatalog.parseWavefrontObj(aiObj, "CUSTOM_AI")
            if (parsedMesh != null) {
                mesh = parsedMesh
                effectiveKind = "CUSTOM_AI"
            } else if (modelKind == "CUSTOM_AI") {
                usedFallbackPreset = true
            }
        } else if (modelKind == "CUSTOM_AI") {
            usedFallbackPreset = true
        }

        val displayTitle = if (usedFallbackPreset) {
            "Cyber Core 3D (Fallback Preset for \"$baseTitle\")"
        } else {
            baseTitle
        }

        val objText = Model3dMeshCatalog.buildWavefrontObj(mesh, displayTitle)
        val jsonPayload = JSONObject().apply {
            put("title", displayTitle)
            put("kind", effectiveKind)
            put("isFallback", usedFallbackPreset)
            put("vertices", mesh.vertexCount)
            put("edges", mesh.edgeCount)
            put("faces", mesh.faceCount)
            put("format", "Wavefront .OBJ / Holographic WebGL")
            put("objContent", objText)
        }.toString()

        val fallbackBanner = if (usedFallbackPreset) {
            if (isBengali) "\n*(নোট: কাস্টম AI মেশ তৈরি না হওয়ায় ডিফল্ট ৩ডি Cyber Core প্রিসেট প্রদর্শিত হচ্ছে)*"
            else "\n*(Note: AI custom mesh synthesis unavailable or returned invalid geometry; displaying Cyber Core 3D preset.)*"
        } else ""

        val text = if (isBengali) {
            if (isGfMode) {
                "🌐 সোনা, তোমার ত্রিমাত্রিক (3D) মডেল প্রস্তুত:\n**$displayTitle**\nনিচে 3D ভিউপোর্টে হাত দিয়ে ঘুরিয়ে ও জুম করে দেখো তো কেমন হয়েছে! ❤️$fallbackBanner"
            } else {
                "🌐 ত্রিমাত্রিক (3D) মডেল লোড করা হয়েছে:\n**$displayTitle**\nনিচের ইন্টারঅ্যাক্টিভ ভিউপোর্টে স্পর্শ করে ৩৬০° কোণে পর্যবেক্ষণ করুন।$fallbackBanner"
            }
        } else {
            if (isGfMode) {
                "🌐 Darling, here is your 3D holographic viewport:\n**$displayTitle**\nRotate and explore it below in 360°! ❤️$fallbackBanner"
            } else {
                "🌐 3D CAD holographic viewport ready:\n**$displayTitle**\nInteract with the 360° spatial geometry below.$fallbackBanner"
            }
        }

        context?.let { ctx ->
            runCatching {
                val safeName = StorageHelper.sanitizeFileName("${displayTitle}_${System.currentTimeMillis()}.obj")
                val dir = File(ctx.filesDir, ExportPaths.GENERATED_3D).apply { if (!exists()) mkdirs() }
                File(dir, safeName).writeText(objText)
            }
        }

        return AiResponse(
            text = text,
            craftType = "3D",
            craftPayload = jsonPayload,
            modelUsed = when {
                effectiveKind == "CUSTOM_AI" -> "Ayra AI 3D Mesh Architect"
                usedFallbackPreset -> "Ayra AI 3D Preset Viewport"
                else -> "Holographic 3D Spatial Engine"
            }
        )
    }
}
