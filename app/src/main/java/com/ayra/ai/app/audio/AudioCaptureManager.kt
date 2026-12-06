package com.ayra.ai.app.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Manages real microphone audio capture (AAC/M4A) for Gemini multimodal audio transcription
 * and hands-free voice queries, keeping recorded clips compact (<20 MB).
 */
class AudioCaptureManager(
    private val context: Context,
    private val onMaxLimitReached: ((File?) -> Unit)? = null
) {

    companion object {
        const val MAX_RECORDING_BYTES = 19L * 1024L * 1024L
        const val MAX_RECORDING_SECONDS = 600
    }

    private val recorderLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var meterJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _amplitudeLevel = MutableStateFlow(0f)
    val amplitudeLevel: StateFlow<Float> = _amplitudeLevel.asStateFlow()

    private val _elapsedSeconds = MutableStateFlow(0)
    val elapsedSeconds: StateFlow<Int> = _elapsedSeconds.asStateFlow()

    fun startRecording(): Result<File> {
        synchronized(recorderLock) {
            if (_isRecording.value) {
                return Result.failure(IllegalStateException("Recording is already in progress."))
            }
            return runCatching {
                val dir = File(context.applicationContext.cacheDir, "voice_notes").apply {
                    if (!exists()) mkdirs()
                }
                val file = File(dir, "ayra_voice_${System.currentTimeMillis()}.m4a")
                val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(context.applicationContext)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                recorder = mediaRecorder
                outputFile = file

                mediaRecorder.apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(16_000)
                    setAudioEncodingBitRate(64_000)
                    setOutputFile(file.absolutePath)
                    prepare()
                    start()
                }

                _isRecording.value = true
                _elapsedSeconds.value = 0

                meterJob?.cancel()
                meterJob = scope.launch {
                    val startedAt = System.currentTimeMillis()
                    while (isActive && _isRecording.value) {
                        var limitHit = false
                        synchronized(recorderLock) {
                            val activeRec = recorder
                            if (activeRec != null && _isRecording.value) {
                                val amp = runCatching { activeRec.maxAmplitude }.getOrDefault(0)
                                _amplitudeLevel.value = (amp / 32767f).coerceIn(0f, 1f)
                                val elapsed = ((System.currentTimeMillis() - startedAt) / 1000L).toInt()
                                _elapsedSeconds.value = elapsed
                                val curBytes = outputFile?.length() ?: 0L
                                if (elapsed >= MAX_RECORDING_SECONDS || curBytes >= MAX_RECORDING_BYTES) {
                                    limitHit = true
                                }
                            }
                        }
                        if (limitHit) {
                            val finishedFile = stopRecording()
                            onMaxLimitReached?.let { cb -> mainHandler.post { cb(finishedFile) } }
                            break
                        }
                        delay(120L)
                    }
                }

                file
            }.onFailure {
                val failedFile = outputFile
                cleanupRecorderLocked()
                runCatching { failedFile?.delete() }
            }
        }
    }

    fun stopRecording(): File? {
        synchronized(recorderLock) {
            val file = outputFile
            if (!_isRecording.value) {
                cleanupRecorderLocked()
                runCatching { file?.delete() }
                return null
            }
            runCatching {
                recorder?.stop()
            }
            cleanupRecorderLocked()
            return file?.takeIf { it.exists() && it.length() > 0L }
        }
    }

    fun cancelRecording() {
        synchronized(recorderLock) {
            val file = outputFile
            runCatching {
                recorder?.stop()
            }
            cleanupRecorderLocked()
            runCatching { file?.delete() }
        }
    }

    fun destroy() {
        cancelRecording()
        scope.cancel()
    }

    private fun cleanupRecorderLocked() {
        meterJob?.cancel()
        meterJob = null
        runCatching { recorder?.release() }
        recorder = null
        outputFile = null
        _isRecording.value = false
        _amplitudeLevel.value = 0f
    }
}
