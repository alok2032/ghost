package com.ayra.ai.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AutonomousKnowledgeEngine
import com.ayra.ai.app.ai.FirebaseAiEngine
import com.ayra.ai.app.ai.GlobalWebKnowledgeGateway
import com.ayra.ai.app.ai.agents.AgentDomain
import com.ayra.ai.app.ai.agents.AyraAgentOrchestrator
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.ChatTurn
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ModelCatalog
import com.ayra.ai.app.ai.providers.ProviderEnsembleExecutor
import com.ayra.ai.app.ai.providers.ProviderOpenAiTransport
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatDatabase
import com.ayra.ai.app.data.ChatRepository
import com.ayra.ai.app.data.DocumentExporters
import com.ayra.ai.app.security.ConnectionHealthStatus
import com.ayra.ai.app.security.DataErasureManager
import com.ayra.ai.app.security.EncryptedVaultStorage
import com.ayra.ai.app.security.NetworkConnectivityManager
import com.ayra.ai.app.security.NetworkTransportType
import com.ayra.ai.app.security.SecureKeyStore
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Dec2026ProductionAuditRegressionTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        NetworkConnectivityManager.resetForTests()
        AyraPreferences.clearAllPreferences(context)
        SecureKeyStore.clearAllSecrets(context)
        ModelCatalog.clearRuntimeHealth()
        ChatDatabase.closeDatabaseForMaintenance()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        NetworkConnectivityManager.resetForTests()
        ChatDatabase.closeDatabaseForMaintenance()
        ModelCatalog.clearRuntimeHealth()
        AyraPreferences.clearAllPreferences(context)
        SecureKeyStore.clearAllSecrets(context)
    }

    @Test
    fun dec2026ModelCatalogAndFirebaseFallbackChainUseLatestVerifiedIds() {
        assertEquals("gemini-3.8-flash", ModelCatalog.GEMINI_FLASH_MODEL)
        assertEquals("gemini-4-hydrogen", ModelCatalog.GEMINI_HYDROGEN_MODEL)
        assertEquals("gemini-4-argon", ModelCatalog.GEMINI_PRO_MODEL)
        assertEquals("gemini-3.5-flash-lite", ModelCatalog.GEMINI_FAST_LITE_MODEL)
        assertEquals("DeepSeek-V3.2", ModelCatalog.SAMBANOVA_DEEPSEEK_MODEL)
        assertEquals("Meta-Llama-3.3-70B-Instruct", ModelCatalog.SAMBANOVA_LLAMA_MODEL)
        assertEquals("Qwen/Qwen3.8-27B", ModelCatalog.HF_QWEN_MODEL)
        assertEquals("perplexity/sonar", ModelCatalog.PERPLEXITY_REASONING_MODEL)
        assertEquals("gemma4:12b", ModelCatalog.OLLAMA_LLAMA_MODEL)
        assertEquals("openai/gpt-5.4-nano", ModelCatalog.POLLINATIONS_OPENAI_MODEL)
        assertEquals("openai/gpt-6-luna", ModelCatalog.POLLINATIONS_LARGE_MODEL)

        val chain = FirebaseAiEngine(context).modelFallbackChain(ModelCatalog.GEMINI_PRO_MODEL)
        assertEquals(
            listOf(
                ModelCatalog.GEMINI_PRO_MODEL,
                ModelCatalog.GEMINI_HYDROGEN_MODEL,
                ModelCatalog.GEMINI_FLASH_MODEL,
                ModelCatalog.GEMINI_FAST_LITE_MODEL,
                ModelCatalog.GEMINI_GEMMA4_MODEL
            ),
            chain
        )

        assertEquals(
            ModelCatalog.GEMINI_FLASH_MODEL,
            ExternalAiProviders.resolveGeminiModel("gemini-2.5-flash")
        )
        assertEquals(
            ModelCatalog.GEMINI_PRO_MODEL,
            ExternalAiProviders.resolveGeminiModel("gemini-2.5-pro")
        )
    }

    @Test
    fun perplexityCallsAgentEndpointParsesAnnotationsAndStreamsDeltaEvents() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "output": [
                        {
                          "type": "message",
                          "content": [
                            {
                              "type": "output_text",
                              "text": "Quantum error correction reached threshold milestones.",
                              "annotations": [
                                {"type": "url_citation", "title": "Nature Paper", "url": "https://nature.com/articles/qec-2026"}
                              ]
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Hello \"}\n\n" +
                        "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Perplexity Agent\"}\n\n" +
                        "data: {\"type\":\"response.completed\",\"response\":{\"output_text\":\"Hello Perplexity Agent\"}}\n\n" +
                        "data: [DONE]\n\n"
                )
        )

        val overrides = mapOf(AiProviderType.PERPLEXITY to server.url("/").toString())
        val client = OkHttpClient()
        val turns = listOf(
            ChatTurn("system", "Be factual."),
            ChatTurn("user", "Latest QEC breakthrough?")
        )

        val reply = ProviderOpenAiTransport.callOpenAiCompatible(
            client = client,
            context = context,
            provider = AiProviderType.PERPLEXITY,
            baseUrlOverrides = overrides,
            hasCustomClient = true,
            turns = turns,
            model = ModelCatalog.PERPLEXITY_REASONING_MODEL,
            apiKey = "pplx-test-key"
        )
        assertTrue(reply.contains("Quantum error correction reached threshold milestones."))
        assertTrue(reply.contains("https://nature.com/articles/qec-2026"))

        val streamed = StringBuilder()
        flow {
            ProviderOpenAiTransport.streamOpenAiCompatible(
                client = client,
                context = context,
                provider = AiProviderType.PERPLEXITY,
                baseUrlOverrides = overrides,
                hasCustomClient = true,
                turns = turns,
                model = ModelCatalog.PERPLEXITY_REASONING_MODEL,
                apiKey = "pplx-test-key",
                collector = this
            )
        }.collect { streamed.append(it) }
        assertEquals("Hello Perplexity Agent", streamed.toString())

        val req1 = server.takeRequest()
        val req2 = server.takeRequest()
        assertEquals("/v1/agent", req1.path)
        assertEquals("/v1/agent", req2.path)
        val req1Body = JSONObject(req1.body.readUtf8())
        assertEquals(ModelCatalog.PERPLEXITY_REASONING_MODEL, req1Body.getString("model"))
        assertEquals("Latest QEC breakthrough?", req1Body.getString("input"))
        assertEquals("Be factual.", req1Body.getString("instructions"))
        assertTrue(req1Body.has("max_output_tokens"))
        assertFalse(req1Body.has("messages"))
    }

    @Test
    fun openAiUsesMaxCompletionTokensInsteadOfMaxTokens() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"choices":[{"message":{"role":"assistant","content":"Compiled OK"}}]}""")
        )
        val overrides = mapOf(AiProviderType.OPENAI to server.url("/").toString())
        val reply = ProviderOpenAiTransport.callOpenAiCompatible(
            client = OkHttpClient(),
            context = context,
            provider = AiProviderType.OPENAI,
            baseUrlOverrides = overrides,
            hasCustomClient = true,
            turns = listOf(ChatTurn("user", "Say Compiled OK")),
            model = ModelCatalog.OPENAI_DEFAULT_MODEL,
            apiKey = "sk-test-key",
            maxTokens = 2048
        )
        assertEquals("Compiled OK", reply)

        val recorded = server.takeRequest()
        assertEquals("/chat/completions", recorded.path)
        val body = JSONObject(recorded.body.readUtf8())
        assertEquals(2048, body.getInt("max_completion_tokens"))
        assertFalse("OpenAI modern models must not send legacy max_tokens", body.has("max_tokens"))
    }

    @Test
    fun wikiAndDarkWebGatingDoNotHijackCodingOrVpnQueries() {
        assertFalse(
            AyraAgentOrchestrator.needsLiveWikiGrounding(
                "Write a Kotlin coroutine retry helper",
                AgentDomain.CODING_AGENT
            )
        )
        assertFalse(
            AyraAgentOrchestrator.needsLiveWikiGrounding(
                "How do I sort a list in Python?",
                AgentDomain.CODING_AGENT
            )
        )
        assertFalse(
            AyraAgentOrchestrator.needsLiveWikiGrounding(
                "25 * 4 + 10",
                AgentDomain.GENERAL_ASSISTANT
            )
        )
        assertTrue(
            AyraAgentOrchestrator.needsLiveWikiGrounding(
                "আজকের তাজা খবর কি?",
                AgentDomain.RESEARCH_AGENT
            )
        )
        assertTrue(
            AyraAgentOrchestrator.needsLiveWikiGrounding(
                "Latest Kotlin release version changelog",
                AgentDomain.GENERAL_ASSISTANT
            )
        )

        assertFalse(GlobalWebKnowledgeGateway.isDarkWebOrNetworkSecurityQuery("best vpn setup for Android"))
        assertFalse(GlobalWebKnowledgeGateway.isDarkWebOrNetworkSecurityQuery("explain latest cve patch workflow"))
        assertTrue(GlobalWebKnowledgeGateway.isDarkWebOrNetworkSecurityQuery("how does Tor onion routing work?"))
    }

    @Test
    fun connectivityManagerPermitsRequestsUnderVpnUnvalidatedAndBlocksCaptivePortalAndOffline() {
        NetworkConnectivityManager.evaluateCapabilitiesSnapshotForTests(
            isConnected = true,
            hasInternet = true,
            isValidated = false,
            isCaptivePortal = false,
            transport = NetworkTransportType.VPN
        )
        assertEquals(ConnectionHealthStatus.CONNECTED_UNVALIDATED, NetworkConnectivityManager.stateFlow.value.status)
        assertFalse(NetworkConnectivityManager.isValidatedInternetAvailable())
        assertTrue(NetworkConnectivityManager.canAttemptNetworkRequests())

        NetworkConnectivityManager.evaluateCapabilitiesSnapshotForTests(
            isConnected = true,
            hasInternet = true,
            isValidated = false,
            isCaptivePortal = true,
            transport = NetworkTransportType.WIFI
        )
        assertEquals(ConnectionHealthStatus.CAPTIVE_PORTAL, NetworkConnectivityManager.stateFlow.value.status)
        assertFalse(NetworkConnectivityManager.canAttemptNetworkRequests())

        NetworkConnectivityManager.evaluateCapabilitiesSnapshotForTests(
            isConnected = false,
            hasInternet = false,
            isValidated = false,
            isCaptivePortal = false,
            transport = NetworkTransportType.NONE
        )
        assertEquals(ConnectionHealthStatus.OFFLINE, NetworkConnectivityManager.stateFlow.value.status)
        assertFalse(NetworkConnectivityManager.canAttemptNetworkRequests())
    }

    @Test
    fun dataErasureWipesGeneratedVideosAndExportsAndPdfNormalizesWinAnsi() = runBlocking {
        val pdfFile = DocumentExporters.createRealPdf(
            context = context,
            title = "Ayra — Report • 2026",
            content = "Smart quotes: “Hello” ‘World’… Bullet: • Done — OK।"
        )
        assertNotNull("Expected encrypted PDF output", pdfFile)
        assertTrue(pdfFile!!.exists())
        val decryptedPdf = EncryptedVaultStorage.decryptVaultFileBytes(context, pdfFile)
        assertTrue(String(decryptedPdf, 0, minOf(8, decryptedPdf.size)).startsWith("%PDF-"))

        val genVideosDir = File(context.filesDir, "generated_videos").apply { mkdirs() }
        val filesExportsDir = File(context.filesDir, "exports").apply { mkdirs() }
        val cacheExportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val sampleVideo = File(genVideosDir, "clip.mp4").apply { writeText("video-bytes") }
        val sampleExport1 = File(filesExportsDir, "out.txt").apply { writeText("export-1") }
        val sampleExport2 = File(cacheExportsDir, "share.pdf").apply { writeText("export-2") }

        val report = DataErasureManager.performCompleteCryptographicErasure(context, includeCloudPurge = false)
        assertTrue(report.destroyedKeystoreKeys)
        assertFalse(sampleVideo.exists())
        assertFalse(sampleExport1.exists())
        assertFalse(sampleExport2.exists())
        assertFalse(genVideosDir.exists())
        assertFalse(filesExportsDir.exists())
        assertFalse(cacheExportsDir.exists())
    }

    @Test
    fun chatRepositoryPersistsProjectIdAndAssistantIdOnSessionCreation() = runBlocking {
        val db = ChatDatabase.getDatabase(context)
        val repo = ChatRepository(context, db.chatDao(), db.chatSessionDao())
        val created = repo.createNewSession(
            title = "Project Alpha Thread",
            projectId = 42L,
            assistantId = 7L
        )
        val fetched = db.chatSessionDao().getSessionById(created.id)
        assertNotNull(fetched)
        assertEquals(42L, fetched?.projectId)
        assertEquals(7L, fetched?.assistantId)
    }

    @Test
    fun hydrogenIsDefaultPrimaryWithSparkFallbackAndImageConfigRetryDetector() {
        val fb = FirebaseAiEngine(context)
        assertEquals(ModelCatalog.GEMINI_HYDROGEN_MODEL, fb.selectModelForTask("auto", "Explain black holes"))
        assertEquals(ModelCatalog.GEMINI_PRO_MODEL, fb.selectModelForTask("gemini_pro", "Prove Fermat theorem"))
        assertEquals(ModelCatalog.GEMINI_FAST_LITE_MODEL, fb.selectModelForTask("fast", "hi"))

        val hydrogenChain = fb.modelFallbackChain(ModelCatalog.GEMINI_HYDROGEN_MODEL)
        assertEquals(
            listOf(
                ModelCatalog.GEMINI_HYDROGEN_MODEL,
                ModelCatalog.GEMINI_FLASH_MODEL,
                ModelCatalog.GEMINI_FAST_LITE_MODEL,
                ModelCatalog.GEMINI_GEMMA4_MODEL
            ),
            hydrogenChain
        )
        assertFalse(
            "Hydrogen quota/billing failure must remain recoverable to Spark Flash",
            FirebaseAiEngine.isFatalNonRecoverableError(
                IllegalStateException("403 billing required"),
                candidateModel = ModelCatalog.GEMINI_HYDROGEN_MODEL
            )
        )

        assertTrue(FirebaseAiEngine.isImageConfigUnsupportedError(IllegalStateException("HTTP 400 INVALID_ARGUMENT: image_config unsupported")))
        assertFalse(FirebaseAiEngine.isImageConfigUnsupportedError(IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED quota exceeded")))
        assertFalse(FirebaseAiEngine.isImageConfigUnsupportedError(IllegalStateException("AppCheck attestation failed")))
    }

    @Test
    fun firebaseEnsembleWorkerDoesNotRequireExternalConsentFlag() {
        assertTrue(ProviderEnsembleExecutor.shouldRunFirebaseEnsembleWorker(isTestHarnessMode = false, isFirebaseAvailable = true))
        assertFalse(ProviderEnsembleExecutor.shouldRunFirebaseEnsembleWorker(isTestHarnessMode = true, isFirebaseAvailable = true))
        assertFalse(ProviderEnsembleExecutor.shouldRunFirebaseEnsembleWorker(isTestHarnessMode = false, isFirebaseAvailable = false))
    }

    @Test
    fun currentOfficeholderQueriesSkipStaleSurfaceWikiUnlessWikiExplicit() = runBlocking {
        val wikiHits = AtomicInteger(0)
        val ddgHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/wiki/w/api.php") -> {
                        wikiHits.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody(
                            """{"query":{"pages":{"1":{"title":"Quantum Computing","extract":"Quantum computing uses quantum-mechanical phenomena to perform computation."}}}}"""
                        )
                    }
                    path.startsWith("/wiki/api/rest_v1/page/summary/") -> {
                        wikiHits.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody(
                            """{"title":"Quantum Computing","extract":"Quantum computing uses quantum-mechanical phenomena to perform computation."}"""
                        )
                    }
                    path.startsWith("/ddg/") -> {
                        ddgHits.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody(
                            """{"AbstractText":"Instant summary","AbstractURL":"https://duckduckgo.com"}"""
                        )
                    }
                    path.startsWith("/wikidata/") -> {
                        MockResponse().setResponseCode(200).setBody("""{"search":[]}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val structuredOfficeholder = AutonomousKnowledgeEngine.queryMultiLayerWikiStructured(
            prompt = "Who is the chief minister of West Bengal at present?",
            isBengali = false,
            forceAllLayers = false,
            httpClient = OkHttpClient(),
            wikipediaBaseUrl = server.url("/wiki/").toString(),
            ddgBaseUrl = server.url("/ddg/").toString(),
            wikidataBaseUrl = server.url("/wikidata/").toString()
        )
        assertTrue(
            "Officeholder query without explicit 'wiki' must skip stale Wikipedia surface extract",
            structuredOfficeholder.surfaceWiki.isBlank() && structuredOfficeholder.ddgInstant.isBlank()
        )
        assertEquals("Officeholder query should make zero Wikipedia hits", 0, wikiHits.get())
        assertEquals("Officeholder query should make zero DDG hits", 0, ddgHits.get())

        val explicitWiki = AutonomousKnowledgeEngine.queryMultiLayerWikiStructured(
            prompt = "wiki on Quantum Computing",
            isBengali = false,
            forceAllLayers = false,
            httpClient = OkHttpClient(),
            wikipediaBaseUrl = server.url("/wiki/").toString(),
            ddgBaseUrl = server.url("/ddg/").toString(),
            wikidataBaseUrl = server.url("/wikidata/").toString()
        )
        assertTrue(
            "Explicit wiki query must populate Surface Wiki",
            explicitWiki.surfaceWiki.contains("quantum-mechanical phenomena")
        )
        assertTrue("Explicit wiki query should hit Wikipedia endpoint", wikiHits.get() >= 1)
    }
}
