package com.ayra.ai.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.ayra.ai.app.ai.AiCraftGenerators
import com.ayra.ai.app.ai.AyraIntentClassifier
import com.ayra.ai.app.ai.AiMediaPromptSynthesizer
import com.ayra.ai.app.ai.AyraToolIntent
import com.ayra.ai.app.ai.FirebaseAiEngine
import com.ayra.ai.app.ai.Model3dMeshCatalog
import com.ayra.ai.app.ai.higgsfield.OpenHiggsfieldEngine
import com.ayra.ai.app.ai.plugins.GitHubPluginRegistry
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.studios.AiHordeImageClient
import com.ayra.ai.app.ai.studios.AiHordeImageResult
import com.ayra.ai.app.ai.studios.AiStudioRepoPresets
import com.ayra.ai.app.ai.studios.AyraVectorRasterizer
import com.ayra.ai.app.ai.studios.HyperframesEngine
import com.ayra.ai.app.ai.studios.OpenMontagePipelineEngine
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ExportPaths
import com.ayra.ai.app.security.EncryptedVaultStorage
import com.ayra.ai.app.security.UrlValidationResult
import com.ayra.ai.app.ui.components.sanitizeLocalFrameUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaStudiosAndFallbacksTest {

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
        runBlocking {
            AiStudioRepoPresets.connectedRepositories.forEach { spec ->
                GitHubPluginRegistry.uninstallPlugin(context, spec.repoFullName)
            }
        }
    }

    @Test
    fun intentClassifierRoutesNaturalMediaPromptsWithoutFalsePositives() {
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("make a cat pic"))
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("generate a sunset wallpaper"))
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("বিড়ালের পিক বানাও"))
        assertEquals(AyraToolIntent.VIDEO, AyraIntentClassifier.classifyIntent("make a cinematic video of space nebula"))
        assertEquals(AyraToolIntent.SONG, AyraIntentClassifier.classifyIntent("compose a song about autumn rain"))
        assertEquals(AyraToolIntent.MODEL_3D, AyraIntentClassifier.classifyIntent("make a 3d car model"))
        assertEquals(AyraToolIntent.CHAT, AyraIntentClassifier.classifyIntent("What is a pic file extension?"))
        assertEquals(AyraToolIntent.CHAT, AyraIntentClassifier.classifyIntent("How does video streaming buffer work?"))
    }

    @Test
    fun aiHordeImageClientSubmitsPollsAndVerifiesPngOutput(): Unit = runBlocking {
        val pngBytes = ByteArrayOutputStream().use { baos ->
            val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.CYAN)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bmp.recycle()
            baos.toByteArray()
        }
        val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"id":"job-cat-42"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"done":false,"faulted":false,"wait_time":1}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    JSONObject().apply {
                        put("done", true)
                        put("faulted", false)
                        put(
                            "generations",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("img", b64)
                                    put("model", "Flux.1-Schnell Community")
                                }
                            )
                        )
                    }.toString()
                )
            )

            val res = AiHordeImageClient.generateImage(
                context = context,
                prompt = "cute fluffy domestic cat, 8k",
                aspectRatio = "1:1",
                maxWaitMs = 5_000L,
                pollIntervalMs = 20L,
                baseUrlOverride = server.url("/api/v2").toString(),
                httpClientOverride = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) }
            )

            assertTrue("Expected Success, got $res", res is AiHordeImageResult.Success)
            val success = res as AiHordeImageResult.Success
            assertEquals("Flux.1-Schnell Community", success.workerModel)
            assertTrue(success.file.exists() && success.file.length() > 0L)
            val decoded = BitmapFactory.decodeFile(success.file.absolutePath)
            assertNotNull(decoded)
            assertEquals(24, decoded!!.width)
            assertEquals(24, decoded.height)
            decoded.recycle()
            success.file.delete()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun aiHordeImageClientHandlesWorkerFaultCleanly(): Unit = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"id":"job-fail"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"done":false,"faulted":true}"""))

            val res = AiHordeImageClient.generateImage(
                context = context,
                prompt = "sunset mountains",
                maxWaitMs = 3_000L,
                pollIntervalMs = 15L,
                baseUrlOverride = server.url("/api/v2").toString(),
                httpClientOverride = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue(res is AiHordeImageResult.Failure)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun vectorRasterizerRendersMultiLayerSvgIntoVerifiedPng() {
        val catSvg = """
            ```svg
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 400" width="400" height="400">
              <defs>
                <linearGradient id="bgGrad" x1="0%" y1="0%" x2="100%" y2="100%">
                  <stop offset="0%" stop-color="#0b1026"/>
                  <stop offset="100%" stop-color="#2a164b"/>
                </linearGradient>
                <radialGradient id="glow" cx="50%" cy="45%" r="45%">
                  <stop offset="0%" stop-color="#00e5ff" stop-opacity="0.7"/>
                  <stop offset="100%" stop-color="#0b1026" stop-opacity="0"/>
                </radialGradient>
              </defs>
              <rect x="0" y="0" width="400" height="400" fill="url(#bgGrad)"/>
              <circle cx="200" cy="180" r="150" fill="url(#glow)"/>
              <polygon points="120,170 140,95 185,145" fill="#f59e0b"/>
              <polygon points="280,170 260,95 215,145" fill="#f59e0b"/>
              <ellipse cx="200" cy="215" rx="95" ry="82" fill="#fbbf24"/>
              <circle cx="165" cy="200" r="14" fill="#10b981"/>
              <circle cx="235" cy="200" r="14" fill="#10b981"/>
              <path d="M 185 240 Q 200 258 215 240 C 218 232 182 232 185 240 Z" fill="#f43f5e"/>
            </svg>
            ```
        """.trimIndent()

        val file = AyraVectorRasterizer.rasterizeSvgToPng(context, catSvg, 400, 400)
        assertNotNull("Expected PNG file from vector rasterizer", file)
        assertTrue(file!!.exists() && file.length() > 100L)

        val bmp = BitmapFactory.decodeFile(file.absolutePath)
        assertNotNull(bmp)
        assertEquals(400, bmp!!.width)
        assertEquals(400, bmp.height)
        bmp.recycle()
        file.delete()

        val weakSvg = "<svg viewBox=\"0 0 100 100\"><rect width=\"10\" height=\"10\"/></svg>"
        assertNull(AyraVectorRasterizer.rasterizeSvgToPng(context, weakSvg, 100, 100))
    }

    @Test
    fun openMontageAndHyperframesProduceCspHardenedInteractiveHtml() {
        val kfDir = File(context.filesDir, "generated_images").apply { mkdirs() }
        val kfFile = File(kfDir, "test_hf_kf.png")
        val bmp = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.MAGENTA)
        FileOutputStream(kfFile).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 90, fos) }
        bmp.recycle()

        try {
            val higgsfield = OpenHiggsfieldEngine(context).synthesizeVideoCraft("cyberpunk drone flight neon rain", "16:9")
            val plan = runBlocking {
                OpenMontagePipelineEngine(context).planMontage("cyberpunk drone flight neon rain", higgsfield, "16:9")
            }
            assertTrue("Expected at least 4 montage shots", plan.shots.size >= 4)

            val html = HyperframesEngine.compileHtmlComposition(plan, listOf(kfFile))
            assertTrue(html.contains("Content-Security-Policy"))
            assertTrue(html.contains("default-src 'none'"))
            assertTrue(html.contains("window.hyperframesSetPlaying"))
            assertTrue(html.contains("window.hyperframesSeek"))
            assertTrue(html.contains("window.hyperframesNextShot"))
            assertTrue(
                html.contains("data:image/jpeg;base64,") ||
                    html.contains("data:image\\/jpeg;base64,")
            )
        } finally {
            kfFile.delete()
        }
    }

    @Test
    fun studioPresetsRegisterCleanlyAndFrameUriSanitizerBlocksTraversal(): Unit = runBlocking {
        assertEquals(3, AiStudioRepoPresets.connectedRepositories.size)
        val installed = AiStudioRepoPresets.ensureStudioConnectorsRegistered(context)
        assertEquals(3, installed.size)
        val all = GitHubPluginRegistry.getAllPlugins(context).map { it.repoFullName }
        assertTrue(all.contains("heygen-com/hyperframes"))
        assertTrue(all.contains("OpenMontageInc/OpenMontage"))
        assertTrue(all.contains("higgsfield-ai/higgsfield"))

        val validImgDir = File(context.filesDir, "generated_images").apply { mkdirs() }
        val validImg = File(validImgDir, "valid_frame_${System.currentTimeMillis()}.png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        try {
            assertNotNull(sanitizeLocalFrameUri(context, validImg.toURI().toString()))
            assertNull(sanitizeLocalFrameUri(context, "file:///etc/passwd"))
            assertNull(sanitizeLocalFrameUri(context, "${context.filesDir}/../shared_prefs/secret.xml"))
        } finally {
            validImg.delete()
        }
    }

    @Test
    fun generateVideoCraftIntegratesHyperframesWithoutDeadPollinationsUrls(): Unit = runBlocking {
        AyraPreferences.setLocalOnlyAiModeEnabled(context, true)
        val ext = ExternalAiProviders(context)
        val gens = AiCraftGenerators(
            context = context,
            externalAiProviders = ext,
            higgsfieldEngine = OpenHiggsfieldEngine(context),
            firebaseAiEngine = FirebaseAiEngine(context)
        )

        val resp = gens.generateVideoCraft("make a cinematic space station video", "AI_ASSISTANT")
        assertEquals("STORYBOARD", resp.craftType)
        assertNotNull(resp.craftPayload)
        val json = JSONObject(resp.craftPayload!!)
        assertFalse("Should not embed unkeyed 401 pollinations URL", json.optString("previewUrl").contains("gen.pollinations.ai"))
        assertTrue(json.optString("hyperframesHtml").contains("HYPERFRAMES"))
        assertTrue(json.optJSONArray("montageShots")!!.length() >= 4)
        assertEquals("Hyperframes × OpenMontage × Higgsfield", json.optString("studioStack"))

        val vaultEntries = EncryptedVaultStorage.listVaultArtifacts(context)
            .filter { it.folder == ExportPaths.GENERATED_VIDEOS }
        assertTrue("Expected video bundle persisted in EncryptedVaultStorage", vaultEntries.isNotEmpty())
    }

    @Test
    fun songAndObjParsersStripMarkdownFencesAndValidateMediaDownloadBearerHeader() {
        val ext = ExternalAiProviders(context)
        val gens = AiCraftGenerators(
            context = context,
            externalAiProviders = ext,
            higgsfieldEngine = OpenHiggsfieldEngine(context),
            firebaseAiEngine = FirebaseAiEngine(context)
        )

        val fencedSong = """
            ```json
            {"title":"Monsoon Echo","genre":"Acoustic","tempo":"98 BPM","key":"Em","chords":"Em - C - G - D","lyrics":"[Verse 1]\nRaindrops fall on neon glass"}
            ```
        """.trimIndent()
        val parsedSong = JSONObject(gens.parseSongJsonOrWrap(fencedSong, "Rain", false))
        assertEquals("Monsoon Echo", parsedSong.getString("title"))
        assertEquals("Ayra AI Music Studio", parsedSong.getString("artist"))

        val wrappedPlainLyrics = gens.parseSongJsonOrWrap("[Verse 1]\nWalking beneath silver stars tonight with quiet hope.", "Stars", false)
        assertTrue(wrappedPlainLyrics.contains("Ayra AI Music Studio"))

        val fencedObj = """
            ```obj
            v -1.0 -1.0 0.0
            v 1.0 -1.0 0.0
            v 1.0 1.0 0.0
            v -1.0 1.0 0.0
            f 1 2 3
            f 1 3 4
            ```
        """.trimIndent()
        val parsedObj = Model3dMeshCatalog.parseWavefrontObj(fencedObj, "FENCED")
        assertNotNull(parsedObj)
        assertEquals(4, parsedObj!!.vertexCount)
        assertEquals(2, parsedObj.faceCount)

        val server = MockWebServer()
        server.start()
        try {
            val pngBytes = ByteArrayOutputStream().use { baos ->
                val bmp = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
                bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                bmp.recycle()
                baos.toByteArray()
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody(okio.Buffer().write(pngBytes))
            )
            val dlRes = AiMediaPromptSynthesizer.downloadAndVerifyImageToLocalFile(
                context = context,
                imageUrl = server.url("/image/cat").toString(),
                httpClient = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) },
                bearerToken = "test_bearer_token"
            )
            assertTrue("Download failed: ${dlRes.exceptionOrNull()?.stackTraceToString()}", dlRes.isSuccess)
            val recorded = server.takeRequest()
            assertEquals("Bearer test_bearer_token", recorded.getHeader("Authorization"))
            dlRes.getOrNull()?.delete()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun highLoadConcurrentMediaStudioPipelineStressTest(): Unit = runBlocking {
        AyraPreferences.setLocalOnlyAiModeEnabled(context, true)
        val svgTemplate = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200">
              <rect x="0" y="0" width="200" height="200" fill="#111827"/>
              <circle cx="100" cy="100" r="65" fill="#06b6d4"/>
              <path d="M 50 150 Q 100 60 150 150 Z" fill="#a855f7"/>
            </svg>
        """.trimIndent()

        val results = (1..10).map { idx ->
            async(Dispatchers.Default) {
                val higgs = OpenHiggsfieldEngine(context).synthesizeVideoCraft("stress scene $idx", "16:9")
                val plan = OpenMontagePipelineEngine(context).planMontage("stress scene $idx", higgs, "16:9")
                val png = AyraVectorRasterizer.rasterizeSvgToPng(context, svgTemplate, 128, 128)
                assertNotNull("Worker $idx rasterization failed", png)
                val html = HyperframesEngine.compileHtmlComposition(plan, listOfNotNull(png))
                png?.delete()
                html.contains("HYPERFRAMES") && plan.shots.size >= 4
            }
        }.awaitAll()

        assertTrue("All 10 concurrent stress jobs must succeed", results.all { it })
    }
}
