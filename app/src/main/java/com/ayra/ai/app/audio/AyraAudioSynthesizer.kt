package com.ayra.ai.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Real-time stereo studio synthesizer + confined AI audio file player.
 * Generates layered Electric Piano (Rhodes harmonics), detuned stereo String Pads,
 * walking Bass, Kick/Snare/Hi-Hat rhythm groove, and subtle stereo delay/reverb tailored to chords & BPM.
 */
object AyraAudioSynthesizer {

    private const val TAG = "AyraAudioSynthesizer"
    private const val SAMPLE_RATE = 44100

    private var audioTrack: AudioTrack? = null
    private var mediaPlayer: MediaPlayer? = null
    private var synthJob: Job? = null
    private var activeAudioManager: AudioManager? = null
    private var activeFocusRequest: AudioFocusRequest? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var activePlaybackListener: ((Boolean) -> Unit)? = null
    private val _activeTrackKey = MutableStateFlow<String?>(null)
    val activeTrackKeyFlow: StateFlow<String?> = _activeTrackKey.asStateFlow()
    private val scope = CoroutineScope(Dispatchers.Default)

    private fun notifyListener(listener: ((Boolean) -> Unit)?, playing: Boolean) {
        if (listener == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listener(playing)
        } else {
            mainHandler.post { listener(playing) }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            stop()
        }
    }

    private fun requestFocus(context: Context?) {
        val ctx = context ?: return
        val am = runCatching { ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull() ?: return
        activeAudioManager = am
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = activeFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                    .also { activeFocusRequest = it }
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }
    }

