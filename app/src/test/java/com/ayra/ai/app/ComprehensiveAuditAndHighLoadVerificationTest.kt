package com.ayra.ai.app

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AiCraftGenerators
import com.ayra.ai.app.ai.AiMediaPromptSynthesizer
import com.ayra.ai.app.ai.AutonomousKnowledgeEngine
import com.ayra.ai.app.ai.FirebaseAiEngine
import com.ayra.ai.app.ai.UnifiedAiEngine
import com.ayra.ai.app.ai.higgsfield.OpenHiggsfieldEngine
import com.ayra.ai.app.ai.AiModelTier
import com.ayra.ai.app.ai.providers.AiModelInfo
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.AiRoutingMode
import com.ayra.ai.app.ai.providers.ChatRequest
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ModelCatalog
import com.ayra.ai.app.ai.providers.ModelTier
import com.ayra.ai.app.ai.providers.ProviderPool
import com.ayra.ai.app.ai.providers.ProviderPoolQueryClassifier
import com.ayra.ai.app.data.AyraPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ComprehensiveAuditAndHighLoadVerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ModelCatalog.clearRuntimeHealth()
        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
        AyraPreferences.setExternalAiConsent(context, true)
        AyraPreferences.setGroqKey(context, "")
        AyraPreferences.setXAiKey(context, "")
        AyraPreferences.setMistralKey(context, "")
        AyraPreferences.setNvidiaKey(context, "")
        AyraPreferences.setPollinationsKey(context, "")
    }

    @After
    fun tearDown() {
        ModelCatalog.clearRuntimeHealth()
        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
        AyraPreferences.setGroqKey(context, "")
        AyraPreferences.setXAiKey(context, "")
        AyraPreferences.setMistralKey(context, "")
        AyraPreferences.setNvidiaKey(context, "")
        AyraPreferences.setPollinationsKey(context, "")
    }

    @Test
    fun multimodalVisionPayloadIncludedOnGroqXaiAndMistralVisionModels(): Unit = runBlocking {
        val sampleB64 = ByteArrayOutputStream().use { baos ->
            val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            bmp.recycle()
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        }

        AyraPreferences.setGroqKey(context, "gsk_test_vision")
        AyraPreferences.setXAiKey(context, "xai_test_vision")
        AyraPreferences.setMistralKey(context, "mistral_test_vision")

        val server = MockWebServer()
        server.start()
        try {
            val capturedBodies = mutableListOf<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    capturedBodies.add(request.body.readUtf8())
                    return MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"choices":[{"message":{"content":"Vision analysis complete"}}]}""")
                }
            }

            val providers = ExternalAiProviders(
                context = context,
                baseUrlOverrides = mapOf(
                    AiProviderType.GROQ to server.url("/groq/").toString(),
                    AiProviderType.XAI to server.url("/xai/").toString(),
                    AiProviderType.MISTRAL to server.url("/mistral/").toString()
                ),
                customHttpClient = OkHttpClient()
            )

            val calls = listOf(
                AiProviderType.GROQ to ExternalAiProviders.GROQ_QWEN_MODEL,
                AiProviderType.XAI to ExternalAiProviders.XAI_DEFAULT_MODEL,
                AiProviderType.MISTRAL to "pixtral-large-latest"
            )
            calls.forEach { (provider, model) ->
                val res = providers.generateChatResponse(
                    prompt = "Describe what is in this photo",
                    systemPrompt = "Analyze image accurately",
                    imageBase64 = sampleB64,
                    preferredProvider = provider,
                    preferredModelId = model
                )
                assertEquals("Vision analysis complete", res.text)
            }

            assertEquals(3, capturedBodies.size)
            capturedBodies.forEachIndexed { idx, rawBody ->
                val json = JSONObject(rawBody)
                val messages = json.getJSONArray("messages")
                val userMsg = messages.getJSONObject(messages.length() - 1)
                val contentArr = userMsg.optJSONArray("content")
                assertNotNull("Provider index $idx should serialize multimodal array content", contentArr)
                assertTrue(contentArr!!.length() >= 2)
                assertEquals("image_url", contentArr.getJSONObject(1).getString("type"))
                assertTrue(
                    contentArr.getJSONObject(1).getJSONObject("image_url").getString("url")
                        .contains("data:image/jpeg;base64,$sampleB64")
                )
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun unverifiedNvidiaNimModelsNotRoutedBlindlyUntilDiscoveredLive() {
        AyraPreferences.setNvidiaKey(context, "nvapi-test-routing-guard")
        val providers = ExternalAiProviders(context)

        // With only NVIDIA NIM configured and no live discovery yet, BEST_QUALITY / REASONING / CODING
        // must route to the verified default meta/llama-3.3-70b-instruct instead of UNVERIFIED preview IDs.
        listOf(AiRoutingMode.BEST_QUALITY, AiRoutingMode.REASONING, AiRoutingMode.CODING).forEach { mode ->
            val (pickedProvider, pickedModel) = providers.getOptimalModelForRoutingMode(mode)
            assertEquals(AiProviderType.NVIDIA_NIM, pickedProvider)
            assertEquals(ExternalAiProviders.NVIDIA_LLAMA_MODEL, pickedModel)
        }

        // Once NIM live discovery returns MUSE & GLM, routing unlocks them dynamically.
        ModelCatalog.registerLiveDiscoveredModels(
            AiProviderType.NVIDIA_NIM,
            listOf(
                AiModelInfo(
                    id = ExternalAiProviders.NVIDIA_MUSE_MODEL,
                    displayName = "Muse Live",
                    provider = AiProviderType.NVIDIA_NIM,
                    description = "Verified live",
                    contextWindow = "128k"
                ),
                AiModelInfo(
                    id = ExternalAiProviders.NVIDIA_GLM_MODEL,
                    displayName = "GLM Live",
                    provider = AiProviderType.NVIDIA_NIM,
                    description = "Verified live",
                    contextWindow = "128k"
                )
            )
        )
        assertEquals(ExternalAiProviders.NVIDIA_MUSE_MODEL, providers.getOptimalModelForRoutingMode(AiRoutingMode.BEST_QUALITY).second)
        assertEquals(ExternalAiProviders.NVIDIA_GLM_MODEL, providers.getOptimalModelForRoutingMode(AiRoutingMode.REASONING).second)
        assertEquals(ExternalAiProviders.NVIDIA_GLM_MODEL, providers.getOptimalModelForRoutingMode(AiRoutingMode.CODING).second)
    }

    @Test
    fun highLoadConcurrentLiveNewsGoldMarketAndGdelt429Resilience(): Unit = runBlocking {
        // Verify time-sensitive & gold/silver queries strictly bypass response cache
        val livePrompts = listOf(
            "what happened 2 min ago in Kolkata?",
            "২ মিনিট আগে কি হলো?",
            "আজকে সোনার দাম কত",
            "gold rate today in India"
        )
        livePrompts.forEach { q ->
            assertTrue("Expected time-sensitive: $q", ProviderPool.isTimeSensitiveQuery(q))
            assertNull("Expected null cache key: $q", ProviderPoolQueryClassifier.computeCacheKey(context, ChatRequest(prompt = q)))
        }

        val server = MockWebServer()
        server.start()
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val p = request.path.orEmpty()
                    return when {
                        p.contains("/gdelt") ->
                            MockResponse().setResponseCode(429).setBody("""{"error":"Rate limit"}""")
                        p.contains("/gn/") ->
                            MockResponse().setResponseCode(200).setBody(
                                """
                                <rss><channel><item>
                                  <title>Breaking Live Telemetry Update - Reuters</title>
                                  <link>https://www.reuters.com/world/live-update</link>
                                  <pubDate>Sat, 05 Dec 2026 19:00:00 GMT</pubDate>
                                  <source>Reuters</source>
                                </item></channel></rss>
                                """.trimIndent()
                            )
                        p.contains("/bing/") ->
                            MockResponse().setResponseCode(200).setBody(
                                """
                                <rss><channel><item>
                                  <title>Global Markets &amp; Gold Rally Alert</title>
                                  <link>https://www.bing.com/news/test</link>
                                  <pubDate>Sat, 05 Dec 2026 19:05:00 GMT</pubDate>
                                  <source>Bloomberg</source>
                                </item></channel></rss>
                                """.trimIndent()
                            )
                        p.contains("/hn/") ->
                            MockResponse().setResponseCode(200).setBody("""{"hits":[]}""")
                        p.contains("/wiki/") ->
                            MockResponse().setResponseCode(200).setBody("""{"news":[]}""")
                        p.contains("/cg/") ->
                            MockResponse().setResponseCode(200).setBody(
                                """{"pax-gold":{"usd":2750.5,"inr":232500.0,"bdt":328500.0,"usd_24h_change":1.15,"last_updated_at":1796490000}}"""
                            )
                        p.contains("/er/") ->
                            MockResponse().setResponseCode(200).setBody(
                                """{"rates":{"INR":84.5,"BDT":119.5,"EUR":0.92,"GBP":0.79},"time_last_update_utc":"Sat, 05 Dec 2026 19:00:00 +0000"}"""
                            )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            val client = OkHttpClient()
            val results = (1..12).map { idx ->
                async(Dispatchers.IO) {
                    val query = if (idx % 2 == 0) "আজকে সোনার দাম ও ডলার রেট কত" else "latest world breaking news 2 min ago #$idx"
                    AutonomousKnowledgeEngine.fetchLiveNewsAndCurrentEvents(
                        query = query,
                        isBengali = idx % 2 == 0,
                        httpClient = client,
                        googleNewsBaseUrlOverride = server.url("/gn/").toString(),
                        bingNewsBaseUrlOverride = server.url("/bing/").toString(),
                        hnBaseUrlOverride = server.url("/hn/").toString(),
                        gdeltBaseUrlOverride = server.url("/gdelt/").toString(),
                        wikimediaBaseUrlOverride = server.url("/wiki/").toString(),
                        coingeckoBaseUrlOverride = server.url("/cg/").toString(),
                        erApiBaseUrlOverride = server.url("/er/").toString(),
                        allowArticleBodyFetch = false
                    )
                }
            }.awaitAll()

            results.forEachIndexed { idx, (summary, citations) ->
                assertTrue("Worker $idx should produce live news/market telemetry", summary.isNotBlank())
                assertTrue("Worker $idx should keep RSS citations even if GDELT returns 429", citations.isNotEmpty())
                if ((idx + 1) % 2 == 0) {
                    assertTrue("Even worker should include Gold 24K Spot telemetry", summary.contains("Gold 24K Spot"))
                    assertTrue("Even worker should compute /10g INR spot", summary.contains("/10g spot"))
                    assertTrue("Even worker should compute /bhori BDT spot", summary.contains("/bhori spot"))
                } else {
                    assertTrue("Odd worker should include Reuters headline", summary.contains("Breaking Live Telemetry Update"))
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun craftStudiosNoUnkeyedPollinationsLeakAndValidObjFallback(): Unit = runBlocking {
        // Without a Pollinations key and consent off/local-only, generateVideoCraft strips remote Pollinations URLs
        AyraPreferences.setExternalAiConsent(context, false)
        val noConsentPayload = AiMediaPromptSynthesizer.buildVideoPayload(
            prompt = "cyberpunk neon rain drive",
            context = context,
            aspectRatio = "16:9"
        )
        assertFalse(noConsentPayload.optString("previewUrl").contains("gen.pollinations.ai"))
        assertEquals(0, noConsentPayload.optJSONArray("keyframes")?.length() ?: 0)

        // Verify Descriptive 3D model prompt falls back cleanly offline and honors preset or AI
        AyraPreferences.setLocalOnlyAiModeEnabled(context, true)
        val craftGen = AiCraftGenerators(
            context = context,
            externalAiProviders = ExternalAiProviders(context),
            higgsfieldEngine = OpenHiggsfieldEngine(context),
            firebaseAiEngine = FirebaseAiEngine(context)
        )
        val res3d = craftGen.generate3dModelCraft("make a futuristic stealth quad rotor sports car", "AI_ASSISTANT")
        assertEquals("3D", res3d.craftType)
        val json3d = JSONObject(res3d.craftPayload!!)
        assertTrue(json3d.optString("objContent").contains("v "))
        assertTrue(json3d.optString("objContent").contains("f "))

        val vidRes = craftGen.generateVideoCraft("sunset drone flight over hills", "AI_ASSISTANT")
        assertEquals("STORYBOARD", vidRes.craftType)
        val vidJson = JSONObject(vidRes.craftPayload!!)
        assertFalse(vidJson.optString("previewUrl").contains("gen.pollinations.ai"))
        assertTrue(vidRes.text.contains("storyboard", ignoreCase = true) || vidRes.text.contains("স্টোরিবোর্ড"))
    }

    @Test
    fun modelTierParityDeadModelsEliminatedAndBackendSlugSynced() {
        // Every AiModelTier matches a ModelTier with identical providerName
        AiModelTier.entries.forEach { legacy ->
            val canonical = ModelTier.fromId(legacy.id)
            assertEquals("Mismatch for tier ${legacy.id}", canonical.providerName, legacy.providerName)
        }

        // Locate repository root reliably whether Gradle CWD is '.' or 'app/'
        fun findRepoFile(relPath: String): File? {
            val direct = File(relPath)
            if (direct.exists()) return direct
            val parent = File("..", relPath)
            if (parent.exists()) return parent
            return null
        }

        val deadFile = findRepoFile("config/dead-models.txt")
        if (deadFile != null) {
            val deadIds = deadFile.readLines()
                .map { it.substringBefore('#').trim() }
                .filter { it.isNotBlank() }
            val activeIds = ModelCatalog.allEntries().map { it.id }.toSet()
            deadIds.forEach { dead ->
                assertFalse("Dead/retired model '$dead' must never appear in ModelCatalog", dead in activeIds)
            }
        }

        val backendSchema = findRepoFile("backend/src/validation/schemas.ts")
        if (backendSchema != null) {
            val schemaText = backendSchema.readText()
            assertTrue("Backend schema must accept nvidia_nim provider ID", schemaText.contains("\"nvidia_nim\""))
        }
    }
}
