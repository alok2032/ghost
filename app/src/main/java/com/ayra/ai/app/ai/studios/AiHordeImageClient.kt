package com.ayra.ai.app.ai.studios

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.security.NetworkSecurityHelper
import com.ayra.ai.app.security.NetworkSecurityHelper.readBounded
import com.ayra.ai.app.security.UrlValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class AiHordeImageResult {
    data class Success(
        val file: File,
        val workerModel: String
    ) : AiHordeImageResult()

    data class Failure(
        val reason: String
    ) : AiHordeImageResult()
}

/**
 * Zero-Config Keyless Public Diffusion Image Generator powered by AI Horde (https://aihorde.net/api/v2).
 * Uses the official anonymous community key ("0000000000") with bounded SSRF-safe HTTPS downloads
 * and bitmap verification so users can generate real raster AI photos out-of-the-box without API keys.
 */
object AiHordeImageClient {

    private const val DEFAULT_BASE_URL = "https://aihorde.net/api/v2"
    private const val ANONYMOUS_API_KEY = "0000000000"
    private const val CLIENT_AGENT = "AyraAI-Android:3.0:app"

    private val client: OkHttpClient by lazy {
        ExternalAiProviders.sharedFastWebClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(26, TimeUnit.SECONDS)
            .build()
    }

