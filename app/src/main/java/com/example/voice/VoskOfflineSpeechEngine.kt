package com.example.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import kotlin.math.log10
import kotlin.math.sqrt

private const val TAG = "VoskOfflineSpeech"
private const val SAMPLE_RATE_HZ = 16_000
private const val SILENCE_THRESHOLD_RMS_DB = 2.6f
private const val ENDPOINT_SILENCE_MS = 1_450L
private const val NO_SPEECH_TIMEOUT_MS = 7_500L

/**
 * Fully offline, real-time streaming Speech-to-Text engine powered by Vosk + Android AudioRecord.
 * Independent of Google cloud SpeechRecognizer and operates cleanly with zero internet access
 * once a Vosk language model directory has been downloaded via ModelDownloadManager.
 */
class VoskOfflineSpeechEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null
    private var cachedModelDir: String? = null
    private var cachedModel: Model? = null

    fun isListening(): Boolean = captureJob?.isActive == true

    @SuppressLint("MissingPermission")
    fun startListening(
        modelDirectory: File,
        onRmsDb: (Float) -> Unit,
        onPartial: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        stopListening(emitPending = false)

        if (!modelDirectory.exists() || !modelDirectory.isDirectory) {
            onError("Offline Vosk speech pack not downloaded. Open Model Manager to download an offline voice pack.")
            return
        }

        captureJob = scope.launch {
            var recorder: AudioRecord? = null
            var recognizer: Recognizer? = null
            try {
                val model = loadOrReuseModel(modelDirectory)
                recognizer = Recognizer(model, SAMPLE_RATE_HZ.toFloat())

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    audioRecord.release()
                    onError("Microphone hardware failed to initialize AudioRecord.")
                    return@launch
                }
                recorder = audioRecord
                audioRecord.startRecording()

                val buffer = ShortArray(2048)
                var hasHeardSpeech = false
                var lastSpeechTime = System.currentTimeMillis()
                val sessionStartTime = lastSpeechTime
                var lastPartialText = ""

                while (isActive) {
                    val read = audioRecord.read(buffer, 0, buffer.size)
                    if (read < 0) {
                        throw IllegalStateException("AudioRecord read error code: $read")
                    }
                    if (read == 0) continue

                    val rmsDb = computeNormalizedRmsDb(buffer, read)
                    onRmsDb(rmsDb)

                    val now = System.currentTimeMillis()
                    if (rmsDb >= SILENCE_THRESHOLD_RMS_DB) {
                        lastSpeechTime = now
                    }

                    val completedUtterance = recognizer.acceptWaveForm(buffer, read)
                    if (completedUtterance) {
                        val finalJson = recognizer.result
                        val parsed = extractJsonField(finalJson, "text")
                        if (parsed.isNotBlank()) {
                            onFinalResult(parsed)
                            return@launch
                        }
                    } else {
                        val partialJson = recognizer.partialResult
                        val partial = extractJsonField(partialJson, "partial")
                        if (partial.isNotBlank() && partial != lastPartialText) {
                            lastPartialText = partial
                            hasHeardSpeech = true
                            lastSpeechTime = now
                            onPartial(partial)
                        }
                    }

                    if (hasHeardSpeech && (now - lastSpeechTime) >= ENDPOINT_SILENCE_MS) {
                        val flushText = extractJsonField(recognizer.finalResult, "text")
                            .ifBlank { lastPartialText }
                        onFinalResult(flushText)
                        return@launch
                    } else if (!hasHeardSpeech && (now - sessionStartTime) >= NO_SPEECH_TIMEOUT_MS) {
                        onFinalResult("")
                        return@launch
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                onError("Microphone permission is required for offline speech recognition.")
            } catch (e: Throwable) {
                Log.e(TAG, "Offline Vosk capture error", e)
                onError(e.localizedMessage ?: "Offline voice recognition failed.")
            } finally {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                runCatching { recognizer?.close() }
            }
        }
    }

    fun stopListening(emitPending: Boolean = false) {
        captureJob?.cancel()
        captureJob = null
    }

    fun release() {
        stopListening()
        synchronized(this) {
            runCatching { cachedModel?.close() }
            cachedModel = null
            cachedModelDir = null
        }
    }

    @Synchronized
    private fun loadOrReuseModel(dir: File): Model {
        val path = dir.absolutePath
        val existing = cachedModel
        if (existing != null && cachedModelDir == path) {
            return existing
        }
        runCatching { existing?.close() }
        val loaded = Model(path)
        cachedModel = loaded
        cachedModelDir = path
        return loaded
    }

    private fun computeNormalizedRmsDb(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        val rms = sqrt(sum / count.toDouble()).coerceAtLeast(1.0)
        val db = (20.0 * log10(rms / 32768.0)).toFloat() // typically -65..0 dB
        // Map roughly -55dB..0dB -> 0f..12f to match VoiceConversationOverlay rmsDb scale
        return ((db + 55f) * 12f / 55f).coerceIn(0f, 12f)
    }

    companion object {
        internal fun extractJsonField(json: String?, field: String): String {
            if (json.isNullOrBlank()) return ""
            return runCatching {
                JSONObject(json).optString(field, "").trim()
            }.getOrDefault("")
        }
    }
}
