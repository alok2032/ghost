package com.ayra.ai.app.ai.studios

import android.content.Context
import com.ayra.ai.app.ai.AiMediaPromptSynthesizer
import com.ayra.ai.app.ai.FirebaseAiEngine
import com.ayra.ai.app.ai.higgsfield.HiggsfieldVideoPayload
import com.ayra.ai.app.ai.providers.ChatRequest
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ProviderPool
import com.ayra.ai.app.ai.providers.ProviderPoolMode
import com.ayra.ai.app.data.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class MontageShot(
    val index: Int,
    val title: String,
    val subtitle: String,
    val durationSec: Float,
    val cameraMove: String,
    val visualMotif: String,
    val primaryHex: String,
    val accentHex: String,
    val transition: String
)

data class OpenMontagePlan(
    val title: String,
    val subject: String,
    val aspectRatio: String,
    val mood: String,
    val cameraMotion: String,
    val lensType: String,
    val lighting: String,
    val shots: List<MontageShot>,
    val totalDurationSec: Int,
    val generatedByAi: Boolean
) {
    fun toShotsJsonArray(): JSONArray = JSONArray().apply {
        shots.forEach { s ->
            put(
                JSONObject().apply {
                    put("index", s.index)
                    put("title", s.title)
                    put("subtitle", s.subtitle)
                    put("durationSec", s.durationSec.toDouble())
                    put("cameraMove", s.cameraMove)
                    put("visualMotif", s.visualMotif)
                    put("primaryHex", s.primaryHex)
                    put("accentHex", s.accentHex)
                    put("transition", s.transition)
                }
            )
        }
    }
}

/**
 * Agentic Multi-Stage Video Production Pipeline inspired by OpenMontage (OpenMontageInc/OpenMontage).
 *
 * Stages:
 * 1. Script & Shot Breakdown (AI Director via ProviderPool / FirebaseAiEngine)
 * 2. Higgsfield Optical Camera Physics & Lighting Binding
 * 3. Quality Gate Validation (sanitized palette colors, safe durations, non-empty subtitles)
 */
