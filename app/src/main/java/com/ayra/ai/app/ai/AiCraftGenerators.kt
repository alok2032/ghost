package com.ayra.ai.app.ai

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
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
import com.ayra.ai.app.ai.studios.HyperframesEngine
import com.ayra.ai.app.ai.studios.OpenMontagePipelineEngine
import com.ayra.ai.app.data.AyraPreferences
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
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    suspend fun generateVideoCraft(
        prompt: String,
        currentPersona: String,
        attachedImageBase64: String? = null
    ): AiResponse {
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

        val higgsfieldPayload = higgsfieldEngine.synthesizeVideoCraftWithAi(prompt, effectiveAspect)
        val cleanSubject = extractSubject(prompt, "VIDEO")
        var finalJsonPayload = higgsfieldPayload.jsonPayload
        var modelLabel = "Hyperframes × OpenMontage × Higgsfield Motion Storyboard 🎬"
        var hasRenderedVideo = false
        val localKeyframeFiles = mutableListOf<File>()

        // 1. Direct ComfyUI Wan 2.1 MP4 if user runs a local/LAN ComfyUI server
        val comfyUrl = context?.let { AyraPreferences.getComfyUiUrl(it) }.orEmpty()
        if (context != null && comfyUrl.isNotBlank()) {
            val outDir = File(context.filesDir, "generated_images")
            val comfyVid = ComfyUiClient().generateVideo(
                baseUrl = comfyUrl,
                prompt = cleanSubject,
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
            prompt = prompt,
            higgsfield = higgsfieldPayload,
            aspectRatio = effectiveAspect
        )

        if (!hasRenderedVideo && context != null) {
            val (_, refinedFramePrompt) = AiStudioImageFallbackHelper.expandVisualPromptSmart(
                context = context,
                externalAiProviders = externalAiProviders,
                firebaseAiEngine = firebaseAiEngine,
                prompt = "$cleanSubject, ${higgsfieldPayload.lighting}, ${higgsfieldPayload.lensType}",
                type = "VIDEO",
                attachedImageBase64 = attachedImageBase64
            )

            // 2a. Firebase AI Image keyframe (Blaze users)
            if (FirebaseAiEngine.isAvailable(context)) {
                val fbFrame = firebaseAiEngine.generateOrEditImage(
                    prompt = refinedFramePrompt,
                    attachedImageBase64 = attachedImageBase64,
                    aspectRatio = effectiveAspect
                )
                if (fbFrame is FirebaseImageResult.Success) {
                    localKeyframeFiles.add(fbFrame.file)
                }
            }

            // 2b. Keyed Pollinations (only when user explicitly holds a key, avoids HTTP 401)
            val allowExternal = !AyraPreferences.isLocalOnlyAiModeEnabled(context) &&
                AyraPreferences.hasExternalAiConsent(context)
            val pollinationsKey = AyraPreferences.getPollinationsKey(context).trim()
            if (localKeyframeFiles.isEmpty() && allowExternal && AyraPreferences.isFreeAiPoolEnabled(context) && pollinationsKey.isNotBlank()) {
                val url = AiMediaPromptSynthesizer.buildImageUrl(
                    prompt = cleanSubject,
                    context = context,
                    preExpandedPrompt = refinedFramePrompt,
                    aspectRatio = effectiveAspect
                )
                val dl = withContext(Dispatchers.IO) {
                    AiMediaPromptSynthesizer.downloadAndVerifyImageToLocalFile(
                        context = context,
                        imageUrl = url,
                        bearerToken = pollinationsKey
                    )
                }.getOrNull()
                if (dl != null) localKeyframeFiles.add(dl)
            }

            // 2c. Keyless AI Horde public SDXL diffusion keyframe (12s fast cap for smooth video launch)
            if (localKeyframeFiles.isEmpty() && allowExternal) {
                val hordeFrame = AiHordeImageClient.generateImage(
                    context = context,
                    prompt = refinedFramePrompt,
                    aspectRatio = effectiveAspect,
                    maxWaitMs = 12_000L
                )
                if (hordeFrame is AiHordeImageResult.Success) {
                    localKeyframeFiles.add(hordeFrame.file)
                }
            }

            // 2d. Spark-free Gemini 3.6 Flash SVG poster keyframe embedded cleanly into Hyperframes
            if (localKeyframeFiles.isEmpty() && hasCloudOrFirebaseAi()) {
                val vecPoster = AiStudioImageFallbackHelper.generateSvgArtworkPng(
                    context = context,
                    externalAiProviders = externalAiProviders,
                    firebaseAiEngine = firebaseAiEngine,
                    cleanSubject = cleanSubject,
                    prompt = prompt,
                    aspectRatio = effectiveAspect,
                    attachedImageBase64 = attachedImageBase64
                )
                if (vecPoster != null) localKeyframeFiles.add(vecPoster)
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
                "Hyperframes × OpenMontage × Higgsfield HD 🎬"
            } else {
                "Hyperframes × OpenMontage Kinetic Cinema 🎬"
            }
        }

        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val shotSummary = montagePlan.shots.joinToString(" -> ") { it.title }

        val replyText = if (isBengali) {
            when {
                hasRenderedVideo -> "🎬 ComfyUI Wan 2.1 থেকে রেন্ডার করা আসল MP4 ভিডিও তৈরি হয়েছে:\n**${montagePlan.title}**\nনিচে ভিডিও প্লেয়ারে প্লে করুন।"
                isGfMode -> "🎬 সোনা, Hyperframes × OpenMontage × Higgsfield দিয়ে ৪-শটের ৬০fps অ্যানিমেটেড ভিডিও তৈরি করেছি:\n**${montagePlan.title}**\nসিন: $shotSummary ❤️"
                else -> "🎬 **Hyperframes × OpenMontage × Higgsfield** অ্যানিমেটেড ভিডিও রেডি:\n**${montagePlan.title}**\nসিন প্ল্যান: $shotSummary\nক্যামেরা: ${montagePlan.cameraMotion} • লেন্স: ${montagePlan.lensType}"
            }
        } else {
            when {
                hasRenderedVideo -> "🎬 Real MP4 video rendered via ComfyUI Wan 2.1 for:\n**${montagePlan.title}**"
                isGfMode -> "🎬 Sweetheart, crafted a 60fps multi-scene video via Hyperframes × OpenMontage × Higgsfield:\n**${montagePlan.title}**\nShots: $shotSummary ❤️"
                else -> "🎬 Live 60fps multi-scene video rendered via **Hyperframes × OpenMontage × Higgsfield**:\n**${montagePlan.title}**\nShots: $shotSummary\nCamera: ${montagePlan.cameraMotion} • Optics: ${montagePlan.lensType}"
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
        attachedImageBase64: String? = null
    ): AiResponse {
        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val isEditMode = !attachedImageBase64.isNullOrBlank()
        val aspectRatio = when {
            prompt.contains("16:9") || prompt.contains("landscape", ignoreCase = true) || prompt.contains("wallpaper", ignoreCase = true) -> "16:9"
            prompt.contains("9:16") || prompt.contains("portrait", ignoreCase = true) || prompt.contains("vertical", ignoreCase = true) -> "9:16"
            else -> "1:1"
        }

        // 1. Firebase AI Image (Blaze projects)
        var firebaseFailureReason: String? = null
        if (context != null && FirebaseAiEngine.isAvailable(context)) {
            when (val fbRes = firebaseAiEngine.generateOrEditImage(prompt, attachedImageBase64, aspectRatio)) {
                is FirebaseImageResult.Success -> {
                    val fileUri = Uri.fromFile(fbRes.file).toString()
                    val cleanSubject = extractSubject(prompt, "IMAGE")
                    val captionNote = if (fbRes.caption.isNotBlank()) "\n\n${fbRes.caption}" else ""
                    val replyText = buildImageReplyText(
                        cleanSubject = cleanSubject,
                        engineName = "Gemini 3.1 Flash Image",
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

        // 2. ComfyUI local/LAN GPU studio if configured
        val comfyUrl = context?.let { AyraPreferences.getComfyUiUrl(it) }.orEmpty()
        if (context != null && comfyUrl.isNotBlank()) {
            val outDir = File(context.filesDir, "generated_images")
            val comfyClient = ComfyUiClient()
            val comfyRes = if (!attachedImageBase64.isNullOrBlank()) {
                val refBytes = runCatching { Base64.decode(attachedImageBase64, Base64.DEFAULT) }.getOrNull()
                if (refBytes != null && refBytes.isNotEmpty()) {
                    comfyClient.generateImageToImage(comfyUrl, prompt, refBytes, outDir)
                } else ComfyUiResult.Failure("Invalid reference image bytes")
            } else {
                val (w, h) = when (aspectRatio) {
                    "16:9" -> 1024 to 576
                    "9:16" -> 576 to 1024
                    else -> 768 to 768
                }
                comfyClient.generateImage(comfyUrl, prompt, outDir, width = w, height = h)
            }
            if (comfyRes is ComfyUiResult.ImageSuccess) {
                val fileUri = Uri.fromFile(comfyRes.file).toString()
                val cleanSubject = extractSubject(prompt, "IMAGE")
                return AiResponse(
                    text = buildImageReplyText(cleanSubject, "ComfyUI", isBengali, isGfMode, isEditMode),
                    craftType = "IMAGE",
                    craftPayload = fileUri,
                    modelUsed = if (isEditMode) "ComfyUI Img2Img 🎨" else "ComfyUI Flux.1 🎨"
                )
            }
        }

        if (context == null || AyraPreferences.isLocalOnlyAiModeEnabled(context)) {
            val statusLabel = AiStudioImageFallbackHelper.resolveStudioFailureLabel(context)
            val errText = if (isBengali) {
                "⚠️ **ছবি তৈরি করা সম্ভব হয়নি**\n\nবর্তমানে Local-Only Privacy Mode চালু রয়েছে। ছবি তৈরির জন্য Tools & Keys থেকে External Cloud AI বা ComfyUI URL চালু করুন।"
            } else {
                "⚠️ **Image Generation Paused ($statusLabel)**\n\nLocal-Only Privacy Mode is active and no local ComfyUI server is configured."
            }
            return AiResponse(text = errText, modelUsed = statusLabel)
        }

        // Expand prompt smartly (Vision-aware on edits + Bengali/Banglish translation -> photographic English)
        val (cleanSubject, expandedPrompt) = AiStudioImageFallbackHelper.expandVisualPromptSmart(
            context = context,
            externalAiProviders = externalAiProviders,
            firebaseAiEngine = firebaseAiEngine,
            prompt = prompt,
            type = "IMAGE",
            attachedImageBase64 = attachedImageBase64
        )

        val allowExternal = AyraPreferences.hasExternalAiConsent(context)
        val pollinationsKey = AyraPreferences.getPollinationsKey(context).trim()

        // 3. Keyed Pollinations Flux (only when user explicitly entered a Pollinations key to prevent HTTP 401)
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

        // 4. Keyless Public Diffusion via AI Horde (zero user API keys required!)
        var hordeFailureReason: String? = null
        if (allowExternal) {
            when (val hordeRes = AiHordeImageClient.generateImage(context, expandedPrompt, aspectRatio)) {
                is AiHordeImageResult.Success -> {
                    return AiResponse(
                        text = buildImageReplyText(cleanSubject, "AI Horde (${hordeRes.workerModel})", isBengali, isGfMode, isEditMode),
                        craftType = "IMAGE",
                        craftPayload = Uri.fromFile(hordeRes.file).toString(),
                        modelUsed = "AI Horde Diffusion Studio 🎨"
                    )
                }
                is AiHordeImageResult.Failure -> {
                    hordeFailureReason = hordeRes.reason
                }
            }
        }

        // 5. Spark-tier Vector-to-PNG Studio using free Firebase Gemini 3.6 Flash / ProviderPool SVG rasterization
        val svgPng = AiStudioImageFallbackHelper.generateSvgArtworkPng(
            context = context,
            externalAiProviders = externalAiProviders,
            firebaseAiEngine = firebaseAiEngine,
            cleanSubject = cleanSubject,
            prompt = prompt,
            aspectRatio = aspectRatio,
            attachedImageBase64 = attachedImageBase64
        )
        if (svgPng != null) {
            val vectorNote = if (isBengali) {
                "\n*(নোট: হাই-ডিফিউশন GPU কিউ/কোটা ব্যস্ত থাকায় **Gemini 3.6 Flash Vector-to-PNG** স্টুডিও দিয়ে উচ্চমানের ইলাস্ট্রেশন তৈরি হয়েছে)*"
            } else {
                "\n*(Rendered via **Gemini 3.6 Flash Vector-to-PNG Studio** while raster diffusion queue is unavailable)*"
            }
            return AiResponse(
                text = buildImageReplyText(cleanSubject, "Gemini Vector Studio", isBengali, isGfMode, isEditMode, vectorNote),
                craftType = "IMAGE",
                craftPayload = Uri.fromFile(svgPng).toString(),
                modelUsed = "Gemini 3.6 Flash Vector-to-PNG Studio 🎨"
            )
        }

        // 6. Honest diagnostic summary with accurate network label
        val statusLabel = AiStudioImageFallbackHelper.resolveStudioFailureLabel(context)
        val details = buildString {
            if (!hordeFailureReason.isNullOrBlank()) append("AI Horde: $hordeFailureReason")
            if (!firebaseFailureReason.isNullOrBlank()) {
                if (isNotEmpty()) append("\n")
                append("Gemini Image: $firebaseFailureReason")
            }
            if (isEmpty()) append("Check internet connectivity or configure ComfyUI in Tools.")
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

    suspend fun generateSongCraft(prompt: String, currentPersona: String): AiResponse {
        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val subject = prompt
            .replace(Regex("(?i)^(please\\s+)?(compose|write|make|gaan\\s+banao|গান\\s+বানাও|গান\\s+লিখ|song|music|গান)\\s*(a\\s+song|song|gaan)?\\s*(about|for)?\\s*"), "")
            .trim().ifEmpty { "Original Composition" }

        var jsonPayload = ""
        if (hasCloudOrFirebaseAi() && context != null) {
            val songPrompt = """
                Compose an original, soulful song about: "$prompt".
                Language: ${if (isBengali) "Bengali (বাংলা)" else "English"}.
                Output ONLY valid raw JSON (no markdown fences) with these exact string fields:
                {"title":"...", "genre":"...", "tempo":"...", "key":"...", "chords":"...", "lyrics":"[Verse 1]\n...\n\n[Chorus]\n...\n\n[Verse 2]\n..."}
            """.trimIndent()

            var raw = try {
                ProviderPool(context, externalAiProviders).executeSync(
                    ChatRequest(
                        prompt = songPrompt,
                        persona = currentPersona,
                        mode = ProviderPoolMode.FAST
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
            val statusLabel = if (context != null && NetworkConnectivityManager.isValidatedInternetAvailable(context)) {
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

        val text = if (isBengali) {
            if (isGfMode) {
                "🎵 সোনা, তোমার অনুরোধ অনুযায়ী গানের লিরিক্স ও সুরের কাঠামো তৈরি করেছি:\n**$subject** ❤️"
            } else {
                "🎵 আপনার অনুরোধে গানের লিরিক্স ও কর্ড তৈরি সম্পন্ন হয়েছে:\n**$subject**"
            }
        } else {
            if (isGfMode) {
                "🎵 Sweetheart, here is the song composition for:\n**$subject** ❤️"
            } else {
                "🎵 AI Song Composition generated:\n**$subject**"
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
            modelUsed = "Sonic Melodic Studio 🎵"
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

    suspend fun generate3dModelCraft(prompt: String, currentPersona: String): AiResponse {
        val isBengali = prompt.any { it in '\u0980'..'\u09FF' }
        val isGfMode = currentPersona == "GF_COMPANION"
        val lower = prompt.lowercase(Locale.ROOT)
        val (modelKind, baseTitle) = when {
            lower.contains("car") || lower.contains("গাড়ি") || lower.contains("sports") -> Pair("CAR", "Cyber Sports Car 3D")
            lower.contains("ship") || lower.contains("space") || lower.contains("rocket") || lower.contains("মহাকাশ") -> Pair("SPACESHIP", "Interstellar Fighter 3D")
            lower.contains("robot") || lower.contains("রোবট") || lower.contains("droid") -> Pair("ROBOT", "Cyber Android Mech 3D")
            lower.contains("diamond") || lower.contains("crystal") || lower.contains("হীরা") -> Pair("DIAMOND", "Holographic Diamond 3D")
            lower.contains("sphere") || lower.contains("planet") || lower.contains("ball") || lower.contains("গোলক") -> Pair("SPHERE", "Geodesic Sphere 3D")
            else -> {
                val cleaned = prompt.replace(Regex("(?i)^(please\\s+)?(make|create|generate|3d\\s+model|3d\\s+বানাও|3d)\\s*(of|a|an)?\\s*"), "").trim()
                Pair("CUSTOM_AI", if (cleaned.isNotBlank()) "3D ${cleaned.replaceFirstChar { it.uppercase() }}" else "Holographic Cyber Core 3D")
            }
        }

        var mesh = if (modelKind == "CUSTOM_AI") Model3dMeshCatalog.getMesh("CYBER_CORE") else Model3dMeshCatalog.getMesh(modelKind)
        var effectiveKind = if (modelKind == "CUSTOM_AI") "CYBER_CORE" else modelKind
        var usedFallbackPreset = false

        if (modelKind == "CUSTOM_AI" && context != null && hasCloudOrFirebaseAi()) {
            val objPrompt = """
                Generate a clean, low-poly 3D geometric mesh in Wavefront .OBJ format representing: "$baseTitle".
                Output ONLY valid `v x y z` vertex lines (12-36 vertices, coordinates in -1.5..1.5) followed by `f i1 i2 i3` (or quad `f i1 i2 i3 i4`) 1-based face lines (at least 6 faces). No markdown, no explanations.
            """.trimIndent()

            var aiObj = withTimeoutOrNull(14_000L) {
                try {
                    ProviderPool(context, externalAiProviders).executeSync(
                        ChatRequest(
                            prompt = objPrompt,
                            mode = ProviderPoolMode.FAST,
                            systemPromptOverride = "You are a 3D CAD geometry generator outputting strictly raw Wavefront .OBJ `v` and `f` lines."
                        )
                    ).text
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ""
                }
            }.orEmpty()

            if (Model3dMeshCatalog.parseWavefrontObj(aiObj, "CUSTOM_AI") == null && FirebaseAiEngine.isAvailable(context)) {
                aiObj = withTimeoutOrNull(14_000L) {
                    try {
                        firebaseAiEngine.generateTextDetailed(
                            prompt = objPrompt,
                            systemPrompt = "You are a 3D CAD geometry generator outputting strictly raw Wavefront .OBJ `v` and `f` lines.",
                            enableSearchGrounding = false
                        ).text
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ""
                    }
                }.orEmpty()
            }

            val parsedMesh = Model3dMeshCatalog.parseWavefrontObj(aiObj, "CUSTOM_AI")
            if (parsedMesh != null) {
                mesh = parsedMesh
                effectiveKind = "CUSTOM_AI"
            } else {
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