    private fun abandonFocus() {
        val am = activeAudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusListener)
            }
        }
    }

    private val noteFreqMap = mapOf(
        "C" to 261.63, "C#" to 277.18, "Db" to 277.18,
        "D" to 293.66, "D#" to 311.13, "Eb" to 311.13,
        "E" to 329.63,
        "F" to 349.23, "F#" to 369.99, "Gb" to 369.99,
        "G" to 392.00, "G#" to 415.30, "Ab" to 415.30,
        "A" to 440.00, "A#" to 466.16, "Bb" to 466.16,
        "B" to 493.88
    )

    private val defaultProgression = listOf("Am", "F", "C", "G")

    fun isPlaying(): Boolean =
        audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING ||
            runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)

    internal fun sanitizeLocalAudioFile(context: Context?, rawPath: String?): File? {
        if (context == null || rawPath.isNullOrBlank() || rawPath.contains('\u0000') || rawPath.contains("..")) {
            return null
        }
        return runCatching {
            val candidate = File(rawPath.trim()).canonicalFile
            val filesCanon = context.filesDir.canonicalPath
            val cacheCanon = context.cacheDir.canonicalPath
            val path = candidate.path
            val confined = path.startsWith("$filesCanon${File.separator}") ||
                path.startsWith("$cacheCanon${File.separator}")
            if (confined && candidate.exists() && candidate.isFile && candidate.length() > 512L) {
                candidate
            } else {
                null
            }
        }.getOrNull()
    }

    @JvmOverloads
    fun playAudioOrSynth(
        localAudioPath: String?,
        chordsText: String = "Am - F - C - G",
        bpm: Int = 110,
        context: Context? = null,
        trackKey: String? = localAudioPath ?: chordsText,
        onPlaybackStateChange: ((Boolean) -> Unit)? = null
    ) {
        val localFile = sanitizeLocalAudioFile(context, localAudioPath)
        if (localFile != null && context != null) {
            stop()
            requestFocus(context)
            activePlaybackListener = onPlaybackStateChange
            _activeTrackKey.value = trackKey
            try {
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    setDataSource(localFile.absolutePath)
                    setOnCompletionListener {
                        stop()
                    }
                    setOnErrorListener { _, _, _ ->
                        stop()
                        playSynthSong(chordsText, bpm, context, trackKey, onPlaybackStateChange)
                        true
                    }
                    prepare()
                    start()
                }
                mediaPlayer = player
                notifyListener(onPlaybackStateChange, true)
                return
            } catch (e: Exception) {
                Log.w(TAG, "MediaPlayer fallback to stereo synth: ${e.message}")
                stop()
            }
        }
        playSynthSong(
            chordsText = chordsText,
            bpm = bpm,
            context = context,
            trackKey = trackKey,
            onPlaybackStateChange = onPlaybackStateChange
        )
    }

    @JvmOverloads
    fun playSynthSong(
        chordsText: String = "Am - F - C - G",
        bpm: Int = 110,
        context: Context? = null,
        trackKey: String? = chordsText,
        onPlaybackStateChange: ((Boolean) -> Unit)? = null
    ) {
        stop()
        requestFocus(context)
        activePlaybackListener = onPlaybackStateChange
        _activeTrackKey.value = trackKey

        val parsedChords = parseChordProgression(chordsText).ifEmpty { defaultProgression }
        val clampedBpm = bpm.coerceIn(60, 170)
        val beatDurationSec = 60.0 / clampedBpm

        synthJob = scope.launch {
            val minBufSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBufSize.coerceAtLeast(16384))
                .build()

            audioTrack = track
            track.play()
            notifyListener(onPlaybackStateChange, true)

            try {
                val stepDurationSec = beatDurationSec * 0.5 // eighth notes
                val stepSamples = (SAMPLE_RATE * stepDurationSec).toInt().coerceAtLeast(2048)
                val stereoBuffer = ShortArray(stepSamples * 2)
                val totalSteps = 48
                val delayLen = (SAMPLE_RATE * 0.19).toInt().coerceAtLeast(1024)
                val delayL = DoubleArray(delayLen)
                val delayR = DoubleArray(delayLen)
                var delayIdx = 0

                for (step in 0 until totalSteps) {
                    if (!isActive) break

                    val chordIndex = (step / 4) % parsedChords.size
                    val triad = chordFrequencies(parsedChords[chordIndex])
                    renderStereoStepSamples(
                        step = step,
                        triad = triad,
                        stepSamples = stepSamples,
                        delayL = delayL,
                        delayR = delayR,
                        startDelayIdx = delayIdx
                    ) { frameIdx, leftPcm, rightPcm ->
                        stereoBuffer[frameIdx * 2] = leftPcm.toShort()
                        stereoBuffer[frameIdx * 2 + 1] = rightPcm.toShort()
                    }
                    delayIdx = (delayIdx + stepSamples) % delayLen
                    track.write(stereoBuffer, 0, stereoBuffer.size)
                }
            } catch (e: Exception) {
                Log.d(TAG, "Synth playback stopped: ${e.message}")
            } finally {
                runCatching {
                    track.stop()
                    track.release()
                }
                if (audioTrack === track) {
                    audioTrack = null
                    abandonFocus()
                    if (_activeTrackKey.value == trackKey) {
                        _activeTrackKey.value = null
                    }
                    val prev = activePlaybackListener
                    if (prev === onPlaybackStateChange) {
                        activePlaybackListener = null
                    }
                    notifyListener(onPlaybackStateChange, false)
                }
            }
        }
    }

    fun playSynthSong(onPlaybackStateChange: ((Boolean) -> Unit)? = null) {
        playSynthSong(chordsText = "Am - F - C - G", bpm = 110, context = null, onPlaybackStateChange = onPlaybackStateChange)
    }

    fun stop() {
        synthJob?.cancel()
        synthJob = null
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        runCatching {
            audioTrack?.stop()
            audioTrack?.release()
        }
        audioTrack = null
        abandonFocus()
        _activeTrackKey.value = null
        val prevListener = activePlaybackListener
        activePlaybackListener = null
        notifyListener(prevListener, false)
    }

    private inline fun renderStereoStepSamples(
        step: Int,
        triad: DoubleArray,
        stepSamples: Int,
        delayL: DoubleArray,
        delayR: DoubleArray,
        startDelayIdx: Int,
        onSamplePair: (frameIdx: Int, leftPcm: Int, rightPcm: Int) -> Unit
    ) {
        val arpeggioNote = triad[step % triad.size] * if (step % 4 == 3) 2.0 else 1.0
        val bassFreq = triad[0] * 0.5
        val thirdPad = triad[1]
        val fifthPad = triad[2]
        val leadOctave = if (step % 8 in listOf(2, 5, 7)) 2.0 else 1.5
        val leadNote = triad[(step * 2) % triad.size] * leadOctave
        val isKickStep = (step % 4 == 0) || (step % 8 == 6)
        val isSnareStep = (step % 4 == 2)
        val delayLen = delayL.size

        for (i in 0 until stepSamples) {
            val t = i.toDouble() / SAMPLE_RATE
            val norm = i.toDouble() / stepSamples
            val rhodesEnv = exp(-4.0 * norm) * (1.0 - exp(-95.0 * norm))
            val bellStrike = exp(-22.0 * norm)
            val padEnv = if (norm < 0.08) norm / 0.08 else 1.0 - 0.12 * norm
            val bassEnv = exp(-1.8 * norm)

            // Warm Fender Rhodes electric piano + harmonic bell
            val rhodes = 0.28 * (
                sin(2.0 * PI * arpeggioNote * t) +
                    0.32 * sin(4.0 * PI * arpeggioNote * t) +
                    0.12 * sin(6.0 * PI * arpeggioNote * t) * bellStrike
                ) * rhodesEnv
            val lead = 0.12 * (
                sin(2.0 * PI * leadNote * t) +
                    0.24 * sin(4.0 * PI * leadNote * t)
                ) * rhodesEnv

            // Lush detuned stereo string pad
            val padLeft = 0.16 * (
                sin(2.0 * PI * thirdPad * 0.9965 * t) +
                    sin(2.0 * PI * fifthPad * 1.003 * t)
                ) * padEnv
            val padRight = 0.16 * (
                sin(2.0 * PI * thirdPad * 1.0035 * t) +
                    sin(2.0 * PI * fifthPad * 0.997 * t)
                ) * padEnv

            // Warm sub/finger bass
            val bass = 0.24 * (
                sin(2.0 * PI * bassFreq * t) +
                    0.28 * sin(4.0 * PI * bassFreq * t)
                ) * bassEnv

            // Groove drums (kick pitch sweep, snappy deterministic snare burst, soft shaker hi-hat)
            val kick = if (isKickStep) {
                val kickEnv = exp(-18.0 * norm)
                val kickSweep = 52.0 + 78.0 * exp(-25.0 * norm)
                0.26 * sin(2.0 * PI * kickSweep * t) * kickEnv
            } else 0.0

            val hiHatNoise = sin(2.0 * PI * 6420.0 * t + i * 0.71) * sin(2.0 * PI * 9130.0 * t)
            val snare = if (isSnareStep) {
                val snEnv = exp(-16.0 * norm)
                (0.10 * sin(2.0 * PI * 195.0 * t) + 0.11 * hiHatNoise) * snEnv
            } else {
                0.03 * hiHatNoise * exp(-34.0 * norm)
            }

            val dryL = rhodes * 0.85 + lead * 1.1 + padLeft + bass + kick + snare
            val dryR = rhodes * 1.15 + lead * 0.9 + padRight + bass + kick + snare

            val dIdx = (startDelayIdx + i) % delayLen
            val wetL = dryL + 0.24 * delayR[dIdx]
            val wetR = dryR + 0.24 * delayL[dIdx]
            delayL[dIdx] = dryL * 0.45 + delayL[dIdx] * 0.30
            delayR[dIdx] = dryR * 0.45 + delayR[dIdx] * 0.30

            val masterL = tanh(wetL * 1.05).coerceIn(-0.98, 0.98)
            val masterR = tanh(wetR * 1.05).coerceIn(-0.98, 0.98)
            val pcmL = (masterL * Short.MAX_VALUE * 0.80).toInt()
            val pcmR = (masterR * Short.MAX_VALUE * 0.80).toInt()
            onSamplePair(i, pcmL, pcmR)
        }
    }

    internal fun parseChordProgression(chordsText: String): List<String> {
        val tokens = chordsText.split(Regex("[\\s,|\\-/]+"))
            .map { it.trim() }
            .filter { it.matches(Regex("^[A-G][#b]?(m|maj|min|dim|sus[24]?|7|m7|maj7)?$", RegexOption.IGNORE_CASE)) }
        return tokens.ifEmpty { defaultProgression }
    }

    private fun chordFrequencies(chord: String): DoubleArray {
        val clean = chord.trim()
        val rootKey = if (clean.length >= 2 && (clean[1] == '#' || clean[1] == 'b')) {
            clean.substring(0, 2).replaceFirstChar { it.uppercase() }
        } else {
            clean.take(1).uppercase()
        }
        val root = noteFreqMap[rootKey] ?: 261.63
        val isMinor = clean.contains("m", ignoreCase = true) && !clean.contains("maj", ignoreCase = true)
        val thirdRatio = if (isMinor) 1.189207 else 1.259921 // 3 or 4 semitones
        val fifthRatio = 1.498307 // 7 semitones
        return doubleArrayOf(root, root * thirdRatio, root * fifthRatio)
    }

    /**
     * Renders the studio stereo Electric Piano + String Pad + Bass + Drum arrangement
     * to a real 16-bit PCM 44.1 kHz stereo RIFF/WAVE file stored in filesDir/generated_audio/.
     */
    fun exportSynthToWav(
        context: Context,
        title: String,
        chordsText: String = "Am - F - C - G",
        bpm: Int = 110
    ): File {
        val parsedChords = parseChordProgression(chordsText).ifEmpty { defaultProgression }
        val clampedBpm = bpm.coerceIn(60, 170)
        val beatDurationSec = 60.0 / clampedBpm
        val stepDurationSec = beatDurationSec * 0.5
        val stepSamples = (SAMPLE_RATE * stepDurationSec).toInt().coerceAtLeast(2048)
        val totalSteps = 48
        val numChannels = 2
        val totalFrames = stepSamples * totalSteps
        val dataByteCount = totalFrames * numChannels * 2

        val dir = File(context.filesDir, "generated_audio").apply { if (!exists()) mkdirs() }
        val safeTitle = title.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "ayra_track" }
        val outFile = File(dir, "${safeTitle}_${System.currentTimeMillis()}.wav")

        java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(outFile))).use { dos ->
            fun writeLittleEndianInt(v: Int) {
                dos.writeByte(v and 0xFF)
                dos.writeByte((v shr 8) and 0xFF)
                dos.writeByte((v shr 16) and 0xFF)
                dos.writeByte((v shr 24) and 0xFF)
            }
            fun writeLittleEndianShort(v: Int) {
                dos.writeByte(v and 0xFF)
                dos.writeByte((v shr 8) and 0xFF)
            }

            // RIFF Header
            dos.writeBytes("RIFF")
            writeLittleEndianInt(36 + dataByteCount)
            dos.writeBytes("WAVE")
            // fmt chunk
            dos.writeBytes("fmt ")
            writeLittleEndianInt(16) // PCM chunk size
            writeLittleEndianShort(1) // PCM format
            writeLittleEndianShort(numChannels) // Stereo
            writeLittleEndianInt(SAMPLE_RATE)
            writeLittleEndianInt(SAMPLE_RATE * numChannels * 2) // Byte rate
            writeLittleEndianShort(numChannels * 2) // Block align (4 bytes/frame)
            writeLittleEndianShort(16) // Bits per sample
            // data chunk
            dos.writeBytes("data")
            writeLittleEndianInt(dataByteCount)

            val delayLen = (SAMPLE_RATE * 0.19).toInt().coerceAtLeast(1024)
            val delayL = DoubleArray(delayLen)
            val delayR = DoubleArray(delayLen)
            var delayIdx = 0

            for (step in 0 until totalSteps) {
                val chordIndex = (step / 4) % parsedChords.size
                val triad = chordFrequencies(parsedChords[chordIndex])
                renderStereoStepSamples(
                    step = step,
                    triad = triad,
                    stepSamples = stepSamples,
                    delayL = delayL,
                    delayR = delayR,
                    startDelayIdx = delayIdx
                ) { _, leftPcm, rightPcm ->
                    writeLittleEndianShort(leftPcm)
                    writeLittleEndianShort(rightPcm)
                }
                delayIdx = (delayIdx + stepSamples) % delayLen
            }
        }
        return outFile
    }
}