class OpenMontagePipelineEngine(
    private val context: Context?,
    private val externalAiProviders: ExternalAiProviders = ExternalAiProviders(context),
    private val firebaseAiEngine: FirebaseAiEngine = FirebaseAiEngine(context)
) {

    @JvmOverloads
    suspend fun planMontage(
        prompt: String,
        higgsfield: HiggsfieldVideoPayload,
        aspectRatio: String = "16:9",
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): OpenMontagePlan = withContext(Dispatchers.IO) {
        val cleanSubject = higgsfield.subject.ifBlank { prompt.trim() }
        val lower = "$prompt $cleanSubject".lowercase()
        val motifDefault = inferVisualMotif(lower)
        val palette = inferMoodPalette(lower)

        val rawAiJson = fetchAiMontagePlanJson(
            subject = cleanSubject,
            aspectRatio = aspectRatio,
            higgsfield = higgsfield,
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val aiShots = parseMontageShots(rawAiJson, motifDefault, palette.first, palette.second)

        val finalShots = if (aiShots.size >= 3) {
            aiShots.take(5)
        } else {
            buildDeterministicShotPlan(
                subject = cleanSubject,
                higgsfield = higgsfield,
                motif = motifDefault,
                primaryHex = palette.first,
                accentHex = palette.second
            )
        }

        val totalSecs = finalShots.sumOf { it.durationSec.toDouble() }.toInt().coerceIn(8, 30)
        val mood = rawAiJson?.let { runCatching { extractJsonObject(it)?.optString("mood") }.getOrNull() }
            ?.takeIf { !it.isNullOrBlank() }
            ?: inferMoodLabel(lower)

        OpenMontagePlan(
            title = rawAiJson?.let { runCatching { extractJsonObject(it)?.optString("title") }.getOrNull() }
                ?.takeIf { !it.isNullOrBlank() }
                ?: cleanSubject.replaceFirstChar { it.uppercase() },
            subject = cleanSubject,
            aspectRatio = aspectRatio,
            mood = mood,
            cameraMotion = higgsfield.cameraMotion,
            lensType = higgsfield.lensType,
            lighting = higgsfield.lighting,
            shots = finalShots,
            totalDurationSec = totalSecs,
            generatedByAi = aiShots.size >= 3
        )
    }

    private suspend fun fetchAiMontagePlanJson(
        subject: String,
        aspectRatio: String,
        higgsfield: HiggsfieldVideoPayload,
        conversationHistory: List<ChatMessage> = emptyList(),
        attachedDocumentText: String? = null,
        attachedDocumentName: String? = null
    ): String? {
        val canUseAi = context != null &&
            (FirebaseAiEngine.isAvailable(context) || externalAiProviders.hasAnyConfiguredProvider())
        if (!canUseAi) return null

        val contextBlock = AiMediaPromptSynthesizer.formatConversationAndDocContext(
            conversationHistory = conversationHistory,
            attachedDocumentText = attachedDocumentText,
            attachedDocumentName = attachedDocumentName
        )
        val contextSection = if (contextBlock.isNotBlank()) "\nPrior context:\n$contextBlock\n" else ""

        val directorPrompt = """
            Build a 4-shot cinematic video montage production script for: "$subject" ($aspectRatio).$contextSection
            Camera profile: ${higgsfield.cameraMotion} • Optics: ${higgsfield.lensType} • Lighting: ${higgsfield.lighting}.
            Output ONLY raw valid JSON (no markdown fences) with this exact schema:
            {
              "title": "short cinematic title",
              "mood": "atmospheric mood in 2-3 words",
              "shots": [
                {
                  "title": "Shot 1 Title",
                  "subtitle": "Vivid concise subtitle max 12 words",
                  "durationSec": 4,
                  "cameraMove": "Push-In / Orbit / Tracking / Pull-Back",
                  "visualMotif": "aurora|neon_city|cosmos|ocean|forest|cyber_core|golden_sunset",
                  "primaryHex": "#00E5FF",
                  "accentHex": "#B388FF",
                  "transition": "crossfade"
                }
              ]
            }
        """.trimIndent()

        // Try direct FirebaseAiEngine Flash first (low latency, keyless on Spark) or ProviderPool
        val directFb = if (FirebaseAiEngine.isAvailable(context)) {
            withTimeoutOrNull(9_000L) {
                try {
                    firebaseAiEngine.generateTextDetailed(
                        prompt = directorPrompt,
                        systemPrompt = "You are OpenMontage Director AI. Respond ONLY with raw compact valid JSON.",
                        enableSearchGrounding = false
                    ).text
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    android.util.Log.d("OpenMontagePipeline", "Direct Firebase shot plan fallback: ${e.message}")
                    ""
                }
            }.orEmpty()
        } else ""

        if (extractJsonObject(directFb) != null) return directFb

        return withTimeoutOrNull(8_000L) {
            try {
                ProviderPool(context, externalAiProviders).executeSync(
                    ChatRequest(
                        prompt = directorPrompt,
                        mode = ProviderPoolMode.FAST,
                        history = conversationHistory,
                        documentText = attachedDocumentText,
                        systemPromptOverride = "You are OpenMontage Director AI. Respond ONLY with valid compact JSON."
                    )
                ).text
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                android.util.Log.d("OpenMontagePipeline", "ProviderPool shot plan fallback: ${e.message}")
                null
            }
        }
    }

    internal fun parseMontageShots(
        rawText: String?,
        defaultMotif: String,
        defaultPrimary: String,
        defaultAccent: String
    ): List<MontageShot> {
        val root = extractJsonObject(rawText ?: return emptyList()) ?: return emptyList()
        val arr = root.optJSONArray("shots") ?: return emptyList()
        val allowedMotifs = setOf("aurora", "neon_city", "cosmos", "ocean", "forest", "cyber_core", "golden_sunset")
        val shots = mutableListOf<MontageShot>()

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("title").trim().take(48)
            val subtitle = obj.optString("subtitle").trim().take(120)
            if (title.isBlank() || subtitle.isBlank()) continue
            val duration = obj.optDouble("durationSec", 4.0).toFloat().coerceIn(2.5f, 7.0f)
            val cameraMove = obj.optString("cameraMove", "Smooth Tracking").trim().ifBlank { "Smooth Tracking" }
            val motif = obj.optString("visualMotif", defaultMotif).trim().lowercase()
                .let { if (it in allowedMotifs) it else defaultMotif }
            val primaryHex = sanitizeHexColor(obj.optString("primaryHex", defaultPrimary), defaultPrimary)
            val accentHex = sanitizeHexColor(obj.optString("accentHex", defaultAccent), defaultAccent)
            val transition = obj.optString("transition", "crossfade").trim().ifBlank { "crossfade" }

            shots.add(
                MontageShot(
                    index = shots.size + 1,
                    title = title,
                    subtitle = subtitle,
                    durationSec = duration,
                    cameraMove = cameraMove,
                    visualMotif = motif,
                    primaryHex = primaryHex,
                    accentHex = accentHex,
                    transition = transition
                )
            )
        }
        return shots
    }

    private fun extractJsonObject(raw: String): JSONObject? {
        val cleaned = raw
            .replace(Regex("```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            JSONObject(cleaned.substring(start, end + 1))
        } catch (e: Exception) {
            null
        }
    }

    private fun sanitizeHexColor(raw: String, fallback: String): String {
        val candidate = raw.trim()
        return if (Regex("^#[0-9A-Fa-f]{6}$").matches(candidate)) candidate else fallback
    }

    private fun buildDeterministicShotPlan(
        subject: String,
        higgsfield: HiggsfieldVideoPayload,
        motif: String,
        primaryHex: String,
        accentHex: String
    ): List<MontageShot> {
        val clean = subject.take(64).ifBlank { "Cinematic Scene" }
        return listOf(
            MontageShot(1, "Establishing Frame", "$clean — Wide $motif opening reveal", 3.8f, "Slow Push-In", motif, primaryHex, accentHex, "fade_in"),
            MontageShot(2, "Optical Tracking", "${higgsfield.cameraMotion} across $clean", 4.0f, higgsfield.cameraMotion, motif, accentHex, primaryHex, "crossfade"),
            MontageShot(3, "Dynamic Detail", "${higgsfield.lensType} • ${higgsfield.lighting}", 3.8f, "Orbit Dolly", motif, primaryHex, accentHex, "wipe"),
            MontageShot(4, "Cinematic Finale", "$clean — Luminous horizon settle", 3.4f, "Pull-Back", motif, accentHex, primaryHex, "crossfade")
        )
    }

    private fun inferVisualMotif(lower: String): String = when {
        lower.contains("space") || lower.contains("galaxy") || lower.contains("star") || lower.contains("moon") || lower.contains("cosmic") || lower.contains("মহাকাশ") || lower.contains("চাঁদ") -> "cosmos"
        lower.contains("cyber") || lower.contains("city") || lower.contains("neon") || lower.contains("drone") || lower.contains("car") || lower.contains("শহর") -> "neon_city"
        lower.contains("ocean") || lower.contains("sea") || lower.contains("water") || lower.contains("wave") || lower.contains("সমুদ্র") || lower.contains("নদী") -> "ocean"
        lower.contains("forest") || lower.contains("nature") || lower.contains("tree") || lower.contains("jungle") || lower.contains("পাহাড়") -> "forest"
        lower.contains("sunset") || lower.contains("sun") || lower.contains("gold") || lower.contains("fire") || lower.contains("সূর্য") -> "golden_sunset"
        lower.contains("robot") || lower.contains("ai") || lower.contains("tech") || lower.contains("রোবট") -> "cyber_core"
        else -> "aurora"
    }

    private fun inferMoodPalette(lower: String): Pair<String, String> = when {
        lower.contains("sunset") || lower.contains("fire") || lower.contains("gold") -> "#FF8A00" to "#FF2E63"
        lower.contains("forest") || lower.contains("nature") || lower.contains("emerald") -> "#00E676" to "#00B0FF"
        lower.contains("ocean") || lower.contains("water") -> "#00E5FF" to "#1E88E5"
        lower.contains("cosmos") || lower.contains("space") || lower.contains("galaxy") -> "#7C4DFF" to "#00E5FF"
        else -> "#00F0FF" to "#C026D3"
    }

    private fun inferMoodLabel(lower: String): String = when {
        lower.contains("action") || lower.contains("fast") || lower.contains("drone") -> "High-Energy Futuristic"
        lower.contains("romantic") || lower.contains("love") || lower.contains("sunset") -> "Warm Ethereal Glow"
        else -> "Atmospheric Cinema"
    }
}
