package com.safin.sidekick.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.safin.sidekick.data.PairingConfig
import com.safin.sidekick.data.SideKickJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * True silent "Hey Google"-style wake word listener using raw Android AudioRecord.
 * Never calls SpeechRecognizer in a loop — ZERO system mic beeps!
 * Sends short VAD-triggered speech bursts silently to PC faster-whisper (/api/voice/wake-check)
 * or Groq Whisper fallback when offline from PC.
 */
class SilentWakeWordDetector(
    private val baseUrlProvider: () -> String,
    private val configProvider: () -> PairingConfig,
    private val pcOnlineProvider: () -> Boolean,
    private val onWakeTriggered: (inlineCommand: String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var paused = false
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        paused = false
        job = scope.launch { runLoop() }
    }

    fun pause() {
        paused = true
    }

    fun resume() {
        paused = false
    }

    fun stop() {
        paused = true
        job?.cancel()
        job = null
    }

    @SuppressLint("MissingPermission")
    private suspend fun runLoop() {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRate / 2)
        val chunkSamples = sampleRate / 4 // 250ms chunks
        val chunkBytes = ByteArray(chunkSamples * 2)

        while (scope.isActive) {
            if (paused) {
                delay(250L)
                continue
            }
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    delay(1200L)
                    continue
                }
                recorder.startRecording()
                val pcmOut = ByteArrayOutputStream()
                var inSpeech = false
                var silentChunks = 0
                var speechChunks = 0
                var noiseFloor = 550.0
                var calCount = 0

                while (scope.isActive && !paused) {
                    val read = recorder.read(chunkBytes, 0, chunkBytes.size)
                    if (read <= 0) {
                        delay(40L)
                        continue
                    }
                    val rms = computeRms(chunkBytes, read)
                    if (calCount < 2) {
                        calCount++
                        noiseFloor = (noiseFloor * 0.5 + rms * 0.5).coerceAtLeast(450.0)
                        continue
                    }
                    val threshold = (noiseFloor * 2.5).coerceIn(750.0, 2600.0)
                    if (!inSpeech) {
                        if (rms > threshold) {
                            inSpeech = true
                            silentChunks = 0
                            speechChunks = 1
                            pcmOut.reset()
                            pcmOut.write(chunkBytes, 0, read)
                        } else {
                            // Slowly track ambient noise floor
                            noiseFloor = (noiseFloor * 0.94 + rms * 0.06).coerceIn(350.0, 1200.0)
                        }
                    } else {
                        pcmOut.write(chunkBytes, 0, read)
                        speechChunks++
                        if (rms < threshold * 0.72) silentChunks++ else silentChunks = 0
                        if (silentChunks >= 2 || speechChunks >= 9) {
                            val pcm = pcmOut.toByteArray()
                            pcmOut.reset()
                            inSpeech = false
                            if (speechChunks >= 2) {
                                val wav = wrapWav(pcm, sampleRate)
                                val hit = checkWakeSilent(wav)
                                if (hit != null && !paused) {
                                    paused = true
                                    onWakeTriggered(hit)
                                    delay(1600L)
                                    break
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                delay(800L)
            } finally {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
            }
        }
    }

    private fun computeRms(bytes: ByteArray, length: Int): Double {
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 1 < length) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            sum += sample * sample
            count++
            i += 2
        }
        return if (count == 0) 0.0 else sqrt(sum / count)
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        val byteRate = sampleRate * 2
        header.put("RIFF".toByteArray())
        header.putInt(36 + pcm.size)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // Mono
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(2) // block align
        header.putShort(16) // bits per sample
        header.put("data".toByteArray())
        header.putInt(pcm.size)
        return header.array() + pcm
    }

    /** Returns inline command (possibly empty string "") if wake word matched, or null if not matched. */
    private fun checkWakeSilent(wav: ByteArray): String? {
        val cfg = configProvider()
        // 1. Prefer local PC faster-whisper (zero cost, ~120ms, completely silent)
        if (pcOnlineProvider() && cfg.isPaired) {
            val res = runCatching {
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("file", "wake.wav", wav.toRequestBody("audio/wav".toMediaType()))
                    .build()
                val req = Request.Builder()
                    .url("${baseUrlProvider()}/api/voice/wake-check")
                    .addHeader("Authorization", "Bearer ${cfg.token}")
                    .post(body)
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val obj = SideKickJson.parseToJsonElement(resp.body?.string() ?: return@use null).jsonObject
                    val matched = obj["matched"]?.jsonPrimitive?.booleanOrNull ?: false
                    if (matched) obj["command"]?.jsonPrimitive?.contentOrNull.orEmpty() else null
                }
            }.getOrNull()
            if (res != null) return res
        }

        // 2. Fallback: Groq Whisper API if configured (also silent)
        if (cfg.cloud2ApiKey.isNotBlank() && cfg.cloud2Endpoint.contains("groq.com")) {
            val heard = runCatching {
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("model", "whisper-large-v3-turbo")
                    .addFormDataPart("language", "en")
                    .addFormDataPart("file", "wake.wav", wav.toRequestBody("audio/wav".toMediaType()))
                    .build()
                val req = Request.Builder()
                    .url("${cfg.cloud2Endpoint.trimEnd('/')}/audio/transcriptions")
                    .addHeader("Authorization", "Bearer ${cfg.cloud2ApiKey}")
                    .post(body)
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use ""
                    val obj = SideKickJson.parseToJsonElement(resp.body?.string() ?: return@use "").jsonObject
                    obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }
            }.getOrDefault("")
            val low = heard.lowercase()
            for (p in listOf("hey sidekick", "hey side kick", "sidekick", "side kick")) {
                if (low.contains(p)) {
                    val idx = low.indexOf(p) + p.length
                    return heard.substring(idx).trim(' ', ',', '.', ':', ';', '!', '?')
                }
            }
        }
        return null
    }
}
