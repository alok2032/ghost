package com.ayra.ai.app

import android.content.Context
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AutonomousKnowledgeEngine
import com.ayra.ai.app.ai.providers.AiProviderType
import com.ayra.ai.app.ai.providers.AyraStreamEvent
import com.ayra.ai.app.ai.providers.ChatRequest
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.providers.ProviderCircuitBreaker
import com.ayra.ai.app.ai.providers.ProviderPool
import com.ayra.ai.app.ai.providers.ProviderPoolMode
import com.ayra.ai.app.ai.providers.ProviderPoolQueryClassifier
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.security.SecureKeyStore
import com.ayra.ai.app.ui.components.chat.EmptyCosmicState
import com.ayra.ai.app.ui.components.chat.GlassHeaderBar
import com.ayra.ai.app.ui.components.chat.MarkdownCodeContentView
import com.ayra.ai.app.ui.theme.AyraTheme
import java.util.concurrent.atomic.AtomicInteger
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveNewsAndZeroConfigRoutingTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        if (com.google.firebase.FirebaseApp.getApps(context).isEmpty()) {
            com.google.firebase.FirebaseApp.initializeApp(
                context,
                com.google.firebase.FirebaseOptions.Builder()
                    .setApplicationId("1:123456789012:android:routingtest001")
                    .setApiKey("AIzaSyRoutingTestPlaceholderKey000000")
                    .setProjectId("demo-no-project")
                    .build()
            )
        }
        SecureKeyStore.clearAllSecrets(context)
        AyraPreferences.clearAllPreferences(context)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        SecureKeyStore.clearAllSecrets(context)
        AyraPreferences.clearAllPreferences(context)
    }

    @Test
    fun googleNewsRssAndHackerNewsAlgoliaParseCitationsAndStripSpoofChars() {
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>Google News</title>
                <item>
                  <title>Global AI\u200B Breakthrough \u202E2026 &amp; Open Weights</title>
                  <link>https://example.org/news/ai-breakthrough</link>
                  <pubDate>Thu, 03 Dec 2026 08:00:00 GMT</pubDate>
                </item>
              </channel>
            </rss>
        """.trimIndent().replace("\\u200B", "\u200B").replace("\\u202E", "\u202E")

        val hnJson = JSONObject().put(
            "hits",
            JSONArray().put(
                JSONObject()
                    .put("title", "Kotlin 2.3\u200C Compiler Speedup")
                    .put("url", "https://kotlinlang.org/docs/whatsnew.html")
            )
        ).toString()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/gn/rss/search") ->
                        MockResponse().setResponseCode(200).setBody(rssXml)
                    path.startsWith("/hn/api/v1/search_by_date") ->
                        MockResponse().setResponseCode(200).setBody(hnJson)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val http = OkHttpClient()
        val (gnText, gnCits) = AutonomousKnowledgeEngine.fetchGoogleNewsRss(
            query = "AI Breakthrough",
            isBengali = false,
            httpClient = http,
            baseUrlOverride = server.url("/gn/").toString()
        )
        assertTrue(gnText.contains("Global AI Breakthrough 2026 & Open Weights"))
        assertFalse("Zero-width char must be stripped", gnText.contains("\u200B"))
        assertFalse("Bidi override char must be stripped", gnText.contains("\u202E"))
        assertEquals(1, gnCits.size)
        assertEquals("https://example.org/news/ai-breakthrough", gnCits.first().url)

        val (hnText, hnCits) = AutonomousKnowledgeEngine.fetchHackerNewsAlgolia(
            query = "Kotlin",
            httpClient = http,
            baseUrlOverride = server.url("/hn/").toString()
        )
        assertTrue(hnText.contains("Kotlin 2.3 Compiler Speedup"))
        assertFalse("Zero-width joiner must be stripped", hnText.contains("\u200C"))
        assertEquals(1, hnCits.size)
        assertEquals("https://kotlinlang.org/docs/whatsnew.html", hnCits.first().url)
    }

    @Test
    fun timeSensitiveQueryClassifierCovers2027BreakingScoreAndBengaliAndSkipsCache() {
        val prompts = listOf(
            "What happened in 2027 tech summits?",
            "Breaking news about orbital launch",
            "Live cricket match score today",
            "সর্বশেষ বিশ্ব সংবাদ দাও",
            "আজকের বাংলাদেশ ক্রিকেট সংবাদ"
        )
        prompts.forEach { prompt ->
            assertTrue("Expected time-sensitive detection for: $prompt", ProviderPool.isTimeSensitiveQuery(prompt))
            val cacheKey = ProviderPoolQueryClassifier.computeCacheKey(
                context = context,
                request = ChatRequest(prompt = prompt)
            )
            assertNull("Time-sensitive query must bypass response cache: $prompt", cacheKey)
        }
    }

    @Test
    fun circuitBreakerTripProviderOpenIsolatesPollinationsAndAllSiblingChannels() {
        val breaker = ProviderCircuitBreaker()
        assertTrue(breaker.canExecute(AiProviderType.POLLINATIONS_FREE))
        assertTrue(breaker.canExecuteChannel("pollinations_free_openai"))
        assertTrue(breaker.canExecuteChannel("pollinations_free_deepseek"))

        breaker.tripProviderOpen(AiProviderType.POLLINATIONS_FREE)

        assertEquals(ProviderCircuitBreaker.State.OPEN, breaker.getState(AiProviderType.POLLINATIONS_FREE))
        assertFalse(breaker.canExecute(AiProviderType.POLLINATIONS_FREE))
        assertFalse(breaker.canExecuteChannel("pollinations_free_openai"))
        assertFalse(breaker.canExecuteChannel("pollinations_free_openai_large"))
        assertFalse(breaker.canExecuteChannel("pollinations_free_qwen_coder"))
        assertFalse(breaker.canExecuteChannel("pollinations_free_deepseek"))
    }

    @Test
    fun providerPoolTripsAllPollinationsSiblingsAfterFirst401AndFallsBackCleanly() = runBlocking {
        val pollHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/poll/") -> {
                        pollHits.incrementAndGet()
                        MockResponse().setResponseCode(401).setBody("""{"error":"Unauthorized: key required"}""")
                    }
                    path.startsWith("/groq/") -> {
                        val body = JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put(
                                    "message",
                                    JSONObject().put("role", "assistant").put("content", "Verified Groq fallback answer.")
                                )
                            )
                        ).toString()
                        MockResponse().setResponseCode(200).setBody(body)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val ext = ExternalAiProviders(
            context = context,
            baseUrlOverrides = mapOf(
                AiProviderType.POLLINATIONS_FREE to server.url("/poll/").toString(),
                AiProviderType.GROQ to server.url("/groq/").toString()
            ),
            customHttpClient = OkHttpClient(),
            channelKeyOverrides = mapOf(
                "pollinations_free_openai" to "free",
                "pollinations_free_openai_large" to "free",
                "pollinations_free_qwen_coder" to "free",
                "pollinations_free_deepseek" to "free",
                AiProviderType.GROQ.id to "test-groq-key"
            )
        )

        val activeIds = ext.getActiveChannels().map { it.id }.toSet()
        assertTrue(activeIds.contains("pollinations_free_openai"))
        assertTrue(activeIds.contains("pollinations_free_deepseek"))

        val pool = ProviderPool(
            context = context,
            externalProviders = ext
        )

        var completedText = ""
        pool.streamChat(
            ChatRequest(
                prompt = "Summarize Kotlin coroutines structured concurrency",
                mode = ProviderPoolMode.FAST,
                preferredProvider = AiProviderType.POLLINATIONS_FREE
            )
        ).collect { ev ->
            if (ev is AyraStreamEvent.Complete) {
                completedText = ev.response.text
            }
        }

        assertEquals(1, pollHits.get())
        assertEquals(ProviderCircuitBreaker.State.OPEN, pool.circuitBreaker.getState(AiProviderType.POLLINATIONS_FREE))
        assertEquals("Verified Groq fallback answer.", completedText)
    }

    @Test
    fun emptyCosmicStateHidesClutterStarterTilesAndKeepsOneTapEnable() {
        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
        AyraPreferences.setExternalAiConsent(context, false)
        AyraPreferences.setFreeAiPoolEnabled(context, false)

        composeRule.setContent {
            AyraTheme {
                EmptyCosmicState(
                    currentPersona = "AI_ASSISTANT",
                    onQuickPrompt = {}
                )
            }
        }
        composeRule.waitForIdle()

        assertTrue(
            "Starter clutter tiles must stay hidden from the chat home screen",
            composeRule.onAllNodesWithTag("starter_live_news").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag("starter_multi_wiki").fetchSemanticsNodes().isEmpty()
        )

        composeRule.onNodeWithTag("quick_enable_all_ai_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(AyraPreferences.hasExternalAiConsent(context))
        assertTrue(AyraPreferences.isFreeAiPoolEnabled(context))
    }

    @Test
    fun autoSpeakDefaultsToOffAndTogglesCleanly() {
        assertFalse(
            "Auto-Speak must default to OFF so speaker does not auto-enable on every answer",
            AyraPreferences.isAutoSpeakEnabled(context)
        )
        AyraPreferences.setAutoSpeakEnabled(context, true)
        assertTrue(AyraPreferences.isAutoSpeakEnabled(context))
        AyraPreferences.setAutoSpeakEnabled(context, false)
        assertFalse(AyraPreferences.isAutoSpeakEnabled(context))
    }

    @Test
    fun presentOfficeAndBengaliTemporalQueriesTriggerLiveGroundingAndExpandKeywords() {
        val prompts = listOf(
            "who is the cm of west bengal at present",
            "who is the prime minister of india now",
            "বর্তমান ভারতের মুখ্যমন্ত্রী কে",
            "এখনকার পশ্চিমবঙ্গের মুখ্যমন্ত্রী"
        )
        prompts.forEach { prompt ->
            assertTrue("Expected live grounding detection for: $prompt", ProviderPool.isTimeSensitiveQuery(prompt))
            assertNull(
                "Current office query must bypass stale cache: $prompt",
                ProviderPoolQueryClassifier.computeCacheKey(context, ChatRequest(prompt = prompt))
            )
        }

        val expanded = AutonomousKnowledgeEngine.extractTopicKeyword("who is the cm of west bengal at present")
        assertTrue("Expected 'cm' expansion to chief minister, got: $expanded", expanded.contains("chief", ignoreCase = true))
        assertTrue("Expected west bengal preserved, got: $expanded", expanded.contains("west", ignoreCase = true) && expanded.contains("bengal", ignoreCase = true))
        assertFalse("Temporal filler 'present' should be stripped, got: $expanded", expanded.contains("present", ignoreCase = true))
    }

    @Test
    fun glassHeaderBarNeverCrushesByAlokBadgeAndKeepsActionsClickable() {
        var logoClicks = 0
        var sessionClicks = 0
        var newSessionClicks = 0
        var muteClicks = 0

        composeRule.setContent {
            AyraTheme {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 120.dp))) {
                    GlassHeaderBar(
                        isListening = false,
                        isSpeaking = true,
                        currentPersona = "AI_ASSISTANT",
                        onOpenDrawer = {},
                        onLogoClick = { logoClicks++ },
                        onSessionsClick = { sessionClicks++ },
                        onNewSessionClick = { newSessionClicks++ },
                        onClearChat = {},
                        onStopVoice = { muteClicks++ }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_open_drawer_button").assertIsDisplayed()
        composeRule.onNodeWithTag("ayra_logo_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("header_mute_voice_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("chat_header_more_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_chat_session_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_header_more_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_sessions_button").assertIsDisplayed().performClick()

        assertEquals(1, logoClicks)
        assertEquals(1, muteClicks)
        assertEquals(1, sessionClicks)
        assertEquals(1, newSessionClicks)

        val logoNode = composeRule.onNodeWithTag("ayra_logo_button", useUnmergedTree = true).fetchSemanticsNode()
        val brandNode = composeRule.onNodeWithTag("header_brand_title", useUnmergedTree = true).fetchSemanticsNode()
        val subtitleNode = composeRule.onNodeWithTag("header_status_subtitle", useUnmergedTree = true).fetchSemanticsNode()
        val logoWidthDp = with(composeRule.density) { logoNode.size.width.toDp().value }
        val brandWidthDp = with(composeRule.density) { brandNode.size.width.toDp().value }
        val brandHeightDp = with(composeRule.density) { brandNode.size.height.toDp().value }
        val subtitleWidthDp = with(composeRule.density) { subtitleNode.size.width.toDp().value }
        val subtitleHeightDp = with(composeRule.density) { subtitleNode.size.height.toDp().value }
        assertTrue(
            "Logo container should have generous width on 360dp phone even while speaking (logo=$logoWidthDp dp, brand=${brandWidthDp}x${brandHeightDp}, sub=${subtitleWidthDp}x${subtitleHeightDp})",
            logoWidthDp >= 120f && brandWidthDp >= 8f && brandHeightDp <= 44f && subtitleHeightDp <= 44f
        )

        val badgeNodes = composeRule.onNodeWithTag("header_by_alok_badge", useUnmergedTree = true)
            .let { runCatching { it.fetchSemanticsNode() }.getOrNull() }
        if (badgeNodes != null) {
            val badgeWidthDp = with(composeRule.density) { badgeNodes.size.width.toDp().value }
            val badgeHeightDp = with(composeRule.density) { badgeNodes.size.height.toDp().value }
            assertTrue("By Alok badge width must not crush vertically (width=$badgeWidthDp dp)", badgeWidthDp >= 8f)
            assertTrue("By Alok badge must stay single line (height=$badgeHeightDp dp)", badgeHeightDp <= 44f)
        }
    }

    @Test
    fun markdownCodeContentViewFormatsHeadingsBulletsAndLinksWithoutRawSymbols() {
        val sampleReply = """
            The current Chief Minister of West Bengal is **Mamata Banerjee**.

            ### Key Details:
            ***In Office Since:** May 20, 2011
            ***Political Party:** All India Trinamool Congress (AITC)
            [Open Map](https://maps.google.com/?q=22.5726,88.3639)
        """.trimIndent()

        composeRule.setContent {
            AyraTheme {
                MarkdownCodeContentView(
                    content = sampleReply,
                    onCopyCode = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Key Details:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("In Office Since:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Open Map", substring = true).assertIsDisplayed()
        assertTrue(
            "Raw ### heading marker must not render",
            composeRule.onAllNodesWithText("###", substring = true).fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "Raw *** emphasis marker must not leak",
            composeRule.onAllNodesWithText("***", substring = true).fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun banglishNewsQueryStripsFillerAndFallsBackToTopHeadlinesRss() {
        val extracted = AutonomousKnowledgeEngine.extractNewsSearchQuery(
            prompt = "ajke poschimbongo ar bharat er khobor ki?",
            isBengali = false
        )
        assertTrue("Expected West Bengal in query, got: $extracted", extracted.contains("West Bengal"))
        assertTrue("Expected India in query, got: $extracted", extracted.contains("India"))
        assertFalse("Conversational filler 'ajke' must be stripped", extracted.lowercase().contains("ajke"))
        assertFalse("Conversational filler 'khobor' must be stripped", extracted.lowercase().contains("khobor"))

        val emptySearchRss = """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0"><channel><title>Empty Search</title></channel></rss>"""
        val topHeadlinesRss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>India Top Headlines</title>
                <item>
                  <title>India Semiconductor Mission Expands Fabrication Hubs in 2026</title>
                  <link>https://example.org/news/india-semiconductor-2026</link>
                  <pubDate>Fri, 04 Dec 2026 07:30:00 GMT</pubDate>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        var hitTopHeadlines = false
        var seenLocaleQuery = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/gn/rss/search") ->
                        MockResponse().setResponseCode(200).setBody(emptySearchRss)
                    path.startsWith("/gn/rss?") -> {
                        hitTopHeadlines = true
                        seenLocaleQuery = path
                        MockResponse().setResponseCode(200).setBody(topHeadlinesRss)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val (gnText, gnCits) = AutonomousKnowledgeEngine.fetchGoogleNewsRss(
            query = "ajke bharat er taza khobor ki?",
            isBengali = false,
            httpClient = OkHttpClient(),
            baseUrlOverride = server.url("/gn/").toString()
        )
        assertTrue("Empty search RSS must fall back to /gn/rss top headlines", hitTopHeadlines)
        assertTrue("India Banglish prompt should select IN:en locale, got $seenLocaleQuery", seenLocaleQuery.contains("gl=IN"))
        assertTrue(gnText.contains("India Semiconductor Mission Expands Fabrication Hubs in 2026"))
        assertEquals(1, gnCits.size)
        assertEquals("https://example.org/news/india-semiconductor-2026", gnCits.first().url)
    }

    @Test
    fun bestAnswerSelectorPenalizesCutoffRefusalOverGroundedDraft() {
        val channelA = com.ayra.ai.app.ai.providers.AiModelChannel(
            id = "test_cutoff",
            provider = AiProviderType.GROQ,
            modelId = com.ayra.ai.app.ai.providers.ModelCatalog.GROQ_QWEN_MODEL,
            displayName = "Model A",
            specialties = setOf("general", "research")
        ) { "" }
        val channelB = com.ayra.ai.app.ai.providers.AiModelChannel(
            id = "test_grounded",
            provider = AiProviderType.GEMINI,
            modelId = com.ayra.ai.app.ai.providers.ModelCatalog.GEMINI_FLASH_MODEL,
            displayName = "Model B",
            specialties = setOf("research")
        ) { "" }

        val verboseStaleCutoff = """
            As of my knowledge cutoff in March 2024, I am unable to access real-time news or recent headlines.
            I cannot browse the internet to verify events from 2026, so please check a trusted news website for updates.
            Hopefully this general explanation helps you understand how technology announcements work.
        """.trimIndent()
        val conciseGroundedDraft = """
            **Latest AI News (Dec 2026):**
            - Open-weight multimodal models expanded on-device inference speed ([Source](https://example.org/ai-news)).
        """.trimIndent()
        val wikiContext = "### [LIVE NEWS]\n• **AI Breakthrough Dec 2026** — https://example.org/ai-news"

        val best = com.ayra.ai.app.ai.providers.BestAnswerSelector.selectBestDraft(
            prompt = "latest AI news today",
            domain = com.ayra.ai.app.ai.agents.AgentDomain.RESEARCH_AGENT,
            drafts = listOf(channelA to verboseStaleCutoff, channelB to conciseGroundedDraft),
            wikiContext = wikiContext
        )

        assertEquals("test_grounded", best.channel.id)
        assertTrue("Winner should earn grounded credit: ${best.rationale}", best.rationale.contains("current-year-grounded"))
        val scoredRefusal = com.ayra.ai.app.ai.providers.BestAnswerSelector.scoreCandidateDraft(
            prompt = "latest AI news today",
            domain = com.ayra.ai.app.ai.agents.AgentDomain.RESEARCH_AGENT,
            candidateText = verboseStaleCutoff,
            channel = channelA,
            wikiContext = wikiContext
        )
        assertTrue("Stale cutoff answer must be penalized: ${scoredRefusal.rationale}", scoredRefusal.rationale.contains("stale-cutoff-disclaimer"))
    }

    @Test
    fun ragContextDoesNotSuppressLiveWikiGroundingFlag() = runBlocking {
        val req = ChatRequest(
            prompt = "latest global AI news today",
            ragContext = "Previous chat note about Room FTS",
            documentText = null
        )
        assertNull(
            "Request with ragContext / time-sensitive query must not hit static cache",
            ProviderPoolQueryClassifier.computeCacheKey(context, req)
        )

        val sysPrompt = com.ayra.ai.app.ai.providers.ProviderRoutingSupport.resolveSystemPrompt(
            context = context,
            request = req,
            domain = com.ayra.ai.app.ai.agents.AgentDomain.GENERAL_ASSISTANT,
            wikiContext = "• Breaking Dec 2026 Tech Briefing (https://example.org/news)"
        )
        assertTrue(sysPrompt.contains("[RUNTIME TEMPORAL ANCHOR]"))
        assertTrue(sysPrompt.contains("[LIVE MULTI-LAYER WIKI & TECHNICAL KNOWLEDGE CONTEXT]"))
        assertTrue(sysPrompt.contains("[KNOWLEDGE BASE / VECTOR MEMORY CONTEXT]"))
        assertFalse("Background ragContext should not masquerade as user-attached document", sysPrompt.contains("[ATTACHED DOCUMENT CONTEXT"))
    }

    @Test
    fun gdeltWikimediaAndMalformedRssFallbackParseCleanlyAndRejectStaticWikiMasking(): Unit = runBlocking {
        val gdeltJson = JSONObject().put(
            "articles",
            JSONArray().put(
                JSONObject()
                    .put("title", "Global Renewable Grid\u200B Surge December 2026")
                    .put("url", "https://example.org/gdelt/renewable-2026")
                    .put("domain", "example.org")
                    .put("seendate", "20261204T093000Z")
            )
        ).toString()

        val wmJson = JSONObject().put(
            "news",
            JSONArray().put(
                JSONObject()
                    .put("story", "<p>Global summit adopts new climate accord in December 2026.</p>")
                    .put(
                        "links",
                        JSONArray().put(
                            JSONObject().put(
                                "content_urls",
                                JSONObject().put(
                                    "desktop",
                                    JSONObject().put("page", "https://en.wikipedia.org/wiki/Climate_accord_2026")
                                )
                            )
                        )
                    )
            )
        ).toString()

        val brokenSecondItemRss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <item>
                  <title>Verified First Headline Unbroken</title>
                  <link>https://example.org/news/first-valid</link>
                  <pubDate>Fri, 04 Dec 2026 09:00:00 GMT</pubDate>
                </item>
                <item>
                  <title>Second Headline &invalidEntity; Text</title>
                  <link>https://example.org/news/second-valid</link>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/gdelt/api/v2/doc/doc") ->
                        MockResponse().setResponseCode(200).setBody(gdeltJson)
                    path.startsWith("/wm/feed/v1/wikipedia/en/featured/") ->
                        MockResponse().setResponseCode(200).setBody(wmJson)
                    path.startsWith("/gn/rss/search") ->
                        MockResponse().setResponseCode(200).setBody(brokenSecondItemRss)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val http = OkHttpClient()
        val (gdeltText, gdeltCits) = AutonomousKnowledgeEngine.fetchGdeltLiveNews(
            query = "renewable grid",
            httpClient = http,
            baseUrlOverride = server.url("/gdelt/").toString()
        )
        assertTrue(gdeltText.contains("Global Renewable Grid Surge December 2026"))
        assertFalse(gdeltText.contains("\u200B"))
        assertTrue(gdeltText.contains("2026-12-04"))
        assertEquals(1, gdeltCits.size)

        val (wmText, wmCits) = AutonomousKnowledgeEngine.fetchWikimediaCurrentEvents(
            query = "climate accord",
            httpClient = http,
            baseUrlOverride = server.url("/wm/").toString()
        )
        assertTrue(wmText.contains("Global summit adopts new climate accord in December 2026"))
        assertEquals("https://en.wikipedia.org/wiki/Climate_accord_2026", wmCits.first().url)

        val (gnText, gnCits) = AutonomousKnowledgeEngine.fetchGoogleNewsRss(
            query = "climate report",
            isBengali = false,
            httpClient = http,
            baseUrlOverride = server.url("/gn/").toString()
        )
        assertTrue("Regex fallback should recover items even on invalid XML entity", gnText.contains("Verified First Headline Unbroken"))
        assertEquals(2, gnCits.size)

        // Static Wikipedia alone must NOT be misclassified as live news grounding
        val staticWikiOnly = "### [SURFACE WIKI — WIKIPEDIA]\nHistorical encyclopedia summary."
        assertFalse(com.ayra.ai.app.ai.providers.ProviderRoutingSupport.hasLiveNewsOrWebGrounding(staticWikiOnly))

        val withLiveNews = "### [LIVE NEWS & CURRENT EVENTS — GOOGLE NEWS / GDELT / WIKIMEDIA / HACKERNEWS]\n• Latest Headline"
        assertTrue(com.ayra.ai.app.ai.providers.ProviderRoutingSupport.hasLiveNewsOrWebGrounding(withLiveNews))

        assertTrue(ProviderPool.isTimeSensitiveQuery("latest election report today"))
        assertTrue(ProviderPool.isTimeSensitiveQuery("আজকের রিপোর্ট দাও"))
        assertTrue(ProviderPool.isTimeSensitiveQuery("gold rate today"))
        val bnNormalized = AutonomousKnowledgeEngine.extractNewsSearchQuery("বাংলাদেশের তাজা রিপোর্ট দাও", isBengali = true)
        assertTrue("Expected বাংলাদেশ normalized, got $bnNormalized", bnNormalized.contains("বাংলাদেশ"))
        assertFalse("Filler রিপোর্ট must be stripped", bnNormalized.contains("রিপোর্ট"))
    }
}
