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
import com.ayra.ai.app.ai.studios.DirectImageProvidersClient
import com.ayra.ai.app.ai.studios.DirectImageResult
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
        assertEquals(4, AiStudioRepoPresets.connectedRepositories.size)
        val installed = AiStudioRepoPresets.ensureStudioConnectorsRegistered(context)
        assertEquals(4, installed.size)
        val all = GitHubPluginRegistry.getAllPlugins(context).map { it.repoFullName }
        assertTrue(all.contains("Anil-matcha/Open-Generative-AI"))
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

    @Test
    fun directImageProvidersGeminiOpenAiAndHuggingFaceGenerateAndEdit(): Unit = runBlocking {
        val pngBytes = ByteArrayOutputStream().use { baos ->
            val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.BLUE)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bmp.recycle()
            baos.toByteArray()
        }
        val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        // 1. Direct Gemini image edit (checks 404 fallback + x-goog-api-key header + inlineData ref image)
        val geminiServer = MockWebServer()
        geminiServer.start()
        try {
            geminiServer.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Model not found"}}"""))
            geminiServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    JSONObject().put(
                        "candidates",
                        JSONArray().put(
                            JSONObject().put(
                                "content",
                                JSONObject().put(
                                    "parts",
                                    JSONArray()
                                        .put(JSONObject().put("text", "Edited neon studio portrait"))
                                        .put(
                                            JSONObject().put(
                                                "inlineData",
                                                JSONObject().put("mimeType", "image/png").put("data", b64)
                                            )
                                        )
                                )
                            )
                        )
                    ).toString()
                )
            )

            val res = DirectImageProvidersClient.generateWithGeminiKey(
                context = context,
                apiKey = "gem-test-key",
                prompt = "turn into cyber neon art",
                aspectRatio = "16:9",
                attachedImageBase64 = b64,
                baseUrlOverride = geminiServer.url("/").toString(),
                httpClientOverride = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected Gemini DirectImageResult.Success, got $res", res is DirectImageResult.Success)
            val ok = res as DirectImageResult.Success
            assertTrue(ok.file.exists())
            assertEquals("Edited neon studio portrait", ok.caption)
            ok.file.delete()

            val req1 = geminiServer.takeRequest()
            val req2 = geminiServer.takeRequest()
            assertFalse("Must never leak API key in query string", req1.path!!.contains("key="))
            assertEquals("gem-test-key", req1.getHeader("x-goog-api-key"))
            assertTrue("Should send attached inlineData on edit", req2.body.readUtf8().contains("inlineData"))
        } finally {
            geminiServer.shutdown()
        }

        // 2. Direct OpenAI text-to-image + multipart image edit
        val openAiServer = MockWebServer()
        openAiServer.start()
        try {
            openAiServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()
                )
            )
            val genRes = DirectImageProvidersClient.generateOrEditWithOpenAiKey(
                context = context,
                apiKey = "sk-test-openai",
                prompt = "aurora skyline over crystal lake",
                aspectRatio = "1:1",
                baseUrlOverride = openAiServer.url("/").toString(),
                httpClientOverride = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected OpenAI gen Success, got $genRes", genRes is DirectImageResult.Success)
            (genRes as DirectImageResult.Success).file.delete()
            val genReq = openAiServer.takeRequest()
            assertEquals("/v1/images/generations", genReq.path)
            assertEquals("Bearer sk-test-openai", genReq.getHeader("Authorization"))

            openAiServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()
                )
            )
            val editRes = DirectImageProvidersClient.generateOrEditWithOpenAiKey(
                context = context,
                apiKey = "sk-test-openai",
                prompt = "add golden sunset glow",
                aspectRatio = "9:16",
                attachedImageBase64 = b64,
                baseUrlOverride = openAiServer.url("/").toString(),
                httpClientOverride = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected OpenAI edit Success, got $editRes", editRes is DirectImageResult.Success)
            (editRes as DirectImageResult.Success).file.delete()
            val editReq = openAiServer.takeRequest()
            assertEquals("/v1/images/edits", editReq.path)
            assertTrue(editReq.getHeader("Content-Type")!!.contains("multipart/form-data"))
        } finally {
            openAiServer.shutdown()
        }

        // 3. Direct HuggingFace Inference binary PNG response
        val hfServer = MockWebServer()
        hfServer.start()
        try {
            hfServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody(okio.Buffer().write(pngBytes))
            )
            val hfRes = DirectImageProvidersClient.generateWithHuggingFaceKey(
                context = context,
                apiKey = "hf-test-token",
                prompt = "mossy enchanted forest waterfall",
                aspectRatio = "1:1",
                baseUrlOverride = hfServer.url("/").toString(),
                httpClientOverride = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected HF Success, got $hfRes", hfRes is DirectImageResult.Success)
            val ok = hfRes as DirectImageResult.Success
            assertTrue(ok.file.exists())
            ok.file.delete()
            val hfReq = hfServer.takeRequest()
            assertEquals("Bearer hf-test-token", hfReq.getHeader("Authorization"))
        } finally {
            hfServer.shutdown()
        }
    }

    @Test
    fun aiHordeSupportsImg2ImgAndFailsFastWhenNotPossible(): Unit = runBlocking {
        val pngBytes = ByteArrayOutputStream().use { baos ->
            val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.GREEN)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bmp.recycle()
            baos.toByteArray()
        }
        val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"id":"job-impossible"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"done":false,"faulted":false,"is_possible":false}"""))

            val res = AiHordeImageClient.generateImage(
                context = context,
                prompt = "futuristic castle",
                aspectRatio = "1:1",
                maxWaitMs = 15_000L,
                pollIntervalMs = 10L,
                baseUrlOverride = server.url("/api/v2").toString(),
                httpClientOverride = OkHttpClient(),
                urlValidator = { UrlValidationResult(true) },
                attachedImageBase64 = b64
            )
            assertTrue("Expected Failure on is_possible=false, got $res", res is AiHordeImageResult.Failure)
            assertEquals(2, server.requestCount)
            val submitReq = server.takeRequest()
            val submitJson = JSONObject(submitReq.body.readUtf8())
            assertEquals("img2img", submitJson.optString("source_processing"))
            assertEquals(b64, submitJson.optString("source_image"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun vectorRasterizerSupportsNestedGroupTransformsAndInheritedStyles() {
        val groupedSvg = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 300" width="300" height="300">
              <g transform="translate(50, 40) scale(1.1)" fill="#38bdf8" stroke="#f472b6" stroke-width="3" opacity="0.9">
                <rect x="0" y="0" width="120" height="80" rx="12"/>
                <g transform="rotate(15, 60, 40)">
                  <circle cx="60" cy="40" r="28"/>
                  <polyline points="20,90 60,120 100,90"/>
                </g>
              </g>
            </svg>
        """.trimIndent()

        val png = AyraVectorRasterizer.rasterizeSvgToPng(context, groupedSvg, 300, 300)
        assertNotNull("Expected nested <g> SVG rasterization to succeed", png)
        val bmp = BitmapFactory.decodeFile(png!!.absolutePath)
        assertNotNull(bmp)
        assertEquals(300, bmp!!.width)
        assertEquals(300, bmp.height)
        bmp.recycle()
        png.delete()
    }

    @Test
    fun openGenerativeAiConnectorImageEditVideoAndAudioPipelines(): Unit = runBlocking {
        val pngBytes = ByteArrayOutputStream().use { baos ->
            val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.GREEN)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bmp.recycle()
            baos.toByteArray()
        }
        val b64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)
        val fakeMp4Bytes = ByteArray(1024) { idx -> if (idx in 4..7) "ftyp"[idx - 4].code.toByte() else (idx % 127).toByte() }
        val fakeMp3Bytes = ByteArray(1024) { idx -> if (idx == 0) 'I'.code.toByte() else if (idx == 1) 'D'.code.toByte() else if (idx == 2) '3'.code.toByte() else (idx % 97).toByte() }

        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/api/v1").toString()
            val recordedAuth = mutableListOf<Pair<String, String?>>()
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    recordedAuth.add(path to request.getHeader("x-api-key"))
                    return when {
                        path.endsWith("/upload_file") ->
                            MockResponse().setResponseCode(200).setBody("""{"url":"${baseUrl.removeSuffix("/api/v1")}/media/uploaded.png"}""")
                        path.endsWith("/" + com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_IMAGE_MODEL) ->
                            MockResponse().setResponseCode(200).setBody("""{"request_id":"req_t2i_1","status":"processing"}""")
                        path.endsWith("/predictions/req_t2i_1/result") ->
                            MockResponse().setResponseCode(200).setBody("""{"status":"completed","outputs":["${baseUrl.removeSuffix("/api/v1")}/media/out.png"]}""")
                        path.endsWith("/media/out.png") ->
                            MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(pngBytes))
                        path.endsWith("/" + com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_IMAGE_EDIT_MODEL) ->
                            MockResponse().setResponseCode(200).setBody("""{"status":"completed","outputs":["${baseUrl.removeSuffix("/api/v1")}/media/edit.png"]}""")
                        path.endsWith("/media/edit.png") ->
                            MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(pngBytes))
                        path.endsWith("/" + com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_VIDEO_T2V_MODEL) ->
                            MockResponse().setResponseCode(200).setBody("""{"status":"completed","outputs":["${baseUrl.removeSuffix("/api/v1")}/media/video.mp4"]}""")
                        path.endsWith("/media/video.mp4") ->
                            MockResponse().setResponseCode(200).setHeader("Content-Type", "video/mp4").setBody(okio.Buffer().write(fakeMp4Bytes))
                        path.endsWith("/" + com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_AUDIO_MODEL) ->
                            MockResponse().setResponseCode(200).setBody("""{"status":"completed","outputs":["${baseUrl.removeSuffix("/api/v1")}/media/track.mp3"]}""")
                        path.endsWith("/media/track.mp3") ->
                            MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/mpeg").setBody(okio.Buffer().write(fakeMp3Bytes))
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            val client = OkHttpClient()
            val t2i = com.ayra.ai.app.ai.studios.OpenGenerativeAiClient.generateOrEditImage(
                context = context,
                prompt = "golden lotus over misty lake",
                aspectRatio = "1:1",
                apiKeyOverride = "muapi-secret-test",
                baseUrlOverride = baseUrl,
                pollIntervalMs = 15L,
                httpClientOverride = client,
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected T2I success, got $t2i", t2i is com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess)
            val t2iOk = t2i as com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess
            assertEquals(com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_IMAGE_MODEL, t2iOk.modelUsed)
            assertTrue(t2iOk.file.exists())
            t2iOk.file.delete()

            val edit = com.ayra.ai.app.ai.studios.OpenGenerativeAiClient.generateOrEditImage(
                context = context,
                prompt = "convert into studio watercolor",
                attachedImageBase64 = b64,
                apiKeyOverride = "muapi-secret-test",
                baseUrlOverride = baseUrl,
                pollIntervalMs = 15L,
                httpClientOverride = client,
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected Img2Img success, got $edit", edit is com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess)
            val editOk = edit as com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess
            assertEquals(com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_IMAGE_EDIT_MODEL, editOk.modelUsed)
            editOk.file.delete()

            val vid = com.ayra.ai.app.ai.studios.OpenGenerativeAiClient.generateVideo(
                context = context,
                prompt = "camera flying through neon clouds",
                aspectRatio = "16:9",
                apiKeyOverride = "muapi-secret-test",
                baseUrlOverride = baseUrl,
                pollIntervalMs = 15L,
                httpClientOverride = client,
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected Video success, got $vid", vid is com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess)
            val vidOk = vid as com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess
            assertEquals(com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_VIDEO_T2V_MODEL, vidOk.modelUsed)
            assertTrue(vidOk.file.exists() && vidOk.file.length() >= 1024L)
            vidOk.file.delete()

            val audio = com.ayra.ai.app.ai.studios.OpenGenerativeAiClient.generateAudio(
                context = context,
                prompt = "cinematic ambient synthwave ost",
                durationSec = 10,
                apiKeyOverride = "muapi-secret-test",
                baseUrlOverride = baseUrl,
                pollIntervalMs = 15L,
                httpClientOverride = client,
                urlValidator = { UrlValidationResult(true) }
            )
            assertTrue("Expected Audio success, got $audio", audio is com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess)
            val audioOk = audio as com.ayra.ai.app.ai.studios.OpenGenAiResult.MediaSuccess
            assertEquals(com.ayra.ai.app.ai.providers.ModelCatalog.MUAPI_AUDIO_MODEL, audioOk.modelUsed)
            assertTrue(audioOk.file.exists() && audioOk.file.length() >= 1024L)
            audioOk.file.delete()

            val apiRequests = recordedAuth.filterNot { it.first.contains("/media/") }
            assertTrue("Every API call must send x-api-key header", apiRequests.all { it.second == "muapi-secret-test" })
            assertTrue("No API key may ever appear in query string", recordedAuth.none { it.first.contains("key=") })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun stereoAudioSynthesizerExportsValid44100StereoWavHeader() {
        val wavFile = com.ayra.ai.app.audio.AyraAudioSynthesizer.exportSynthToWav(
            context = context,
            title = "Monsoon Stereo Studio",
            chordsText = "Am - F - C - G",
            bpm = 112
        )
        try {
            assertTrue("WAV file must exist", wavFile.exists())
            assertTrue("Stereo WAV must be > 100 KB, was ${wavFile.length()}", wavFile.length() > 100_000L)
            val bytes = wavFile.readBytes()
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
            assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
            fun leShort(offset: Int): Int =
                (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
            fun leInt(offset: Int): Int =
                (bytes[offset].toInt() and 0xFF) or
                    ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 3].toInt() and 0xFF) shl 24)

            assertEquals(1, leShort(20)) // PCM
            assertEquals(2, leShort(22)) // Stereo channels
            assertEquals(44100, leInt(24)) // Sample rate
            assertEquals(16, leShort(34)) // Bits per sample
            assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
            val nonZeroPcm = (44 until minOf(bytes.size, 4096)).any { bytes[it].toInt() != 0 }
            assertTrue("PCM audio stream must contain non-silent synthesized waveform", nonZeroPcm)

            assertNotNull(com.ayra.ai.app.audio.AyraAudioSynthesizer.sanitizeLocalAudioFile(context, wavFile.absolutePath))
            assertNull(com.ayra.ai.app.audio.AyraAudioSynthesizer.sanitizeLocalAudioFile(context, "${context.filesDir}/../shared_prefs/secret.xml"))
            assertNull(com.ayra.ai.app.audio.AyraAudioSynthesizer.sanitizeLocalAudioFile(context, "/etc/passwd"))
        } finally {
            wavFile.delete()
        }
    }

    @Test
    fun vectorRasterizerSupportsExtendedCssNamedColorsAndUnsortedGradientStops() {
        val svg = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 240 240" width="240" height="240">
              <defs>
                <linearGradient id="sky" x1="0%" y1="0%" x2="0%" y2="100%">
                  <stop offset="100%" stop-color="orange"/>
                  <stop offset="0%" stop-color="navy"/>
                  <stop offset="50%" stop-color="coral"/>
                </linearGradient>
              </defs>
              <rect x="0" y="0" width="240" height="240" fill="url(#sky)"/>
              <circle cx="120" cy="95" r="44" fill="gold" stroke="#ffffffcc" stroke-width="4"/>
              <path d="M 0 180 Q 120 140 240 180 L 240 240 L 0 240 Z" fill="teal"/>
              <ellipse cx="120" cy="190" rx="50" ry="18" fill="skyblue" opacity="0.8"/>
            </svg>
        """.trimIndent()

        val png = AyraVectorRasterizer.rasterizeSvgToPng(context, svg, 240, 240)
        assertNotNull("Expected extended CSS color SVG to rasterize without crashing", png)
        val bmp = BitmapFactory.decodeFile(png!!.absolutePath)
        assertNotNull(bmp)
        assertEquals(240, bmp!!.width)
        assertEquals(240, bmp.height)
        bmp.recycle()
        png.delete()
    }

    @Test
    fun intentClassifierHandlesNaturalBengaliImageRequestsAndDownsamplesLargeBase64() {
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("একটা বাঘের ছবি"))
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("সুন্দর ফুলের ছবি দাও"))
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("ekta cat er chobi daw"))
        assertEquals(AyraToolIntent.IMAGE, AyraIntentClassifier.classifyIntent("sunset wallpaper"))
        assertEquals(AyraToolIntent.CHAT, AyraIntentClassifier.classifyIntent("ছবি কীভাবে তোলে?"))
        assertEquals(AyraToolIntent.CHAT, AyraIntentClassifier.classifyIntent("make a flowchart diagram"))

        assertNull(FirebaseAiEngine.decodeBase64ToBitmap(null))
        assertNull(FirebaseAiEngine.decodeBase64ToBitmap("   "))
        val sampleBytes = ByteArrayOutputStream().use { baos ->
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bmp.recycle()
            baos.toByteArray()
        }
        val decoded = FirebaseAiEngine.decodeBase64ToBitmap("data:image/png;base64," + Base64.encodeToString(sampleBytes, Base64.NO_WRAP))
        assertNotNull(decoded)
        assertEquals(64, decoded!!.width)
        decoded.recycle()
    }
}
