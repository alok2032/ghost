package com.ayra.ai.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AyraIntentClassifier
import com.ayra.ai.app.ai.AyraToolIntent
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatDatabase
import com.ayra.ai.app.data.ChatMessage
import com.ayra.ai.app.data.DocumentExporters
import com.ayra.ai.app.data.ExportPaths
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.security.EncryptedVaultStorage
import com.ayra.ai.app.security.SecureKeyStore
import com.ayra.ai.app.security.VaultDatabaseKeyManager
import com.ayra.ai.app.ui.components.PdfDocumentDownloadCard
import com.ayra.ai.app.ui.components.chat.ChatAttachmentHubDialog
import com.ayra.ai.app.ui.components.chat.EmptyCosmicState
import com.ayra.ai.app.ui.components.chat.GlassMessageBubble
import com.ayra.ai.app.ui.screens.DiagnosticsToolsScreen
import com.ayra.ai.app.ui.screens.SettingsAppearanceScreen
import com.ayra.ai.app.ui.theme.AyraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProductionOptimizationStressTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ChatDatabase.closeDatabaseForMaintenance()
        VaultDatabaseKeyManager.destroyDatabaseKeyMetadata(context)
        context.deleteDatabase("ayra_chat_database")
        SecureKeyStore.clearAllSecrets(context)
        AyraPreferences.clearAllPreferences(context)
        EncryptedVaultStorage.wipeAllVaultFiles(context)
    }

    @After
    fun tearDown() {
        ChatDatabase.closeDatabaseForMaintenance()
        VaultDatabaseKeyManager.destroyDatabaseKeyMetadata(context)
        context.deleteDatabase("ayra_chat_database")
        SecureKeyStore.clearAllSecrets(context)
        AyraPreferences.clearAllPreferences(context)
        EncryptedVaultStorage.wipeAllVaultFiles(context)
    }

    @Test
    fun compactUserAndAssistantBubblesRenderAndTriggerEditRegenerateDeleteActions() {
        var editedText = ""
        var regenerated = false
        var deletedUser = false
        var deletedAssistant = false
        var copied = false

        val userMsg = ChatMessage(id = 1L, role = "user", content = "Who is the prime minister today?")
        val botMsg = ChatMessage(id = 2L, role = "assistant", content = "Verified current answer.")

        composeRule.setContent {
            AyraTheme {
                androidx.compose.foundation.layout.Column {
                    GlassMessageBubble(
                        message = userMsg,
                        onImageClick = {},
                        onCopy = {},
                        onSpeak = {},
                        onEdit = { editedText = it },
                        onDelete = { deletedUser = true }
                    )
                    GlassMessageBubble(
                        message = botMsg,
                        onImageClick = {},
                        onCopy = { copied = true },
                        onSpeak = {},
                        onEdit = {},
                        onRegenerate = { regenerated = true },
                        onDelete = { deletedAssistant = true }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_question_button").assertIsDisplayed().performClick()
        assertEquals(userMsg.content, editedText)

        composeRule.onNodeWithTag("delete_user_message_button").assertIsDisplayed().performClick()
        assertTrue(deletedUser)

        composeRule.onNodeWithTag("regenerate_message_button").assertIsDisplayed().performClick()
        assertTrue(regenerated)

        composeRule.onNodeWithTag("delete_message_button").assertIsDisplayed().performClick()
        assertTrue(deletedAssistant)

        assertTrue(
            "Home starter clutter tiles must not exist",
            composeRule.onAllNodesWithTag("starter_live_news").fetchSemanticsNodes().isEmpty()
        )
        assertFalse(copied)
    }

    @Test
    fun emptyCosmicStateHasZeroStarterClutterTilesEvenWithVoiceOrLocalMode() {
        AyraPreferences.setLocalOnlyAiModeEnabled(context, false)
        AyraPreferences.setExternalAiConsent(context, true)
        AyraPreferences.setFreeAiPoolEnabled(context, true)

        composeRule.setContent {
            AyraTheme {
                EmptyCosmicState(currentPersona = "AI_ASSISTANT")
            }
        }
        composeRule.waitForIdle()

        listOf("starter_live_news", "starter_multi_wiki", "starter_code_architect", "starter_prompt_studio").forEach { tag ->
            assertTrue(
                "Starter tile $tag must stay hidden",
                composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
            )
        }
    }

    @Test
    fun naturalLanguagePromptRoutingHandlesMultiLayerWikiResearchMediaAndGuards() {
        val cases = listOf(
            "deep dark wiki on Tor onion routing" to AyraToolIntent.WIKI,
            "dark wiki I2P architecture" to AyraToolIntent.WIKI,
            "deep wiki CRISPR gene editing" to AyraToolIntent.WIKI,
            "multi-layer wiki on zero knowledge proofs" to AyraToolIntent.WIKI,
            "Tor নিয়ে ডিপ উইকি" to AyraToolIntent.WIKI,
            "deep research on perovskite solar cells" to AyraToolIntent.DEEP_RESEARCH,
            "গবেষণা করো কৃত্রিম বুদ্ধিমত্তা নিয়ে" to AyraToolIntent.DEEP_RESEARCH,
            "pdf toiri koro machine learning notes" to AyraToolIntent.PDF,
            "পিডিএফ তৈরি করো জলবায়ু পরিবর্তন নিয়ে" to AyraToolIntent.PDF,
            "ekta sunset mountain photo banano" to AyraToolIntent.IMAGE,
            "create a cinematic video about galaxies" to AyraToolIntent.VIDEO,
            "বৃষ্টির দিনে একটি সুন্দর গান বানাও" to AyraToolIntent.SONG,
            "make a 3d car model" to AyraToolIntent.MODEL_3D,
            // Guards: informational / live chat questions must stay CHAT
            "What is the dark web?" to AyraToolIntent.CHAT,
            "What is video streaming?" to AyraToolIntent.CHAT,
            "live news today India and Bangladesh" to AyraToolIntent.CHAT,
            "Explain Jetpack Compose recomposition" to AyraToolIntent.CHAT
        )
        cases.forEach { (prompt, expected) ->
            assertEquals("Misrouted prompt: '$prompt'", expected, AyraIntentClassifier.classifyIntent(prompt))
        }
    }

    @Test
    fun highLoadConcurrentEncryptedVaultStorageWritesAndDecryptsCleanly() = runBlocking {
        val totalWorkers = 24
        val results = (1..totalWorkers).map { idx ->
            async(Dispatchers.IO) {
                when (idx % 4) {
                    0 -> {
                        val pdf = StorageHelper.createRealPdf(context, "StressReport_$idx", "# Section $idx\nVerified encrypted PDF payload $idx.")
                        assertNotNull("PDF creation failed under load at $idx", pdf)
                        val bytes = EncryptedVaultStorage.decryptVaultFileBytes(context, pdf!!)
                        assertTrue("Expected valid PDF header at $idx", String(bytes.take(4).toByteArray()) == "%PDF")
                        pdf.absolutePath
                    }
                    1 -> {
                        val md = DocumentExporters.exportMarkdownDocument(context, "Wiki_Stress_$idx", "Multi-layer wiki findings #$idx")
                        val decrypted = String(EncryptedVaultStorage.decryptVaultFileBytes(context, md), Charsets.UTF_8)
                        assertTrue(decrypted.contains("Multi-layer wiki findings #$idx"))
                        md.absolutePath
                    }
                    2 -> {
                        val vidJson = """{"title":"Stress Storyboard $idx","frameCount":2}"""
                        val vf = EncryptedVaultStorage.storeEncryptedBytes(
                            context = context,
                            folder = ExportPaths.GENERATED_VIDEOS,
                            originalName = "stress_video_${idx}.json",
                            mimeType = "application/json",
                            plaintextBytes = vidJson.toByteArray(Charsets.UTF_8)
                        )
                        val meta = EncryptedVaultStorage.readMetadata(vf)
                        assertEquals("stress_video_${idx}.json", meta.originalName)
                        vf.absolutePath
                    }
                    else -> {
                        val csv = DocumentExporters.exportCsvSpreadsheet(context, "Metrics_$idx", "|Col1|Col2|\n|A$idx|B$idx|")
                        val raw = String(EncryptedVaultStorage.decryptVaultFileBytes(context, csv), Charsets.UTF_8)
                        assertTrue(raw.contains("A$idx"))
                        csv.absolutePath
                    }
                }
            }
        }.awaitAll()

        assertEquals(totalWorkers, results.distinct().size)
        val listed = StorageHelper.listWorkspaceArtifacts(context)
        assertTrue("Expected at least $totalWorkers encrypted artifacts, found ${listed.size}", listed.size >= totalWorkers)
        assertTrue("All stress artifacts must be encrypted in vault", listed.count { it.isEncrypted } >= totalWorkers)
    }

    @Test
    fun pdfDocumentCardDisplaysOriginalNameInsteadOfAyravltHash() {
        val pdfFile = StorageHelper.createRealPdf(
            context = context,
            title = "QuantumSummary",
            content = "# Executive Summary\nSolid state quantum processor benchmarks."
        )
        assertNotNull(pdfFile)

        composeRule.setContent {
            AyraTheme {
                PdfDocumentDownloadCard(filePath = pdfFile!!.absolutePath)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("pdf_display_filename").assertIsDisplayed().assertTextContains(".pdf", substring = true)
        val nodeText = composeRule.onNodeWithTag("pdf_display_filename").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text]
            .joinToString("") { it.text }
        assertFalse("Encrypted .ayravlt suffix must not leak in card title: $nodeText", nodeText.contains(".ayravlt"))
        composeRule.onNodeWithTag("pdf_preview_button").assertIsDisplayed()
        composeRule.onNodeWithTag("pdf_share_button").assertIsDisplayed()
    }

    @Test
    fun advancedSecurityToggleGatesTechnicalToolsAndRevealsWhenEnabled() {
        AyraPreferences.setAdvancedSecurityUiEnabled(context, false)

        composeRule.setContent {
            AyraTheme {
                androidx.compose.foundation.layout.Column {
                    DiagnosticsToolsScreen(
                        onRunPromptInChat = {},
                        onBack = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Saved Files & Backups").assertIsDisplayed()
        assertTrue(
            "Security & developer tabs must stay hidden by default",
            composeRule.onAllNodesWithTag("tools_subtab_security").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag("tools_subtab_terminal").fetchSemanticsNodes().isEmpty()
        )

        AyraPreferences.setAdvancedSecurityUiEnabled(context, true)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tools_subtab_security").assertIsDisplayed()
        composeRule.onNodeWithTag("tools_subtab_terminal").assertIsDisplayed()
    }

    @Test
    fun settingsAppearanceAdvancedSwitchTogglesPreferenceState() {
        AyraPreferences.setAdvancedSecurityUiEnabled(context, false)

        composeRule.setContent {
            AyraTheme {
                SettingsAppearanceScreen(
                    onBack = {},
                    onOpenModels = {},
                    onOpenTools = {},
                    onOpenSecurityCenter = {},
                    onPersonaChanged = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("advanced_security_ui_switch").performScrollTo().assertIsOff().performClick()
        composeRule.waitForIdle()

        assertTrue(AyraPreferences.isAdvancedSecurityUiEnabled(context))
        composeRule.onNodeWithTag("advanced_security_ui_switch").assertIsOn()
    }

    @Test
    fun attachmentHubDialogRendersAllFourRealActionsAndInvokesCallbacks() {
        var cam = false
        var gal = false
        var doc = false
        var gps = false

        composeRule.setContent {
            AyraTheme {
                ChatAttachmentHubDialog(
                    onDismiss = {},
                    onTakePhoto = { cam = true },
                    onPickGallery = { gal = true },
                    onPickDocument = { doc = true },
                    onShareGpsLocation = { gps = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("attach_camera_row").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("attach_gallery_row").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("attach_document_row").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("attach_location_row").assertIsDisplayed().performClick()

        assertTrue(cam && gal && doc && gps)
    }
}
