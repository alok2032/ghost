package com.ayra.ai.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AiMediaPromptSynthesizer
import com.ayra.ai.app.ai.UnifiedAiEngine
import com.ayra.ai.app.ai.higgsfield.OpenHiggsfieldEngine
import com.ayra.ai.app.ai.studios.OpenMontagePipelineEngine
import com.ayra.ai.app.audio.AudioCaptureManager
import com.ayra.ai.app.automation.AyraTaskScheduler
import com.ayra.ai.app.automation.ProposedAction
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.data.DocumentParsers
import com.ayra.ai.app.ui.components.ActionConfirmationCard
import com.ayra.ai.app.ui.screens.DiagnosticsToolsScreen
import com.ayra.ai.app.ui.theme.AyraTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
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
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContextAwareMediaAndSafetyAuditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
        AyraPreferences.setExternalAiConsent(context, true)
    }

    @After
    fun tearDown() {
        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
        AyraPreferences.setAdvancedSecurityUiEnabled(context, false)
    }

    @Test
    fun contextAwarePromptSynthesisResolvesEnglishBengaliAndDocumentFollowUpsWithoutCachePoisoning() {
        val snowLeopardHistory = listOf(
            ChatMessage(
                role = "user",
                content = "Describe a bioluminescent snow leopard resting on a Himalayan ice ridge under emerald aurora."
            ),
            ChatMessage(
                role = "assistant",
                content = "A luminous silver snow leopard perches on jagged glacier rock beneath shimmering green aurora curtains."
            )
        )
        val (subj1, expanded1) = AiMediaPromptSynthesizer.synthesizeVisualPrompt(
            rawPrompt = "now make a pic of that",
            type = "IMAGE",
            context = context,
            conversationHistory = snowLeopardHistory
        )
        assertTrue("Subject should carry snow leopard context: $subj1", subj1.contains("snow leopard", ignoreCase = true))
        assertTrue("Expanded prompt should preserve aurora context: $expanded1", expanded1.contains("aurora", ignoreCase = true))

        // Different chat topic with the exact same follow-up phrase must NOT hit stale cache
        val submarineHistory = listOf(
            ChatMessage(
                role = "user",
                content = "Tell me about a golden steampunk submarine exploring an abyssal coral trench"
            )
        )
        val (subj2, expanded2) = AiMediaPromptSynthesizer.synthesizeVisualPrompt(
            rawPrompt = "now make a pic of that",
            type = "IMAGE",
            context = context,
            conversationHistory = submarineHistory
        )
        assertTrue("Second conversation must resolve to submarine context: $subj2", subj2.contains("submarine", ignoreCase = true))
        assertFalse("Must not reuse previous snow leopard topic", expanded2.contains("snow leopard", ignoreCase = true))

        // Bengali referential follow-up + attached document context
        val bengaliHistory = listOf(
            ChatMessage(
                role = "user",
                content = "নিয়ন আলোর বৃষ্টির রাতে ঢাকার ফিউচারিস্টিক স্কাইলাইন"
            )
        )
        val (bnSubject, _) = AiMediaPromptSynthesizer.synthesizeVisualPrompt(
            rawPrompt = "আমি আগে যা বলছি সেটা নিয়ে ভিডিও বানাও",
            type = "VIDEO",
            context = context,
            conversationHistory = bengaliHistory
        )
        assertTrue("Bengali follow-up must extract prior Dhaka neon topic: $bnSubject", bnSubject.contains("ঢাকা"))

        val (docSubject, _) = AiMediaPromptSynthesizer.synthesizeVisualPrompt(
            rawPrompt = "create an image based on this",
            type = "IMAGE",
            context = context,
            attachedDocumentText = "Solar-powered orbital greenhouse station orbiting Jupiter's icy moon Europa.",
            attachedDocumentName = "europa_station.txt"
        )
        assertTrue("Document follow-up must reference Europa station: $docSubject", docSubject.contains("Europa", ignoreCase = true))
    }

    @Test
    fun unifiedAiEngineThreadsConversationHistoryIntoVideoAnd3dCraftIntents(): Unit = runBlocking {
        AyraPreferences.setLocalOnlyAiModeEnabled(context, true)
        val engine = UnifiedAiEngine(context)

        val carHistory = listOf(
            ChatMessage(
                role = "user",
                content = "Let's design a sleek aerodynamic cyber sports car glowing with neon rims"
            )
        )
        val modelResp = engine.generateUnifiedResponse(
            prompt = "make a 3d model of that",
            conversationHistory = carHistory
        )
        assertEquals("3D", modelResp.craftType)
        assertNotNull(modelResp.craftPayload)
        val objJson = JSONObject(modelResp.craftPayload!!)
        assertEquals("CAR", objJson.optString("kind"))

        val vidHistory = listOf(
            ChatMessage(
                role = "user",
                content = "A lone astronaut walking beside crystalline canyon arches on Mars at dusk"
            )
        )
        val higgsfield = OpenHiggsfieldEngine(context).synthesizeVideoCraft(
            prompt = "create a video of that",
            aspectRatio = "16:9",
            conversationHistory = vidHistory
        )
        val plan = OpenMontagePipelineEngine(context).planMontage(
            prompt = "create a video of that",
            higgsfield = higgsfield,
            aspectRatio = "16:9",
            conversationHistory = vidHistory
        )
        assertTrue("Video subject must pull astronaut canyon context: ${higgsfield.subject}", higgsfield.subject.contains("astronaut", ignoreCase = true))
        assertTrue("Montage shots must be generated", plan.shots.size >= 4)

        val vidResp = engine.generateUnifiedResponse(
            prompt = "make a video of that",
            conversationHistory = vidHistory
        )
        assertEquals("STORYBOARD", vidResp.craftType)
        assertTrue(vidResp.craftPayload.orEmpty().contains("astronaut", ignoreCase = true))
    }

    @Test
    fun documentParsersRejectOversizedStreamAndAudioCaptureManagerDestroysCleanly() {
        val oversized = ByteArray(DocumentParsers.MAX_TEXT_FILE_BYTES + 64) { 'A'.code.toByte() }
        var threw = false
        try {
            DocumentParsers.readBoundedStream(
                ByteArrayInputStream(oversized),
                DocumentParsers.MAX_TEXT_FILE_BYTES,
                "oversized.txt"
            )
        } catch (e: IllegalArgumentException) {
            threw = e.message.orEmpty().contains("exceeds safety size cap")
        }
        assertTrue("Expected bounded reader to reject oversized payload cleanly", threw)

        val audioManager = AudioCaptureManager(context)
        assertNull(audioManager.stopRecording())
        audioManager.cancelRecording()
        audioManager.destroy()
        assertFalse(audioManager.isRecording.value)
    }

    @Test
    fun taskSchedulerDistinguishesTwelveNoonFromMidnightAccurately() {
        val (pmEpoch, _) = AyraTaskScheduler.parseTime("12:30 PM meeting reminder")
        val pmCal = Calendar.getInstance().apply { timeInMillis = pmEpoch }
        assertEquals(12, pmCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, pmCal.get(Calendar.MINUTE))

        val (noonEpoch, _) = AyraTaskScheduler.parseTime("12:15 reminder")
        val noonCal = Calendar.getInstance().apply { timeInMillis = noonEpoch }
        assertEquals(12, noonCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(15, noonCal.get(Calendar.MINUTE))

        val (midnightEpoch, _) = AyraTaskScheduler.parseTime("12am alarm")
        val midnightCal = Calendar.getInstance().apply { timeInMillis = midnightEpoch }
        assertEquals(0, midnightCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, midnightCal.get(Calendar.MINUTE))
    }

    @Test
    fun actionConfirmationCardButtonsMeet48DpAccessibilityMinimum() {
        composeRule.setContent {
            AyraTheme {
                ActionConfirmationCard(
                    action = ProposedAction.DirectCall("Alice", "+15550101"),
                    onConfirm = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithTag("action_dismiss_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("action_confirm_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun diagnosticsToolsScreenPreservesManualSubtabAndRespondsToNewNonce() {
        AyraPreferences.setAdvancedSecurityUiEnabled(context, true)
        var nonce by mutableIntStateOf(1)

        composeRule.setContent {
            AyraTheme {
                DiagnosticsToolsScreen(
                    onRunPromptInChat = {},
                    openFilesNonce = nonce
                )
            }
        }
        composeRule.onNodeWithTag("tools_subtab_terminal").performScrollTo().performClick()
        composeRule.onNodeWithTag("cyber_terminal_card").assertIsDisplayed()

        // Updating nonce from outside intentionally navigates back to Files & Backup
        composeRule.runOnIdle { nonce = 2 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("workspace_export_backup_button").performScrollTo().assertIsDisplayed()
    }
}
