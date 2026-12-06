package com.ayra.ai.app.ai

import android.content.Context
import android.graphics.BitmapFactory
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.security.NetworkSecurityHelper
import com.ayra.ai.app.security.NetworkSecurityHelper.readBounded
import com.ayra.ai.app.security.UrlValidationResult
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object AiMediaPromptSynthesizer {

    private val httpClient: OkHttpClient by lazy {
        ExternalAiProviders.sharedFastWebClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(4500, TimeUnit.MILLISECONDS)
            .build()
    }

    private val imageDownloadClient: OkHttpClient by lazy {
        ExternalAiProviders.sharedFastWebClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(22, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private const val MAX_PROMPT_CACHE = 200
    private val promptCache = ConcurrentHashMap<String, Pair<String, String>>()

    private val bengaliToEnglishSubjectMap = mapOf(
        "বিড়াল" to "cute fluffy domestic cat",
        "বিড়ালের" to "cute fluffy domestic cat",
        "কুকুর" to "playful golden retriever dog",
        "রাজকন্যা" to "fairytale royal princess with ornate tiara and gown",
        "রাজকন্যার" to "fairytale royal princess with ornate tiara and gown",
        "গাড়ি" to "futuristic hypercar sleek sports car",
        "গাড়ির" to "futuristic hypercar sleek sports car",
        "মহাকাশ" to "deep space with luminous nebulae and galaxies",
        "চাঁদ" to "realistic glowing moon in dark cosmic night sky",
        "চাঁদে" to "astronaut on the lunar surface with earth in background",
        "সূর্য" to "blazing golden sun with solar flares in space",
        "বাঘ" to "majestic royal bengal tiger in lush green jungle",
        "সিংহ" to "noble male lion with golden mane in savannah",
        "ফুল" to "vibrant blooming flowers in a sunlit garden",
        "গোলাপ" to "ultra-detailed red roses with delicate dewdrops",
        "সমুদ্র" to "tropical azure ocean with gentle waves and coral reef",
        "সৈকত" to "peaceful sandy tropical beach at sunset",
        "পাহাড়" to "snow-capped majestic alpine mountain peaks",
        "সূর্যাস্ত" to "dramatic vibrant golden sunset over horizon",
        "মেয়ে" to "beautiful cinematic portrait of an elegant woman",
        "ছেলে" to "portrait of a handsome young man",
        "রোবট" to "sentient humanoid cyber android with neon circuitry",
        "বাড়ি" to "luxurious modern architectural glass villa with infinity pool",
        "পাখি" to "vivid colorful exotic bird with iridescent feathers",
        "শহর" to "futuristic cyberpunk neon metropolis skyline",
        "নদী" to "crystal clear winding river reflecting starlight",
        "অ্যানিমে" to "stunning Makoto Shinkai style anime character landscape",
        "কার্টুন" to "delightful Pixar 3D animated character",
        "ড্রাগন" to "majestic fire-breathing dragon over ancient castle",
        "ঘোড়া" to "powerful wild black stallion galloping on beach",
        "বৃষ্টি" to "romantic rainy city street with neon reflections",
        "বাচ্চা" to "happy adorable baby with sparkling eyes",
        "মা" to "loving affectionate mother holding child portrait",
        "মসজিদ" to "grand illuminated islamic mosque architecture at twilight",
        "মন্দির" to "ornate ancient stone temple with warm lantern glow",
        "গ্রাম" to "serene lush green Bengali countryside village at golden hour",
        "নৌকা" to "traditional wooden boat gliding over calm misty river",
        "রাত" to "starry midnight sky with glowing city lights",
        "আকাশ" to "dramatic vibrant sky with volumetric twilight clouds",
        "মেঘ" to "soft golden-lit dramatic cumulus clouds at sunset",
        "বই" to "vintage leather-bound open book with warm cozy desk lamp",
        "কফি" to "steaming artisan latte coffee cup on rustic wooden cafe table",
        "বাংলাদেশ" to "vibrant scenic landscape of Bengal with emerald rivers and sunlit fields",
        "ঢাকা" to "bustling vibrant Dhaka cityscape at golden sunset",
        "চশমা" to "stylish modern eyeglasses reflecting neon studio lights",
        "বাইক" to "sleek futuristic superbike motorcycle on neon wet asphalt",
        "প্লেন" to "commercial jetliner soaring above glowing sunset clouds",
        "জঙ্গল" to "sunbeams piercing through dense emerald tropical rainforest",
        "প্রাসাদ" to "majestic glowing fairytale palace with marble arches",
        "জলপ্রপাত" to "powerful crystal turquoise waterfall cascading over mossy cliffs"
    )

    internal fun isReferentialFollowUpPrompt(prompt: String): Boolean {
        val lower = prompt.lowercase(Locale.ROOT).trim()
        val referentialEn = Regex(
            """\b(that|this|it|them|those|these|above|previous|earlier|before|same|aforementioned|described)\b"""
        )
        val referentialBnLatin = Regex(
            """\b(eta|ota|sheta|setar|etar|otar|age|ager|ei|oi|sei)\b"""
        )
        if (referentialEn.containsMatchIn(lower) || referentialBnLatin.containsMatchIn(lower)) {
            return true
        }
        if (Regex("(এটা|ওটা|সেটা|এটার|ওটার|সেটার|আগে|আগের|উপরের|এইটা|ওইটা)").containsMatchIn(prompt)) {
            return true
        }
        val stripped = extractCleanSubjectOrNull(prompt)
        if (stripped.isBlank()) return true
        val remainingWords = stripped
            .replace(Regex("(?i)\\b(a|an|the|of|on|for|about|in|with|like|from|please|now|ekta|akta|niye|diye)\\b"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length > 1 }
        return remainingWords.size <= 1
    }

    internal fun formatConversationAndDocContext(
        conversationHistory: List<ChatMessage>,
        attachedDocumentText: String?,
        attachedDocumentName: String?,
        maxMessages: Int = 6,
        maxChars: Int = 1800
    ): String {
        val sections = mutableListOf<String>()
        val recent = conversationHistory
            .asSequence()
            .filter { msg ->
                val t = msg.content.trim()
                t.isNotBlank() && !t.startsWith("⚠️")
            }
            .toList()
            .takeLast(maxMessages)
        if (recent.isNotEmpty()) {
            val chatBlock = recent.joinToString("\n") { msg ->
                val roleLabel = if (msg.role.equals("user", ignoreCase = true)) "User" else "Assistant"
                val cleanMsg = msg.content
                    .replace(Regex("```[\\s\\S]*?```"), "[code]")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(360)
                "$roleLabel: $cleanMsg"
            }
            sections.add("Recent Conversation:\n$chatBlock")
        }
        if (!attachedDocumentText.isNullOrBlank()) {
            val docLabel = attachedDocumentName?.takeIf { it.isNotBlank() } ?: "Document"
            sections.add("Attached Document ($docLabel):\n${attachedDocumentText.trim().take(900)}")
        }
        return sections.joinToString("\n\n").take(maxChars)
    }

    internal fun extractLatestSubstantiveTopic(
        conversationHistory: List<ChatMessage>,
        attachedDocumentText: String? = null
    ): String {
        val candidates = conversationHistory
            .asReversed()
            .asSequence()
            .map { it.content.trim() }
            .filter { txt ->
                txt.length >= 6 &&
                    !txt.startsWith("⚠️") &&
                    !isReferentialOnlyBoilerplate(txt)
            }
            .toList()

        val chosen = candidates.firstOrNull { msg ->
            val words = msg.split(Regex("\\s+")).count { it.length > 2 }
            words >= 3
        } ?: candidates.firstOrNull()

        val fromHistory = chosen
            ?.replace(Regex("[#*_`>]+"), " ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(220)
            .orEmpty()

        if (fromHistory.isNotBlank()) return fromHistory

        return attachedDocumentText
            ?.replace(Regex("===+.*?===+"), " ")
            ?.replace(Regex("[#*_`>]+"), " ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(220)
            .orEmpty()
    }

    private fun isReferentialOnlyBoilerplate(text: String): Boolean {
        val stripped = extractCleanSubjectOrNull(text)
        if (stripped.isBlank()) return false
        val cleanedWords = stripped.split(Regex("\\s+")).filter { it.length > 2 }
        return cleanedWords.size <= 2 && isReferentialFollowUpPrompt(text)
    }

    @JvmOverloads
    internal fun resolveContextAwarePrompt(
        rawPrompt: String,
        type: String = "IMAGE",
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): String {
        val hasContext = conversationHistory.isNotEmpty() || !attachedDocumentText.isNullOrBlank()
        if (!hasContext) return rawPrompt
        val topic = extractLatestSubstantiveTopic(conversationHistory, attachedDocumentText)
        if (topic.isBlank()) return rawPrompt

        val cleanDirect = extractCleanSubjectOrNull(rawPrompt)
        return if (isReferentialFollowUpPrompt(rawPrompt) || cleanDirect.isBlank()) {
            if (cleanDirect.isBlank()) {
                topic
            } else {
                val nonFillerTokens = cleanDirect
                    .replace(
                        Regex(
                            """(?i)\b(that|this|it|them|those|these|above|previous|earlier|before|same|from|like|about|for|of|the|a|an|based|on|make|now|please|eta|ota|sheta|setar|etar|otar|age|ager|ei|oi|niye|ekta|akta)\b"""
                        ),
                        " "
                    )
                    .replace(Regex("(এটা|ওটা|সেটা|এটার|ওটার|সেটার|আগে|আগের|উপরের|এইটা|ওইটা|নিয়ে|বানাও|ছবি|ভিডিও|গান|মডেল|দাও|করো)"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (nonFillerTokens.isBlank()) topic else "$topic — $nonFillerTokens"
            }
        } else {
            rawPrompt
        }
    }

    /**
     * Translates and refines any user prompt into a high-fidelity Flux English prompt with <1ms repeat caching.
     */
    @JvmOverloads
    fun synthesizeVisualPrompt(
        rawPrompt: String,
        type: String = "IMAGE",
        context: android.content.Context? = null,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): Pair<String, String> {
        val hasExternalContext = conversationHistory.isNotEmpty() || !attachedDocumentText.isNullOrBlank()
        val resolvedInput = resolveContextAwarePrompt(
            rawPrompt = rawPrompt,
            type = type,
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val cleanSubject = extractCleanSubject(resolvedInput)
        val cacheKey = "${type.uppercase(Locale.ROOT)}:${cleanSubject.lowercase(Locale.ROOT)}"
        if (!hasExternalContext) {
            promptCache[cacheKey]?.let { return it }
        }

        fun cacheAndReturn(expanded: String): Pair<String, String> {
            val pair = Pair(cleanSubject, expanded)
            if (!hasExternalContext) {
                if (promptCache.size >= MAX_PROMPT_CACHE) promptCache.clear()
                promptCache[cacheKey] = pair
            }
            return pair
        }

        val canUseExternal = context != null &&
            !com.ayra.ai.app.data.AyraPreferences.isLocalOnlyAiModeEnabled(context) &&
            com.ayra.ai.app.data.AyraPreferences.hasExternalAiConsent(context)

        val contextBlock = if (hasExternalContext) {
            formatConversationAndDocContext(conversationHistory, attachedDocumentText, attachedDocumentName)
        } else ""
        val expanderInput = if (contextBlock.isNotBlank()) {
            "$contextBlock\n\nUser visual request: $rawPrompt\nResolved subject: $cleanSubject"
        } else {
            cleanSubject
        }

        if (canUseExternal) {
            val geminiKey = com.ayra.ai.app.data.AyraPreferences.getEffectiveGeminiKey(context)
            if (geminiKey.isNotBlank()) {
                val expanded = expandViaGemini(expanderInput, geminiKey, type)
                if (expanded.isNotBlank()) {
                    return cacheAndReturn(expanded)
                }
            }

            // Fast OpenAI-compatible expansion fallback (NVIDIA NIM, Groq, Cerebras, OpenRouter)
            val expandedFast = expandViaFastOpenAiProviders(expanderInput, context, type)
            if (expandedFast.isNotBlank()) {
                return cacheAndReturn(expandedFast)
            }
        }

        // Intelligent Offline Bilingual Translation & Photographic Expansion
        val translatedSubject = translateBengaliVisualTerms(cleanSubject)
        val styleTags = if (type == "VIDEO") {
            "4k 60fps cinematic tracking motion shot, dynamic perspective, dramatic volumetric studio lighting, hyper-realistic photorealism, Unreal Engine 5 render style"
        } else {
            "masterpiece, photorealistic 8K, award-winning photography, shot on 35mm lens, f/1.8, ray traced reflections, dramatic volumetric lighting, cinematic color grading"
        }

        val expanded = "$translatedSubject, $styleTags"
        return cacheAndReturn(expanded)
    }

    @JvmOverloads
    fun buildImageUrl(
        prompt: String,
        seed: Long = (100000..999999).random().toLong(),
        context: android.content.Context? = null,
        preExpandedPrompt: String? = null,
        aspectRatio: String = "1:1"
    ): String {
        if (context != null &&
            (com.ayra.ai.app.data.AyraPreferences.isLocalOnlyAiModeEnabled(context) ||
                !com.ayra.ai.app.data.AyraPreferences.hasExternalAiConsent(context))
        ) {
            return ""
        }
        val expandedPrompt = preExpandedPrompt?.takeIf { it.isNotBlank() }
            ?: synthesizeVisualPrompt(prompt, "IMAGE", context).second
        val (width, height) = when (aspectRatio.trim()) {
            "16:9" -> 1024 to 576
            "9:16" -> 576 to 1024
            else -> 768 to 768
        }
        val encoded = URLEncoder.encode(expandedPrompt, "UTF-8")
        return "https://gen.pollinations.ai/image/$encoded?model=flux&width=$width&height=$height&seed=$seed&nologo=true"
    }

    @JvmOverloads
    fun buildVideoPayload(
        prompt: String,
        seed: Long = (100000..999999).random().toLong(),
        context: android.content.Context? = null,
        aspectRatio: String = "16:9",
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): JSONObject {
        val (cleanSubject, expandedPrompt) = synthesizeVisualPrompt(
            rawPrompt = prompt,
            type = "VIDEO",
            context = context,
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val isPortrait = aspectRatio.trim() == "9:16"
        val width = if (isPortrait) 576 else 1024
        val height = if (isPortrait) 1024 else 576
        val canUseExternal = context == null ||
            (!com.ayra.ai.app.data.AyraPreferences.isLocalOnlyAiModeEnabled(context) &&
                com.ayra.ai.app.data.AyraPreferences.hasExternalAiConsent(context))
        val previewUrl = if (canUseExternal) {
            val encodedOpening = URLEncoder.encode("$expandedPrompt, opening wide establishing shot", "UTF-8")
            "https://gen.pollinations.ai/image/$encodedOpening?model=flux&width=$width&height=$height&seed=$seed&nologo=true"
        } else ""
        val keyframes = JSONArray()
        if (canUseExternal) {
            val encodedAction = URLEncoder.encode("$expandedPrompt, dynamic tracking close-up progression", "UTF-8")
            val secondFrameUrl = "https://gen.pollinations.ai/image/$encodedAction?model=flux&width=$width&height=$height&seed=${seed + 17}&nologo=true"
            keyframes.put(previewUrl)
            keyframes.put(secondFrameUrl)
        }

        return JSONObject().apply {
            put("title", cleanSubject.replaceFirstChar { it.uppercase() })
            put("prompt", cleanSubject)
            put("previewUrl", previewUrl)
            put("keyframes", keyframes)
            put("aspectRatio", if (isPortrait) "9:16" else "16:9")
            put("isStoryboardOnly", true)
            put("frameCount", keyframes.length())
        }
    }

    private fun extractCleanSubjectOrNull(prompt: String): String {
        return prompt
            .replace(Regex("(?i)^(please\\s+)?(can\\s+you\\s+)?(make|create|generate|draw|paint|render|show\\s+me|give\\s+me)\\s*(a|an|the)?\\s*"), "")
            .replace(Regex("(?i)^(photo|image|picture|pic|wallpaper|video|animation|clip|chobi|ছবি|ফটো|পিক|ভিডিও)\\s*(of|about|for|er|এর)?\\s*"), "")
            .replace(Regex("(?i)(photo|image|picture|pic|video|animation|chobi|ছবি|ফটো|পিক|ভিডিও)\\s*(banao|toiri\\s+koro|akho|enke\\s+dao|banai\\s+dao|banie\\s+dao|বানাও|আঁকো|তৈরি\\s+করো|এঁকে\\s+দাও|বানিয়ে\\s+দাও)"), "")
            .replace(Regex("(?i)^(ekta|akta|একটি|একটা|একটি\\s+সুন্দর|একটা\\s+সুন্দর)\\s*"), "")
            .replace(Regex("^(ছবি:|ফটো:|পিক:|ভিডিও:|image:|photo:|pic:|video:)"), "")
            .trim()
    }

    private fun extractCleanSubject(prompt: String): String {
        val clean = extractCleanSubjectOrNull(prompt)
        return clean.ifBlank { "Stunning futuristic cyberpunk neon city 8k" }
    }

    private fun translateBengaliVisualTerms(text: String): String {
        var result = text
        for ((bn, en) in bengaliToEnglishSubjectMap) {
            if (result.contains(bn)) {
                result = result.replace(bn, en)
            }
        }
        return result
    }

    private fun expandViaGemini(subject: String, apiKey: String, type: String): String {
        return try {
            val systemInstruction = if (type == "VIDEO") {
                "You are an expert prompt engineer for cinematic AI video synthesis. Convert this visual request into a single sentence vivid 4k video motion prompt describing dynamic movement, lighting, and camera tracking. Output ONLY the English prompt in one line, no markdown, no quotes."
            } else {
                "You are an expert prompt engineer for Flux.1 and photorealistic diffusion. Convert this visual request into a single sentence master photographic English prompt with subject details, lens, lighting, and textures. Output ONLY the English prompt in one line, no markdown, no quotes."
            }

            val url = "https://generativelanguage.googleapis.com/v1beta/models/${FirebaseAiEngine.MODEL_FLASH}:generateContent"
            val requestJson = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().apply {
                        put("text", "$systemInstruction\nUser request: $subject")
                    }))
                }))
            }

            val request = Request.Builder()
                .url(url)
                .addHeader("x-goog-api-key", apiKey)
                .post(requestJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.readBounded()
                    val json = JSONObject(body)
                    val candidates = json.optJSONArray("candidates")
                    if (candidates != null && candidates.length() > 0) {
                        val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
                        val answer = parts?.optJSONObject(0)?.optString("text", "")?.trim() ?: ""
                        if (answer.isNotBlank()) return answer
                    }
                }
            }
            ""
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("MediaSynthesizer", "Gemini prompt expansion unavailable: ${e.message}")
            ""
        }
    }

    private fun expandViaFastOpenAiProviders(
        subject: String,
        context: android.content.Context,
        type: String
    ): String {
        if (com.ayra.ai.app.data.AyraPreferences.isLocalOnlyAiModeEnabled(context) ||
            !com.ayra.ai.app.data.AyraPreferences.hasExternalAiConsent(context)
        ) {
            return ""
        }
        val candidates = mutableListOf<Triple<String, String, String>>()
        val nvidiaKey = com.ayra.ai.app.data.AyraPreferences.getNvidiaKey(context)
        val minimaxKey = com.ayra.ai.app.data.AyraPreferences.getNvidiaMinimaxKey(context)
        val museKey = com.ayra.ai.app.data.AyraPreferences.getNvidiaMuseKey(context)
        if (nvidiaKey.isNotBlank()) {
            candidates.add(Triple("https://integrate.api.nvidia.com/v1/chat/completions", nvidiaKey, ExternalAiProviders.NVIDIA_LLAMA_MODEL))
        }
        if (minimaxKey.isNotBlank()) {
            candidates.add(Triple("https://integrate.api.nvidia.com/v1/chat/completions", minimaxKey, ExternalAiProviders.NVIDIA_MINIMAX_MODEL))
        }
        if (museKey.isNotBlank()) {
            candidates.add(Triple("https://integrate.api.nvidia.com/v1/chat/completions", museKey, ExternalAiProviders.NVIDIA_MUSE_MODEL))
        }
        val groqKey = com.ayra.ai.app.data.AyraPreferences.getGroqKey(context)
        if (groqKey.isNotBlank()) {
            candidates.add(Triple("${com.ayra.ai.app.ai.providers.AiProviderType.GROQ.defaultBaseUrl}chat/completions", groqKey, ExternalAiProviders.GROQ_QWEN_MODEL))
        }
        val cerebrasKey = com.ayra.ai.app.data.AyraPreferences.getCerebrasKey(context)
        if (cerebrasKey.isNotBlank()) {
            candidates.add(Triple("${com.ayra.ai.app.ai.providers.AiProviderType.CEREBRAS.defaultBaseUrl}chat/completions", cerebrasKey, ExternalAiProviders.CEREBRAS_LLAMA_MODEL))
        }
        val openRouterKey = com.ayra.ai.app.data.AyraPreferences.getEffectiveOpenRouterKey(context)
        if (openRouterKey.isNotBlank()) {
            candidates.add(Triple("${com.ayra.ai.app.ai.providers.AiProviderType.OPENROUTER.defaultBaseUrl}chat/completions", openRouterKey, ExternalAiProviders.OPENROUTER_DEFAULT_MODEL))
        }

        for ((endpoint, key, modelId) in candidates) {
            val expanded = expandViaOpenAiEndpoint(subject, endpoint, key, modelId, type)
            if (expanded.isNotBlank()) return expanded
        }
        return ""
    }

    internal fun expandViaOpenAiEndpoint(
        subject: String,
        endpointUrl: String,
        apiKey: String,
        modelId: String,
        type: String,
        clientOverride: OkHttpClient? = null
    ): String {
        return try {
            val systemInstruction = if (type == "VIDEO") {
                "Convert this visual request into a vivid 1-sentence 4k cinematic video prompt in English describing motion, lighting, and camera angle. Output ONLY the prompt."
            } else {
                "Convert this visual request into a vivid 1-sentence photorealistic 8K Flux image prompt in English describing subject, lighting, lens, and texture. Output ONLY the prompt."
            }

            val bodyJson = JSONObject().apply {
                put("model", modelId)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemInstruction))
                    put(JSONObject().put("role", "user").put("content", subject))
                })
                put("max_tokens", 256)
                put("temperature", 0.7)
            }

            val request = Request.Builder()
                .url(endpointUrl)
                .addHeader("Authorization", "Bearer $apiKey")
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            (clientOverride ?: httpClient).newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.readBounded()
                    val json = JSONObject(body)
                    val msg = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                    val raw = if (msg != null && !msg.isNull("content")) msg.optString("content", "") else ""
                    val cleaned = ExternalAiProviders.sanitizeModelOutput(raw)
                    if (cleaned.isNotBlank()) return cleaned.lineSequence().first().trim()
                }
            }
            ""
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("MediaSynthesizer", "Fast prompt expansion unavailable: ${e.message}")
            ""
        }
    }

    /**
     * Downloads a remote image URL into `filesDir/generated_images/` using bounded streaming + SSRF
     * redirect validation and verifies actual raster image dimensions before reporting success.
     */
    @JvmOverloads
    fun downloadAndVerifyImageToLocalFile(
        context: Context,
        imageUrl: String,
        httpClient: OkHttpClient = imageDownloadClient,
        urlValidator: (String) -> UrlValidationResult = {
            NetworkSecurityHelper.validatePublicHttpsUrl(it)
        },
        bearerToken: String? = null
    ): Result<File> {
        if (imageUrl.isBlank()) {
            return Result.failure(IllegalArgumentException("Image URL is blank."))
        }
        val outDir = File(context.filesDir, "generated_images").apply { mkdirs() }
        val destFile = File(outDir, "ayra_flux_${System.currentTimeMillis()}.png")
        return try {
            val reqBuilder = Request.Builder().url(imageUrl).get()
            if (!bearerToken.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer ${bearerToken.trim()}")
            }
            val request = reqBuilder.build()
            NetworkSecurityHelper.executePublicHttpsWithValidatedRedirects(
                client = httpClient,
                initialRequest = request,
                urlValidator = urlValidator
            ).use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Image server returned HTTP ${response.code}")
                }
                val contentType = response.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                if (contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("json")) {
                    throw IOException("Unexpected non-image Content-Type '$contentType'")
                }
                NetworkSecurityHelper.copyBoundedToFile(
                    response = response,
                    destFile = destFile,
                    maxBytes = NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES
                )
            }
            if (!hasValidImageMagicHeader(destFile)) {
                throw IOException("Downloaded file does not match a valid raster image signature.")
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(destFile.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw IOException("Downloaded file is not a valid image.")
            }
            Result.success(destFile)
        } catch (ce: CancellationException) {
            runCatching { destFile.delete() }
            throw ce
        } catch (e: Exception) {
            runCatching { destFile.delete() }
            Result.failure(e)
        }
    }

    private fun hasValidImageMagicHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        val header = ByteArray(12)
        val read = file.inputStream().use { it.read(header) }
        if (read < 4) return false
        val isPng = read >= 8 &&
            header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()
        val isJpeg = header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()
        val isGif = header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte() && header[2] == 'F'.code.toByte()
        val isWebp = read >= 12 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() &&
            header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte()
        val isBmp = header[0] == 'B'.code.toByte() && header[1] == 'M'.code.toByte()
        return isPng || isJpeg || isGif || isWebp || isBmp
    }
}
