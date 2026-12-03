package com.ayra.ai.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AiModelTier
import com.ayra.ai.app.ai.UnifiedAiEngine
import com.ayra.ai.app.ai.mcp.McpClientManager
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.security.CyberTerminalEngine
import com.ayra.ai.app.security.SecureKeyStore
import com.ayra.ai.app.voice.ElevenLabsVoiceEngine
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityAndConnectivityAuditRegressionTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SecureKeyStore.clearAllSecrets(context)
        AyraPreferences.clearAllPreferences(context)
        CyberTerminalEngine.resetRateLimiterForTesting()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        CyberTerminalEngine.resetRateLimiterForTesting()
        SecureKeyStore.clearAllSecrets(context)
        AyraPreferences.clearAllPreferences(context)
        server.shutdown()
    }

    @Test
    fun cyberTerminalBlocksPrivateAndMetadataPingAndTracerouteWhileAllowingLoopback() {
        val blockedTargets = listOf(
            "ping 169.254.169.254",
            "ping 192.168.1.1",
            "ping 10.0.0.1",
            "ping 172.16.5.4",
            "ping metadata.google.internal",
            "traceroute 169.254.169.254",
            "traceroute 10.0.0.1"
        )
        blockedTargets.forEach { cmd ->
            val out = CyberTerminalEngine.executeCommand(
                rawInput = cmd,
                context = context,
                userAuthorizedTarget = true,
                enforceRateLimit = false
            )
            assertTrue("Expected SSRF block error for '$cmd', got: ${out.output}", out.isError)
            assertTrue(
                "Expected SSRF defense explanation for '$cmd', got: ${out.output}",
                out.output.contains("SSRF defense", ignoreCase = true)
            )
        }

        val loopbackPing = CyberTerminalEngine.executeCommand(
            rawInput = "ping localhost",
            context = context,
            userAuthorizedTarget = true,
            enforceRateLimit = false
        )
        assertFalse(
            "Loopback ping must not be rejected by SSRF internal block: ${loopbackPing.output}",
            loopbackPing.output.contains("SSRF defense", ignoreCase = true)
        )

        val helpOut = CyberTerminalEngine.executeCommand("help", context)
        assertTrue(helpOut.output.contains("decommissioned", ignoreCase = true))
        val ifconfigOut = CyberTerminalEngine.executeCommand("ifconfig", context)
        assertTrue(ifconfigOut.output.contains("decommissioned", ignoreCase = true))
    }

    @Test
    fun mcpValidateEndpointCoversRfc1918CgnatUlaAndPermanentlyBlocksMetadata() = runBlocking {
        // Default state (Allow LAN disabled): 172.16/12, CGNAT 100.64/10, IPv6 ULA fd00::/7 must be blocked
        AyraPreferences.setAllowLanEndpointsEnabled(context, false)
        listOf(
            "https://172.16.0.1:8443/mcp",
            "https://100.64.0.1:8443/mcp",
            "https://[fd00::1]:8443/mcp"
        ).forEach { endpoint ->
            val (check, isLan) = McpClientManager.validateEndpoint(context, endpoint)
            assertTrue("Expected internal classification for $endpoint", isLan)
            assertFalse("Expected LAN endpoint $endpoint blocked when Allow-LAN=false", check.allowed)
        }

        // With Allow-LAN=true, RFC1918 / ULA HTTPS LAN endpoints pass while cloud metadata stays blocked
        AyraPreferences.setAllowLanEndpointsEnabled(context, true)
        assertTrue(McpClientManager.validateEndpoint(context, "https://172.16.0.1:8443/mcp").first.allowed)
        assertFalse(McpClientManager.validateEndpoint(context, "https://169.254.169.254/latest/meta-data").first.allowed)

        // Remote MCP discovery is blocked while Local-Only AI Mode is enabled
        AyraPreferences.setLocalOnlyAiModeEnabled(context, true)
        val added = McpClientManager.addOrUpdateServer(
            context = context,
            name = "Public MCP",
            endpointUrl = "https://mcp.example.com/rpc"
        )
        // Public host won't resolve offline or passes/blocks cleanly without crashing; if added, discoverTools blocks under Local-Only
        added.onSuccess { cfg ->
            val disc = McpClientManager.discoverTools(context, cfg.id)
            assertTrue(disc.isFailure)
            assertTrue(disc.exceptionOrNull() is SecurityException)
            McpClientManager.revokeAndRemoveServer(context, cfg.id)
        }
        Unit
    }

    @Test
    fun elevenLabsEnforcesConsentLocalOnlyPathValidationAndMockSynthesis() = runBlocking {
        AyraPreferences.setElevenLabsKey(context, "xi-test-key-001")
        val engine = ElevenLabsVoiceEngine(
            context = context,
            baseUrlOverride = server.url("/").toString(),
            customHttpClient = OkHttpClient()
        )

        // Blocked by Local-Only mode
        AyraPreferences.setLocalOnlyAiModeEnabled(context, true)
        AyraPreferences.setExternalAiConsent(context, true)
        val localBlocked = runCatching { engine.synthesizeSpeech("Hello Ayra") }.exceptionOrNull()
        assertTrue(localBlocked is SecurityException)

        // Blocked when External AI consent is off
        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
        AyraPreferences.setExternalAiConsent(context, false)
        val consentBlocked = runCatching { engine.synthesizeSpeech("Hello Ayra") }.exceptionOrNull()
        assertTrue(consentBlocked is SecurityException)

        // Path injection voice IDs rejected
        AyraPreferences.setExternalAiConsent(context, true)
        listOf("../user", "voice?admin=true", "voice/../../secret", "").forEach { badVoiceId ->
            val badArg = runCatching { engine.synthesizeSpeech("Hello Ayra", badVoiceId) }.exceptionOrNull()
            assertTrue("Expected IllegalArgumentException for '$badVoiceId', got $badArg", badArg is IllegalArgumentException)
        }

        // Valid request delivers xi-api-key header and returns MP3 bytes
        val expectedBytes = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01)
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(expectedBytes)))
        val audio = engine.synthesizeSpeech("Testing crystal clear voice synthesis")
        assertArrayEquals(expectedBytes, audio)
        val recorded = server.takeRequest()
        assertEquals("/v1/text-to-speech/${ElevenLabsVoiceEngine.DEFAULT_VOICE_ID}", recorded.path)
        assertEquals("xi-test-key-001", recorded.getHeader("xi-api-key"))
    }

    @Test
    fun retiredGitHubModelsKeyDoesNotCountAsActiveCustomKey() {
        AyraPreferences.clearAllPreferences(context)
        @Suppress("DEPRECATION")
        AyraPreferences.setGitHubModelsKey(context, "ghp_retired_dummy_token")
        assertFalse(
            "Retired GitHub Models key must not count as an active custom key",
            AyraPreferences.hasAnyCustomKeyConfigured(context)
        )

        AyraPreferences.setGroqKey(context, "gsk_active_real_key")
        assertTrue(AyraPreferences.hasAnyCustomKeyConfigured(context))
    }

    @Test
    fun unifiedAiEngineAutoRouterPrefersFlashFirstOnLongConversationalPrompts() {
        val engine = UnifiedAiEngine(context)
        val longConversationalPrompt = "Please tell me in calm and simple words how morning sunlight helps regulate circadian rhythm, improves daytime energy, and supports better sleep hygiene across a busy week without needing complex medical jargon or long technical terminology at all."
        assertTrue(longConversationalPrompt.length > 220)

        val (selectedTier, _) = engine.determineOptimalModel(longConversationalPrompt)
        assertEquals(
            "Long conversational prompts must route Flash-first instead of auto-escalating to Blaze-only Pro",
            AiModelTier.GEMINI_FLASH,
            selectedTier
        )

        val (logicTier, _) = engine.determineOptimalModel("Discuss the philosophy of determinism step by step with logic")
        assertEquals(
            "Without OpenRouter key, logic prompts must fall back to Flash rather than Blaze-only Pro",
            AiModelTier.GEMINI_FLASH,
            logicTier
        )
    }
}
