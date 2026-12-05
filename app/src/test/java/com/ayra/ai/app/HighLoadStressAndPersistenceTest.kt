package com.ayra.ai.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AutonomousKnowledgeEngine
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.ChatRequest
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ProviderPool
import com.ayra.ai.app.ai.providers.ProviderPoolMode
import com.ayra.ai.app.ai.providers.ProviderPoolQueryClassifier
import com.ayra.ai.app.automation.DeviceAutomationController
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatDatabase
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.data.ChatRepository
import com.ayra.ai.app.data.DocumentParsers
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.security.EncryptedVaultStorage
import com.ayra.ai.app.security.VaultDatabaseKeyManager
import com.ayra.ai.app.ui.components.RichMarkdownView
import com.ayra.ai.app.ui.components.chat.GlassHeaderBar
import com.ayra.ai.app.ui.screens.WorkspaceAndBackupPanel
import com.ayra.ai.app.ui.theme.AyraTheme
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HighLoadStressAndPersistenceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId("1:123456789012:android:stresstest001")
                    .setApiKey("AIzaSyStressTestPlaceholderKey000000")
                    .setProjectId("demo-no-project")
                    .build()
            )
        }
        ChatDatabase.closeDatabaseForMaintenance()
        VaultDatabaseKeyManager.destroyDatabaseKeyMetadata(context)
        context.deleteDatabase("ayra_chat_database")
        AyraPreferences.clearAllPreferences(context)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        ChatDatabase.closeDatabaseForMaintenance()
        VaultDatabaseKeyManager.destroyDatabaseKeyMetadata(context)
        context.deleteDatabase("ayra_chat_database")
        AyraPreferences.clearAllPreferences(context)
    }

    @Test
    fun concurrentChatRepositoryStressMaintainsExactSessionCounts() = runBlocking {
        val db = ChatDatabase.getDatabase(context)
        val repo = ChatRepository(context, db.chatDao(), db.chatSessionDao())
        val s1 = repo.ensureActiveSession()
        val s2 = repo.createNewSession("Stress Session 2")

        val insertedIds1 = (1..25).map { idx ->
            async(Dispatchers.IO) {
                repo.appendMessage(
                    s1.id,
                    ChatMessage(
                        role = if (idx % 2 == 1) "user" else "assistant",
                        content = "Stress turn #$idx for session 1",
                        timestamp = 1_000L + idx
                    )
                )
            }
        }.awaitAll()

        (1..25).map { idx ->
            async(Dispatchers.IO) {
                repo.appendMessage(
                    s2.id,
                    ChatMessage(
                        role = if (idx % 2 == 1) "user" else "assistant",
                        content = "Stress turn #$idx for session 2",
                        timestamp = 2_000L + idx
                    )
                )
            }
        }.awaitAll()

        // Concurrently delete 5 messages from session 1
        insertedIds1.take(5).map { msgId ->
            async(Dispatchers.IO) {
                repo.deleteMessage(s1.id, msgId)
            }
        }.awaitAll()

        val msgs1 = repo.observeMessages(s1.id).first()
        val msgs2 = repo.observeMessages(s2.id).first()
        val meta1 = db.chatSessionDao().getSessionById(s1.id)
        val meta2 = db.chatSessionDao().getSessionById(s2.id)

        assertEquals(20, msgs1.size)
        assertEquals(25, msgs2.size)
        assertEquals(20, meta1?.messageCount)
        assertEquals(25, meta2?.messageCount)
        assertTrue(meta1?.lastMessagePreview?.isNotBlank() == true)
        assertTrue(meta2?.lastMessagePreview?.isNotBlank() == true)
    }

    @Test
    fun concurrentEncryptedVaultReadWriteAndListingUnderHighLoad() = runBlocking {
        val payloads = (1..45).map { idx ->
            val bytes = ("VaultStressPayload-$idx-" + "X".repeat(256)).toByteArray(Charsets.UTF_8)
            idx to bytes
        }

        val vaultFiles = payloads.map { (idx, bytes) ->
            async(Dispatchers.IO) {
                val f = EncryptedVaultStorage.storeEncryptedBytes(
                    context = context,
                    folder = "saved_attachments",
                    originalName = "stress_doc_$idx.txt",
                    mimeType = "text/plain",
                    plaintextBytes = bytes
                )
                f to bytes
            }
        }.awaitAll()

        val allArtifacts = StorageHelper.listWorkspaceArtifacts(context)
        assertTrue(
            "Expected all 45 vault items listed without truncation, got ${allArtifacts.size}",
            allArtifacts.count { it.isEncrypted } >= 45
        )

        vaultFiles.forEach { (file, expectedBytes) ->
            val decrypted = EncryptedVaultStorage.decryptVaultFileBytes(context, file)
            assertArrayEquals(expectedBytes, decrypted)
            val resolved = StorageHelper.resolveCoilImageModel(context, Uri.fromFile(file).toString())
            assertTrue(resolved is ByteArray)
            assertTrue(StorageHelper.deleteWorkspaceArtifact(file))
        }
    }

    @Test
    fun attachmentVisionDownscalesLargePhotosAndPdfHandlesEscapesAndUtf16() {
        val hugeBitmap = Bitmap.createBitmap(2400, 1800, Bitmap.Config.ARGB_8888)
        hugeBitmap.eraseColor(android.graphics.Color.CYAN)
        val pngOut = ByteArrayOutputStream()
        hugeBitmap.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
        hugeBitmap.recycle()

        val vaultPhoto = EncryptedVaultStorage.storeEncryptedBytes(
            context = context,
            folder = "saved_attachments",
            originalName = "huge_camera_test.png",
            mimeType = "image/png",
            plaintextBytes = pngOut.toByteArray()
        )

        val encoded = com.ayra.ai.app.ui.components.chat.ChatScreenMediaHelper.loadAttachmentBase64(
            context = context,
            attachedUriStr = Uri.fromFile(vaultPhoto).toString(),
            docBase64Image = null
        )
        assertNotNull(encoded)
        val decodedBytes = Base64.decode(encoded!!, Base64.NO_WRAP)
        val decodedBitmap = BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
        assertNotNull(decodedBitmap)
        assertTrue("Scaled width must be <= 1600, got ${decodedBitmap.width}", decodedBitmap.width <= 1600)
        assertTrue("Scaled height must be <= 1600, got ${decodedBitmap.height}", decodedBitmap.height <= 1600)
        decodedBitmap.recycle()

        val syntheticPdf = "%PDF-1.4\nBT /F1 12 Tf (Summary \\(2026\\) Report) Tj <FEFF0041007900720061> Tj [(Part ) (One) <FEFF0032>] TJ ET"
            .toByteArray(Charsets.ISO_8859_1)
        val extracted = DocumentParsers.extractPdfTextTokensFromBytes(syntheticPdf)
        assertTrue("Expected unescaped parentheses in PDF output: $extracted", extracted.contains("Summary (2026) Report"))
        assertTrue("Expected UTF-16BE hex string decoded: $extracted", extracted.contains("Ayra"))
        assertTrue("Expected TJ array text: $extracted", extracted.contains("Part One 2"))
    }

    @Test
    fun gpsLocationHandlesDisabledAndEnabledStatesCleanly() = runBlocking {
        val controller = DeviceAutomationController(context)
        Shadows.shadowOf(context as Application).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadowLm = Shadows.shadowOf(lm)
        shadowLm.setLocationEnabled(false)

        val disabledRes = controller.fetchCurrentLocationResult(timeoutMs = 500L)
        assertFalse(disabledRes.executed)
        assertEquals("LOCATION_ERROR", disabledRes.actionType)
        assertTrue(disabledRes.feedbackMessage.contains("OFF", ignoreCase = true))

        shadowLm.setLocationEnabled(true)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val mockLoc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 22.572646
            longitude = 88.363895
            accuracy = 12f
            time = System.currentTimeMillis()
        }
        shadowLm.setLastKnownLocation(LocationManager.GPS_PROVIDER, mockLoc)

        val enabledRes = controller.fetchCurrentLocationResult(timeoutMs = 500L)
        assertTrue(enabledRes.executed)
        assertEquals("LOCATION", enabledRes.actionType)
        assertTrue(enabledRes.feedbackMessage.contains("22.572646"))
        assertTrue(enabledRes.feedbackMessage.contains("88.363895"))
        assertTrue(enabledRes.feedbackMessage.contains("maps.google.com"))
    }

    @Test
    fun banglishLiveGroundingAndProviderPoolStress25ConcurrentCalls() = runBlocking {
        assertTrue(ProviderPool.isTimeSensitiveQuery("west bengal bortoman cm ke"))
        assertNull(ProviderPoolQueryClassifier.computeCacheKey(context, ChatRequest(prompt = "west bengal bortoman cm ke")))

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("action=query") -> MockResponse().setResponseCode(200).setBody(
                        """{"query":{"pages":{"1":{"title":"West Bengal","extract":"Live Wiki Grounding verification summary succeeded cleanly."}}}}"""
                    )
                    path.contains("ddg") -> MockResponse().setResponseCode(200).setBody(
                        """{"AbstractText":"DDG instant summary"}"""
                    )
                    path.startsWith("/groq/") -> {
                        val body = JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put(
                                    "message",
                                    JSONObject().put("role", "assistant").put("content", "Current verified answer.")
                                )
                            )
                        ).toString()
                        MockResponse().setResponseCode(200).setBody(body)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val http = OkHttpClient()
        val ext = ExternalAiProviders(
            context = context,
            baseUrlOverrides = mapOf(AiProviderType.GROQ to server.url("/groq/").toString()),
            customHttpClient = http,
            channelKeyOverrides = mapOf(AiProviderType.GROQ.id to "stress-groq-key")
        )
        val pool = ProviderPool(context = context, externalProviders = ext)

        val wikiResults = (1..15).map { idx ->
            async(Dispatchers.IO) {
                AutonomousKnowledgeEngine.queryMultiLayerWiki(
                    prompt = "west bengal topic $idx",
                    isBengali = false,
                    httpClient = http,
                    wikipediaBaseUrl = server.url("/").toString(),
                    ddgBaseUrl = server.url("/ddg/").toString()
                )
            }
        }.awaitAll()
        assertTrue(wikiResults.all { it.contains("Live Wiki Grounding verification summary") })

        val aiResults = (1..25).map { idx ->
            async(Dispatchers.IO) {
                pool.executeSync(
                    ChatRequest(
                        prompt = "Explain stress turn $idx",
                        mode = ProviderPoolMode.FAST,
                        preferredProvider = AiProviderType.GROQ
                    )
                )
            }
        }.awaitAll()
        assertEquals(25, aiResults.size)
        assertTrue(aiResults.all { it.text.contains("Current verified answer.") })
    }

    @Test
    fun headerBadgeMarkdownUnbalancedTokensAndWorkspaceFiltersUiRenderCleanly() {
        composeRule.setContent {
            AyraTheme {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 420.dp))) {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier.verticalScroll(rememberScrollState())
                    ) {
                        GlassHeaderBar(
                            isListening = false,
                            isSpeaking = true,
                            currentPersona = "AI_ASSISTANT",
                            onOpenDrawer = {},
                            onLogoClick = {},
                            onSessionsClick = {},
                            onNewSessionClick = {},
                            onClearChat = {},
                            onStopVoice = {}
                        )
                        RichMarkdownView(
                            content = "### Key Details:\n***In Office Since:** May 20, 2011\n***Party:** AITC",
                            onCopyCode = {}
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ayra_logo_button").assertIsDisplayed()
        composeRule.onNodeWithTag("header_brand_title", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("header_status_subtitle", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("header_mute_voice_button").assertIsDisplayed()
        composeRule.onNodeWithText("Key Details:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("In Office Since: May 20, 2011", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("chat_header_more_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_chat_session_button").assertIsDisplayed()
    }

    @Test
    fun workspaceFiltersAndVaultStorageChipsSwitchCleanly() {
        composeRule.setContent {
            AyraTheme {
                WorkspaceAndBackupPanel(context = context)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("workspace_filter_all").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("workspace_filter_vault").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("workspace_filter_images").performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("workspace_filter_docs_pdf").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun concurrentOpenGenAiStereoSynthAndLiveNewsRankingStressTest() = runBlocking {
        val pngBytes = ByteArrayOutputStream().use { baos ->
            val bmp = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.MAGENTA)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bmp.recycle()
            baos.toByteArray()
        }
        val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/" + com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_IMAGE_MODEL) ->
                        MockResponse().setResponseCode(200).setBody(
                            JSONObject()
                                .put("status", "completed")
                                .put("b64_json", b64)
                                .toString()
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val http = OkHttpClient()
        val baseUrl = server.url("/api/v1").toString()
        val channelLive = com.ayra.ai.app.ai.providers.AiModelChannel(
            id = "stress_live",
            provider = AiProviderType.GEMINI,
            modelId = com.ayra.ai.app.ai.providers.ModelCatalog.GEMINI_FLASH_MODEL,
            displayName = "Gemini Stress",
            specialties = setOf("research")
        ) { "" }
        val channelCutoff = com.ayra.ai.app.ai.providers.AiModelChannel(
            id = "stress_cutoff",
            provider = AiProviderType.GROQ,
            modelId = com.ayra.ai.app.ai.providers.ModelCatalog.GROQ_QWEN_MODEL,
            displayName = "Groq Stress",
            specialties = setOf("research")
        ) { "" }

        val outcomes = (1..12).map { idx ->
            async(Dispatchers.Default) {
                val genRes = com.ayra.ai.app.ai.studios.OpenGenerativeAiClient.generateOrEditImage(
                    context = context,
                    prompt = "cyberpunk skyline #$idx",
                    aspectRatio = "16:9",
                    apiKeyOverride = "stress-muapi-key",
                    baseUrlOverride = baseUrl,
                    httpClientOverride = http,
                    urlValidator = { com.ayra.ai.app.security.UrlValidationResult(true) }
                )
                assertTrue(genRes is com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess)
                (genRes as com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess).file.delete()

                val wav = com.ayra.ai.app.audio.AyraAudioSynthesizer.exportSynthToWav(
                    context = context,
                    title = "StressTrack_$idx",
                    chordsText = "Am - F - C - G",
                    bpm = 115
                )
                assertTrue(wav.exists() && wav.length() > 100_000L)
                wav.delete()

                val newsQ = AutonomousKnowledgeEngine.extractNewsSearchQuery(
                    "ajke kolkata ar bharat er khobor #$idx",
                    isBengali = false
                )
                assertTrue(newsQ.contains("Kolkata") && newsQ.contains("India"))

                val best = com.ayra.ai.app.ai.providers.BestAnswerSelector.selectBestDraft(
                    prompt = "latest India tech news today",
                    domain = com.ayra.ai.app.ai.agents.AgentDomain.RESEARCH_AGENT,
                    drafts = listOf(
                        channelCutoff to "As of my knowledge cutoff I cannot browse real-time updates.",
                        channelLive to "Dec 2026 live update: India tech investments expanded."
                    ),
                    wikiContext = "2026 tech news"
                )
                best.channel.id == "stress_live"
            }
        }.awaitAll()

        assertEquals(12, outcomes.size)
        assertTrue("All 12 concurrent stress jobs must pass", outcomes.all { it })
    }
}