    @JvmOverloads
    suspend fun generateImage(
        context: Context,
        prompt: String,
        aspectRatio: String = "1:1",
        maxWaitMs: Long = 55_000L,
        pollIntervalMs: Long = 2_000L,
        baseUrlOverride: String? = null,
        httpClientOverride: OkHttpClient? = null,
        urlValidator: (String) -> UrlValidationResult = { NetworkSecurityHelper.validatePublicHttpsUrl(it) },
        attachedImageBase64: String? = null
    ): AiHordeImageResult = withContext(Dispatchers.IO) {
        val activeClient = httpClientOverride ?: client
        val baseUrl = (baseUrlOverride ?: DEFAULT_BASE_URL).trimEnd('/')
        val allowTestHttp = !baseUrlOverride.isNullOrBlank() &&
            (baseUrl.startsWith("http://127.0.0.1") || baseUrl.startsWith("http://localhost"))

        val (width, height) = when (aspectRatio.trim()) {
            "16:9" -> 704 to 384
            "9:16" -> 384 to 704
            else -> 576 to 576
        }

        val validSourceImageB64 = attachedImageBase64
            ?.substringAfter("base64,", attachedImageBase64)
            ?.trim()
            ?.takeIf { b64 ->
                b64.isNotBlank() && runCatching {
                    val decoded = Base64.decode(b64, Base64.DEFAULT)
                    decoded.isNotEmpty() && BitmapFactory.decodeByteArray(decoded, 0, decoded.size) != null
                }.getOrDefault(false)
            }

        val styledPrompt = if (prompt.contains("###")) {
            prompt.take(900)
        } else {
            val neg = "blurry, low quality, distorted, deformed, ugly, bad anatomy, watermark, signature, cropped"
            "${prompt.take(780)} ### $neg"
        }

        val submitBody = JSONObject().apply {
            put("prompt", styledPrompt)
            put(
                "params",
                JSONObject().apply {
                    put("sampler_name", "k_euler_a")
                    put("cfg_scale", 7.5)
                    put("steps", 20)
                    put("width", width)
                    put("height", height)
                    put("n", 1)
                    put("karras", true)
                    if (!validSourceImageB64.isNullOrBlank()) {
                        put("denoising_strength", 0.62)
                    }
                }
            )
            if (!validSourceImageB64.isNullOrBlank()) {
                put("source_image", validSourceImageB64)
                put("source_processing", "img2img")
            }
            put("nsfw", false)
            put("censor_nsfw", true)
            put("trusted_workers", false)
            put("slow_workers", true)
            put("r2", true)
            put("shared", false)
        }.toString()

        val submitUrl = "$baseUrl/generate/async"
        val submitReq = Request.Builder()
            .url(submitUrl)
            .addHeader("Content-Type", "application/json")
            .addHeader("apikey", ANONYMOUS_API_KEY)
            .addHeader("Client-Agent", CLIENT_AGENT)
            .post(submitBody.toRequestBody("application/json".toMediaType()))
            .build()

        val jobId: String
        try {
            executeChecked(activeClient, submitReq, allowTestHttp, urlValidator).use { resp ->
                val raw = resp.readBounded()
                if (!resp.isSuccessful) {
                    val msg = runCatching { JSONObject(raw).optString("message") }.getOrNull().orEmpty()
                    return@withContext AiHordeImageResult.Failure(
                        "AI Horde queue rejected request (HTTP ${resp.code}${if (msg.isNotBlank()) ": $msg" else ""})"
                    )
                }
                val json = JSONObject(raw)
                jobId = json.optString("id", "").trim()
                if (jobId.isBlank()) {
                    return@withContext AiHordeImageResult.Failure("AI Horde returned empty job ID.")
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return@withContext AiHordeImageResult.Failure("AI Horde unreachable: ${e.message ?: "Network error"}")
        }

        val startMs = System.currentTimeMillis()
        val deadline = startMs + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            delay(pollIntervalMs)
            try {
                val statusReq = Request.Builder()
                    .url("$baseUrl/generate/status/$jobId")
                    .addHeader("Client-Agent", CLIENT_AGENT)
                    .get()
                    .build()

                executeChecked(activeClient, statusReq, allowTestHttp, urlValidator).use { statusResp ->
                    if (!statusResp.isSuccessful) {
                        if (statusResp.code in setOf(404, 410)) {
                            return@withContext AiHordeImageResult.Failure("AI Horde job expired (HTTP ${statusResp.code}).")
                        }
                    } else {
                        val statusJson = JSONObject(statusResp.readBounded())
                        val faulted = statusJson.optBoolean("faulted", false)
                        if (faulted) {
                            return@withContext AiHordeImageResult.Failure("AI Horde worker faulted while rendering image.")
                        }
                        if (!statusJson.optBoolean("is_possible", true)) {
                            return@withContext AiHordeImageResult.Failure("AI Horde has no active workers matching this image request right now.")
                        }
                        val done = statusJson.optBoolean("done", false)
                        val elapsedMs = System.currentTimeMillis() - startMs
                        val queuePos = statusJson.optInt("queue_position", 0)
                        val estWaitSec = statusJson.optInt("wait_time", 0)
                        if (!done && elapsedMs >= 10_000L && queuePos > 45 && estWaitSec > 240) {
                            return@withContext AiHordeImageResult.Failure("AI Horde community queue congested (position #$queuePos, est ${estWaitSec}s).")
                        }
                        val generations: JSONArray? = statusJson.optJSONArray("generations")
                        if (done && generations != null && generations.length() > 0) {
                            val first = generations.getJSONObject(0)
                            val imgPayload = first.optString("img", "").trim()
                            val modelName = first.optString("model", "SDXL / Community Diffusion")
                                .ifBlank { "Community Diffusion" }
                            if (imgPayload.isBlank()) {
                                return@withContext AiHordeImageResult.Failure("AI Horde completed with empty image output.")
                            }
                            val saved = persistHordeOutputToFile(
                                context = context,
                                imgPayload = imgPayload,
                                activeClient = activeClient,
                                allowTestHttp = allowTestHttp,
                                urlValidator = urlValidator
                            )
                            return@withContext if (saved != null) {
                                AiHordeImageResult.Success(file = saved, workerModel = modelName)
                            } else {
                                AiHordeImageResult.Failure("AI Horde image payload could not be decoded cleanly.")
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                // Transient poll failure; keep polling until deadline unless cancelled
                android.util.Log.d("AiHordeImageClient", "Poll attempt error: ${e.message}")
            }
        }

        AiHordeImageResult.Failure("AI Horde community GPU queue busy (timed out after ${maxWaitMs / 1000}s).")
    }

    private fun executeChecked(
        client: OkHttpClient,
        request: Request,
        allowTestHttp: Boolean,
        urlValidator: (String) -> UrlValidationResult
    ): okhttp3.Response {
        return if (allowTestHttp) {
            client.newCall(request).execute()
        } else {
            NetworkSecurityHelper.executePublicHttpsWithValidatedRedirects(
                client = client,
                initialRequest = request,
                urlValidator = urlValidator
            )
        }
    }

    private fun persistHordeOutputToFile(
        context: Context,
        imgPayload: String,
        activeClient: OkHttpClient,
        allowTestHttp: Boolean,
        urlValidator: (String) -> UrlValidationResult
    ): File? {
        val outDir = File(context.filesDir, "generated_images").apply { if (!exists()) mkdirs() }
        val outFile = File(outDir, "ayra_horde_${System.currentTimeMillis()}.png")

        return try {
            if (imgPayload.startsWith("https://", ignoreCase = true) ||
                (allowTestHttp && imgPayload.startsWith("http://", ignoreCase = true))
            ) {
                val dlReq = Request.Builder().url(imgPayload).get().build()
                executeChecked(activeClient, dlReq, allowTestHttp, urlValidator).use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("Image download returned HTTP ${resp.code}")
                    }
                    NetworkSecurityHelper.copyBoundedToFile(
                        response = resp,
                        destFile = outFile,
                        maxBytes = NetworkSecurityHelper.DEFAULT_MAX_MEDIA_BYTES
                    )
                }
            } else {
                val cleanB64 = imgPayload.substringAfter("base64,", imgPayload)
                val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
                if (bytes.isEmpty()) return null
                FileOutputStream(outFile).use { fos -> fos.write(bytes) }
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(outFile.absolutePath, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                outFile
            } else {
                outFile.delete()
                null
            }
        } catch (ce: CancellationException) {
            outFile.delete()
            throw ce
        } catch (e: Exception) {
            outFile.delete()
            null
        }
    }
}
