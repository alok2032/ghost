package com.ayra.ai.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AutonomousKnowledgeEngine
import com.ayra.ai.app.ai.AyraIntentClassifier
import com.ayra.ai.app.ai.AyraOrchestrator
import com.ayra.ai.app.ai.AyraToolIntent
import com.ayra.ai.app.ai.providers.AiModelChannel
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.AiRoutingMode
import com.ayra.ai.app.ai.providers.AyraError
import com.ayra.ai.app.ai.providers.AyraStreamEvent
import com.ayra.ai.app.ai.providers.ChatRequest
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ModelCatalog
import com.ayra.ai.app.ai.providers.ProviderPool
import com.ayra.ai.app.ai.providers.ProviderRoutingSupport
import com.ayra.ai.app.audio.AyraAudioSynthesizer
import com.ayra.ai.app.automation.DeviceAutomationController
import com.ayra.ai.app.automation.ProposedAction
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatDatabase
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.data.ChatRepository
import com.ayra.ai.app.data.ChatSession
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.security.NetworkConnectivityManager
import com.ayra.ai.app.security.SecureKeyStore
import com.ayra.ai.app.ui.components.BALANCED_MD_LINK_REGEX
import com.ayra.ai.app.ui.components.MdBlock
import com.ayra.ai.app.ui.components.parseMarkdownBlocks
import com.ayra.ai.app.ui.viewmodel.ChatViewModel
import com.ayra.ai.app.voice.VoiceAssistantManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PermanentAuditFixesVerificationTest {

    private lateinit var context: Context
    private lateinit var db: ChatDatabase
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        NetworkConnectivityManager.resetForTests()
        AyraPreferences.clearAllPreferences(context)
        SecureKeyStore.clearAllSecrets(context)
        ModelCatalog.clearRuntimeHealth()
        ChatDatabase.closeDatabaseForMaintenance()
        db = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.start()
        ProviderPool(context).clearCache()
    }

    @After
    fun tearDown() {
        AyraAudioSynthesizer.stop()
        runCatching { server.shutdown() }
        ProviderPool(context).clearCache()
        NetworkConnectivityManager.resetForTests()
        ModelCatalog.clearRuntimeHealth()
        AyraPreferences.clearAllPreferences(context)
        SecureKeyStore.clearAllSecrets(context)
        db.close()
        ChatDatabase.closeDatabaseForMaintenance()
        Dispatchers.resetMain()
    }

    @Test
    fun privacyLocalRoutingStrictlyExcludesCloudChannelsAndRefusesCloudFallback() = runBlocking {
        val channels = listOf(
            AiModelChannel(
                id = "gem",
                provider = AiProviderType.GEMINI,
                modelId = ModelCatalog.GEMINI_FLASH_MODEL,
                displayName = "Gemini",
                specialties = setOf("general")
            ) { "test-key" },
            AiModelChannel(
                id = "local",
                provider = AiProviderType.LOCAL_OLLAMA,
                modelId = ModelCatalog.OLLAMA_LLAMA_MODEL,
                displayName = "Ollama",
                specialties = setOf("general")
            ) { "" }
        )

        val prioritizedWithLocal = ProviderRoutingSupport.prioritizeChannelsForRoutingMode(
            channels,
            AiRoutingMode.PRIVACY_LOCAL
        )
        assertEquals(1, prioritizedWithLocal.size)
        assertEquals(AiProviderType.LOCAL_OLLAMA, prioritizedWithLocal.first().provider)

        val prioritizedCloudOnly = ProviderRoutingSupport.prioritizeChannelsForRoutingMode(
            channels.filter { it.provider != AiProviderType.LOCAL_OLLAMA },
            AiRoutingMode.PRIVACY_LOCAL
        )
        assertTrue(prioritizedCloudOnly.isEmpty())

        // Without local Ollama endpoint configured, PRIVACY_LOCAL must fail closed with 403 and NEVER call cloud
        AyraPreferences.setCustomEndpointUrl(context, "")
        AyraPreferences.setFreeAiPoolEnabled(context, true)
        val pool = ProviderPool(context)
        val events = pool.streamChat(
            ChatRequest(
                prompt = "Hello strict local",
                routingMode = AiRoutingMode.PRIVACY_LOCAL
            )
        ).toList()

        val err = events.filterIsInstance<AyraStreamEvent.Error>().firstOrNull()?.error
        assertTrue("Expected ProviderDown 403 for PRIVACY_LOCAL without local endpoint, got $events", err is AyraError.ProviderDown)
        val down = err as AyraError.ProviderDown
        assertEquals(AiProviderType.LOCAL_OLLAMA, down.provider)
        assertEquals(403, down.statusCode)
    }

    @Test
    fun banglishIntentClassifierRoutesCreationsAccuratelyWhileKeepingQuestionsInChat() {
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("ekta cat er chobi banao"))
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("ekta cute dog photo generate koro"))
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("make a 3d cat image"))
        assertEquals(AyraToolIntent.VIDEO, AyraIntentClassifier.classifyIntent("ekta sunset er video banao"))
        assertEquals(AyraToolIntent.SONG, AyraIntentClassifier.classifyIntent("ekta romantic gaan banao"))
        assertEquals(AyraToolIntent.MODEL_3D, AyraIntentClassifier.classifyIntent("ekta 3d car model toiri koro"))
        assertEquals(AyraToolIntent.PDF, AyraIntentClassifier.classifyIntent("quantum physics niye ekta pdf banao"))
        // Ordinary Banglish informational questions must remain CHAT
        assertEquals(AyraToolIntent.CHAT, AyraIntentClassifier.classifyIntent("camera kivabe kaj kore?"))
    }

    @Test
    fun weatherFallbackDisclosesDefaultCityAndGdeltMapsBengaliNewsKeywords() {
        val weatherClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()

        // Weather query with no city specified triggers Kolkata (bn) / London (en) disclosure note
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"results":[{"name":"London","country":"United Kingdom","latitude":51.5,"longitude":-0.12,"timezone":"Europe/London"}]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"current":{"temperature_2m":16.5,"apparent_temperature":15.2,"relative_humidity_2m":68,"wind_speed_10m":12.0,"weather_code":2},"daily":{"temperature_2m_max":[18.0],"temperature_2m_min":[11.0],"precipitation_probability_max":[20]}}"""
            )
        )
        val weatherBase = server.url("/").toString()
        val (weatherText, _) = AutonomousKnowledgeEngine.fetchLiveWeatherOpenMeteo(
            query = "weather today",
            isBengali = false,
            httpClient = weatherClient,
            geoBaseUrlOverride = weatherBase,
            forecastBaseUrlOverride = weatherBase
        )
        assertTrue(weatherText.contains("fallback reference weather", ignoreCase = true))

        // Bengali news query translates key terms into ASCII GDELT search query instead of collapsing to "world news"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"articles":[{"title":"Dhaka Tech Summit opens","url":"https://example.com/news/1","domain":"example.com","seendate":"20261206T100000Z"}]}"""
            )
        )
        val (gdeltText, _) = AutonomousKnowledgeEngine.fetchGdeltLiveNews(
            query = "ঢাকা প্রযুক্তি খবর",
            httpClient = weatherClient,
            baseUrlOverride = server.url("/gdelt").toString()
        )
        // Consume first 2 weather requests, then inspect 3rd (GDELT) request
        server.takeRequest()
        server.takeRequest()
        val gdeltReq = server.takeRequest()
        assertTrue(
            "Expected mapped Dhaka/technology terms in GDELT query, got ${gdeltReq.path}",
            gdeltReq.path.orEmpty().contains("Dhaka") && gdeltReq.path.orEmpty().contains("technology")
        )
        assertTrue(gdeltText.contains("Dhaka Tech Summit opens"))
    }

    @Test
    fun audioSynthesizerExportsFull48StepWavAndStopResetsState() {
        val bpm = 120
        val wavFile = AyraAudioSynthesizer.exportSynthToWav(
            context = context,
            title = "Test Track",
            chordsText = "Am - F - C - G",
            bpm = bpm
        )
        assertTrue(wavFile.exists())
        val expectedStepSamples = (44100 * (60.0 / bpm * 0.5)).toInt()
        val expectedDataBytes = expectedStepSamples * 48 * 2 * 2
        assertEquals(44L + expectedDataBytes.toLong(), wavFile.length())

        RandomAccessFile(wavFile, "r").use { raf ->
            val header = ByteArray(4)
            raf.readFully(header)
            assertEquals("RIFF", String(header))
        }

        AyraAudioSynthesizer.stop()
        assertNull(AyraAudioSynthesizer.activeTrackKeyFlow.value)
        assertFalse(AyraAudioSynthesizer.isPlaying())
    }

    @Test
    fun automationControllerGuardsBanglishQuestionsOrdinalsAndInvalidPhoneCalls() {
        val controller = DeviceAutomationController(context)

        // Banglish question about Wi-Fi or torch must return null instead of triggering settings/flashlight
        assertTrue(DeviceAutomationController.isEducationalOrInformationalQuery("wifi ki?"))
        assertTrue(DeviceAutomationController.isEducationalOrInformationalQuery("torch kivabe kaj kore?"))
        assertFalse(DeviceAutomationController.isEducationalOrInformationalQuery("wifi on koro"))
        assertNull(controller.tryExecuteAutomation("wifi ki?"))
        assertNull(controller.proposeAction("wifi ki?"))

        // Ordinal "2nd meeting" must NOT be mistaken for 02:00 alarm when "6:30 pm" is specified
        val (hour, minute) = controller.parseAlarmHourMinute("set alarm after 2nd meeting at 6:30 pm")
        assertEquals(18, hour)
        assertEquals(30, minute)

        // Unresolved non-numeric contact name must refuse launching tel:Name
        val callRes = controller.executeConfirmedAction(
            ProposedAction.DirectCall(displayName = "Mom", phoneNumber = "Mom", spokenMessage = null)
        )
        assertFalse(callRes.executed)
        assertTrue(callRes.feedbackMessage.contains("valid phone number", ignoreCase = true))

        // Unresolvable settings app name must not falsely claim executed=true if ToggleTorch fails in Robolectric
        val torchRes = controller.executeConfirmedAction(ProposedAction.ToggleTorch(enable = true))
        // Either executed truthfully if Robolectric supplies flash camera or false if unavailable — never mismatched
        if (!torchRes.executed) {
            assertTrue(torchRes.feedbackMessage.contains("Could not", ignoreCase = true))
        }
    }

    @Test
    fun voiceAssistantBlankMarkdownTextStripsToEmptyWithoutAcquiringFocus() {
        val voice = VoiceAssistantManager(context) { }
        try {
            assertEquals("", voice.cleanTextForSpeech("***"))
            assertEquals("", voice.cleanTextForSpeech("### [ ]"))
            voice.speak("***")
            assertFalse(voice.isSpeaking.value)
        } finally {
            voice.destroy()
        }
    }

    @Test
    fun workspaceBackupMergeIsIdempotentAcrossRepeatedRestores() = runBlocking {
        val s1 = ChatSession(id = 10L, title = "Alpha Research", createdAt = 1_700_000_000_000L, updatedAt = 1_700_000_001_000L)
        val m1 = ChatMessage(id = 101L, sessionId = 10L, role = "user", content = "Hello Ayra", timestamp = 1_700_000_000_500L)
        val m2 = ChatMessage(id = 102L, sessionId = 10L, role = "assistant", content = "Hello! Ready to help.", timestamp = 1_700_000_001_000L)
        val payload = StorageHelper.WorkspaceBackupPayload(
            sessions = listOf(s1),
            messages = listOf(m1, m2),
            plugins = emptyList()
        )

        val firstRestore = StorageHelper.mergeWorkspaceBackupIntoDatabase(db, payload)
        assertEquals(1, firstRestore.sessionsInserted)
        assertEquals(2, firstRestore.messagesInserted)
        assertEquals(0, firstRestore.messagesSkipped)

        // Restoring the exact same backup again must match existing session and skip duplicate messages
        val secondRestore = StorageHelper.mergeWorkspaceBackupIntoDatabase(db, payload)
        assertEquals(0, secondRestore.sessionsInserted)
        assertEquals(1, secondRestore.sessionsMatched)
        assertEquals(0, secondRestore.messagesInserted)
        assertEquals(2, secondRestore.messagesSkipped)

        val allSessions = db.chatSessionDao().getAllSessionsOnce()
        val allMessages = db.chatDao().getAllMessages().first()
        assertEquals(1, allSessions.count { it.title == "Alpha Research" })
        assertEquals(2, allMessages.count { it.content == "Hello Ayra" || it.content == "Hello! Ready to help." })
    }

    @Test
    fun chatViewModelRegenerateResponseTrimsHistoryCleanlyEvenWithInterveningMessages() = runBlocking {
        AyraPreferences.setLocalOnlyAiModeEnabled(context, true)
        AyraPreferences.setAllowLanEndpointsEnabled(context, true)
        AyraPreferences.setFreeAiPoolEnabled(context, false)
        AyraPreferences.setCustomEndpointUrl(context, server.url("/v1/").toString())

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    JSONObject().put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put(
                                "message",
                                JSONObject().put("content", "Regenerated fresh reply.")
                            )
                        )
                    ).toString()
                )
        )

        val repo = ChatRepository(context, db.chatDao(), db.chatSessionDao())
        val vm = ChatViewModel(repo)
        val collectJob = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined).launch {
            vm.messages.collect { }
        }
        try {
            val sid = vm.ensureSessionReady()
            vm.persistMessage(ChatMessage(sessionId = sid, role = "user", content = "Prior question", timestamp = 1000L))
            vm.persistMessage(ChatMessage(sessionId = sid, role = "assistant", content = "Prior answer", timestamp = 2000L))
            vm.persistMessage(ChatMessage(sessionId = sid, role = "user", content = "Target question", timestamp = 3000L))
            // Intervening diagnostic bubble between target prompt and assistant turn being regenerated
            vm.persistMessage(ChatMessage(sessionId = sid, role = "assistant", content = "⚠️ Old failed attempt", timestamp = 4000L))
            val targetAssistantId = vm.persistMessage(
                ChatMessage(sessionId = sid, role = "assistant", content = "Old assistant reply", timestamp = 5000L)
            )

            // Wait for StateFlow `messages` to reflect the 5 persisted messages
            var currentMsgs = vm.messages.value
            repeat(60) {
                currentMsgs = vm.messages.value
                if (currentMsgs.size == 5) return@repeat
                delay(25)
            }
            assertEquals(5, currentMsgs.size)

            val targetAssistant = currentMsgs.first { it.id == targetAssistantId }
            vm.regenerateResponse(
                assistantMessage = targetAssistant,
                orchestrator = AyraOrchestrator(context),
                context = context
            )

            repeat(120) {
                val latest = repo.getRecentMessages(sid, 20)
                if (!vm.isGenerating.value && latest.any { it.content.contains("Regenerated fresh reply.") }) {
                    return@repeat
                }
                delay(50)
            }

            val req = server.takeRequest(2, TimeUnit.SECONDS)
            assertNotNull("Expected MockWebServer request on regenerate", req)
            val sentBody = req!!.body.readUtf8()
            val occurrences = Regex("\"Target question\"").findAll(sentBody).count()
            assertEquals("Target question should appear exactly once in messages payload (not duplicated from prior history)", 1, occurrences)
            assertFalse("Old assistant reply must be excluded", sentBody.contains("Old assistant reply"))
        } finally {
            collectJob.cancel()
            vm.releaseForTests()
        }
    }

    @Test
    fun markdownParserHandlesQuoteHeadingsAndBalancedParenthesesInLinks() {
        val blocks = parseMarkdownBlocks(
            """
            > ### Quoted Section
            > - Quoted bullet item
            See [Wikipedia AI](https://en.wikipedia.org/wiki/Artificial_intelligence_(disambiguation)) for details.
            """.trimIndent()
        )
        val qHeading = blocks.filterIsInstance<MdBlock.Quote>().firstOrNull { it.headingLevel == 3 }
        assertNotNull(qHeading)
        assertEquals("Quoted Section", qHeading!!.text)

        val qBullet = blocks.filterIsInstance<MdBlock.Quote>().firstOrNull { it.bulletPrefix == "•" }
        assertNotNull(qBullet)
        assertEquals("Quoted bullet item", qBullet!!.text)

        val linkMatch = BALANCED_MD_LINK_REGEX.find("See [Wikipedia AI](https://en.wikipedia.org/wiki/Artificial_intelligence_(disambiguation))")
        assertNotNull(linkMatch)
        assertEquals("https://en.wikipedia.org/wiki/Artificial_intelligence_(disambiguation)", linkMatch!!.groupValues[2])
    }
}
