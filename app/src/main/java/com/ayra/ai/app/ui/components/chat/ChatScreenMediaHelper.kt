package com.ayra.ai.app.ui.components.chat

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.FileProvider
import com.ayra.ai.app.ai.FirebaseAiEngine
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.ai.rag.DocumentRagEngine
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatDatabase
import com.ayra.ai.app.data.StorageHelper
import com.ayra.ai.app.security.AndroidHardeningHelper
import com.ayra.ai.app.voice.UserSentiment
import com.ayra.ai.app.voice.VoiceAssistantManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

internal data class ProcessedDocumentAttachment(
    val name: String,
    val extractedText: String,
    val firstPageBase64: String?
)

internal object ChatScreenMediaHelper {

    val SUPPORTED_DOCUMENT_MIME_TYPES = arrayOf(
        "application/pdf",
        "text/*",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/json"
    )

    fun shouldShowContactsBanner(
        context: Context,
        pendingAction: com.ayra.ai.app.automation.ProposedAction?
    ): Boolean {
        val unresolved = when (pendingAction) {
            is com.ayra.ai.app.automation.ProposedAction.DirectCall -> pendingAction.phoneNumber.none { it.isDigit() }
            is com.ayra.ai.app.automation.ProposedAction.SendSms -> pendingAction.phoneNumber.none { it.isDigit() }
            else -> false
        }
        return unresolved &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun permissionRationaleFor(permission: String): Triple<String, String, String> = when (permission) {
        Manifest.permission.RECORD_AUDIO -> Triple(
            "Microphone Access for Voice AI",
            "Ayra AI uses the microphone only when you tap voice input or enable hands-free wake word, to transcribe speech locally or with your chosen AI provider.",
            "Allow Microphone"
        )
        Manifest.permission.CAMERA -> Triple(
            "Camera Access for Visual Capture",
            "Ayra AI needs the camera only when you choose 'Take Photo with Camera' so you can capture an image for vision Q&A.",
            "Allow Camera"
        )
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION -> Triple(
            "Location Access for GPS Queries",
            "Ayra AI reads your approximate or precise device location only when you request coordinates, local directions, or weather.",
            "Allow Location"
        )
        Manifest.permission.READ_CONTACTS -> Triple(
            "Contacts Access for Name Lookup",
            "Ayra AI only reads Contacts when you ask to call or message someone by name so it can look up their phone number before opening your dialer or SMS app.",
            "Allow Contacts"
        )
        Manifest.permission.POST_NOTIFICATIONS -> Triple(
            "Notification Alerts for Scheduled Reminders",
            "Ayra AI uses notification permission only when you schedule a reminder or timed task so it can alert you at the scheduled time.",
            "Allow Notifications"
        )
        else -> Triple(
            "Permission Required",
            "Ayra AI requests this permission only for the specific feature you tapped.",
            "Continue"
        )
    }

    fun createCameraCaptureUri(context: Context): Result<Uri> = runCatching {
        val exportsDir = File(context.cacheDir, "exports").apply { if (!exists()) mkdirs() }
        val photoFile = File(exportsDir, "camera_capture_${System.currentTimeMillis()}.jpg")
        FileProvider.getUriForFile(context, "com.ayra.ai.app.fileprovider", photoFile)
    }

    fun launchCameraCapture(
        context: Context,
        onUriCreated: (Uri) -> Unit,
        onLaunchCamera: (Uri) -> Unit
    ) {
        createCameraCaptureUri(context)
            .onSuccess { uri ->
                onUriCreated(uri)
                runCatching { onLaunchCamera(uri) }.onFailure { err ->
                    android.widget.Toast.makeText(
                        context,
                        "No camera app available: ${err.localizedMessage ?: "Unavailable"}",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .onFailure { e ->
                android.widget.Toast.makeText(
                    context,
                    "Camera launch failed: ${e.localizedMessage ?: "Unknown error"}",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
    }

    fun saveAttachmentImageToVault(context: Context, uri: Uri, prefix: String): Uri {
        return StorageHelper.saveMediaToInternalStorage(context, uri, prefix)?.let { Uri.fromFile(it) } ?: uri
    }

    fun saveCapturedCameraPhoto(context: Context, captureUri: Uri): Uri {
        val storedUri = saveAttachmentImageToVault(context, captureUri, "cam_img")
        val lastSeg = captureUri.lastPathSegment
        if (!lastSeg.isNullOrBlank()) {
            val exportsDir = File(context.cacheDir, "exports")
            val candidate = File(exportsDir, File(lastSeg).name)
            if (candidate.exists() && storedUri != captureUri) {
                AndroidHardeningHelper.secureWipeFile(candidate)
            }
        }
        return storedUri
    }

    suspend fun processSelectedDocument(
        context: Context,
        uri: Uri,
        db: ChatDatabase
    ): ProcessedDocumentAttachment {
        return try {
            var name = "Document"
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx != -1 && cursor.moveToFirst()) name = cursor.getString(idx) ?: "Document"
            }
            val extracted = StorageHelper.extractTextFromDocument(context, uri, name)
            val pdfBase64 = if (name.endsWith(".pdf", ignoreCase = true)) {
                StorageHelper.renderPdfFirstPageToBase64(context, uri)
            } else {
                null
            }
            StorageHelper.saveMediaToInternalStorage(context, uri, name)
            if (extracted.isNotBlank()) {
                runCatching {
                    DocumentRagEngine(db.knowledgeDocumentDao(), context).ingestDocument(
                        title = name,
                        mimeType = context.contentResolver.getType(uri) ?: "text/plain",
                        rawText = extracted,
                        sourceUri = uri.toString()
                    )
                }
            }
            ProcessedDocumentAttachment(name = name, extractedText = extracted, firstPageBase64 = pdfBase64)
        } catch (_: Exception) {
            ProcessedDocumentAttachment(
                name = "Uploaded File",
                extractedText = "Document attached for analysis: ${uri.lastPathSegment}",
                firstPageBase64 = null
            )
        }
    }

    suspend fun transcribeRecordedAudio(
        firebaseAiEngine: FirebaseAiEngine,
        externalAiProviders: ExternalAiProviders,
        recordedFile: File
    ): Result<String> {
        var res = firebaseAiEngine.transcribeAudioFile(recordedFile)
        if (res.isFailure) {
            val whisperText = externalAiProviders.transcribeAudioOpenAiCompatible(recordedFile)
            if (whisperText.isNotBlank()) res = Result.success(whisperText)
        }
        runCatching { recordedFile.delete() }
        return res
    }

    fun resolvePendingContact(
        context: Context,
        current: com.ayra.ai.app.automation.ProposedAction?
    ): Pair<com.ayra.ai.app.automation.ProposedAction?, String> = when (current) {
        is com.ayra.ai.app.automation.ProposedAction.DirectCall -> {
            val resolved = com.ayra.ai.app.automation.ContactResolver.resolveContact(context, current.displayName)
            if (resolved != null) {
                current.copy(displayName = resolved.name, phoneNumber = resolved.phoneNumber) to "Contact resolved: ${resolved.name}"
            } else {
                null to "Contacts allowed, but no match found for '${current.displayName}'."
            }
        }
        is com.ayra.ai.app.automation.ProposedAction.SendSms -> {
            val resolved = com.ayra.ai.app.automation.ContactResolver.resolveContact(context, current.recipient)
            if (resolved != null) {
                current.copy(recipient = resolved.name, phoneNumber = resolved.phoneNumber) to "Contact resolved: ${resolved.name}"
            } else {
                null to "Contacts allowed, but no match found for '${current.recipient}'."
            }
        }
        else -> null to "Contacts permission granted."
    }

    fun loadAttachmentBase64(
        context: Context,
        attachedUriStr: String?,
        docBase64Image: String?
    ): String? {
        if (!attachedUriStr.isNullOrBlank()) {
            return runCatching {
                val rawBytes = StorageHelper.openReadableAttachmentStream(context, attachedUriStr)?.use { stream ->
                    com.ayra.ai.app.data.DocumentParsers.readBoundedStream(
                        stream,
                        25 * 1024 * 1024,
                        "Attachment image"
                    )
                } ?: return@runCatching null
                val compressed = compressImageBytesForVision(rawBytes)
                android.util.Base64.encodeToString(compressed, android.util.Base64.NO_WRAP)
            }.onFailure { err ->
                Log.w("ChatScreenMediaHelper", "Failed loading attachment Base64: ${err.message}")
            }.getOrNull()
        }
        return docBase64Image?.takeIf { it.isNotBlank() }
    }

    internal fun compressImageBytesForVision(rawBytes: ByteArray, maxDimensionPx: Int = 1600): ByteArray {
        if (rawBytes.isEmpty()) return rawBytes
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
            // Non-raster or synthetic unit-test fixture bytes: enforce safe payload cap
            return if (rawBytes.size <= 2_000_000) rawBytes else rawBytes.copyOf(2_000_000)
        }

        var sampleSize = 1
        while ((boundsOpts.outWidth / sampleSize) > maxDimensionPx * 2 ||
            (boundsOpts.outHeight / sampleSize) > maxDimensionPx * 2
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: return if (rawBytes.size <= 2_000_000) rawBytes else rawBytes.copyOf(2_000_000)

        var workingBitmap = decoded
        try {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(rawBytes))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val rotationDegrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (rotationDegrees != 0f) {
                val matrix = Matrix().apply { postRotate(rotationDegrees) }
                val rotated = Bitmap.createBitmap(workingBitmap, 0, 0, workingBitmap.width, workingBitmap.height, matrix, true)
                if (rotated !== workingBitmap) {
                    workingBitmap.recycle()
                    workingBitmap = rotated
                }
            }

            val maxSide = maxOf(workingBitmap.width, workingBitmap.height)
            if (maxSide > maxDimensionPx) {
                val scale = maxDimensionPx.toFloat() / maxSide.toFloat()
                val targetW = (workingBitmap.width * scale).toInt().coerceAtLeast(1)
                val targetH = (workingBitmap.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(workingBitmap, targetW, targetH, true)
                if (scaled !== workingBitmap) {
                    workingBitmap.recycle()
                    workingBitmap = scaled
                }
            }

            val out = ByteArrayOutputStream()
            workingBitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            var result = out.toByteArray()
            if (result.size > 1_200_000) {
                out.reset()
                workingBitmap.compress(Bitmap.CompressFormat.JPEG, 70, out)
                result = out.toByteArray()
            }
            return result
        } finally {
            if (!workingBitmap.isRecycled) workingBitmap.recycle()
        }
    }

    fun speakIfAutoEnabled(
        context: Context,
        voiceManager: VoiceAssistantManager,
        text: String,
        sentiment: UserSentiment
    ) {
        if (AyraPreferences.isAutoSpeakEnabled(context) || voiceManager.isAlwaysOnWakeWordEnabled) {
            voiceManager.speak(text, overrideSentiment = sentiment)
        }
    }
}
