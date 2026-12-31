package com.safin.sidekick.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.safin.sidekick.data.PairingConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

data class LocalModelSpec(
    val id: String,
    val name: String,
    val filename: String,
    val sizeLabel: String,
    val ramHint: String,
    val url: String
)

object LocalLlmManager {
    val CATALOG = listOf(
        LocalModelSpec(
            id = "qwen25-0.5b",
            name = "Qwen 2.5 0.5B Instruct",
            filename = "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            sizeLabel = "~550 MB",
            ramHint = "4 GB+ RAM",
            url = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
        ),
        LocalModelSpec(
            id = "qwen25-1.5b",
            name = "Qwen 2.5 1.5B Instruct",
            filename = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            sizeLabel = "~1.6 GB",
            ramHint = "6 GB+ RAM",
            url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
        )
    )

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loadedPath: String? = null
    private var engine: LlmInference? = null
    private var idleUnloadJob: Job? = null

    fun modelsDir(context: Context): File =
        File(context.filesDir, "models").apply { mkdirs() }

    fun listInstalled(context: Context): List<File> =
        modelsDir(context)
            .listFiles { f -> f.isFile && (f.name.endsWith(".task") || f.name.endsWith(".litertlm")) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun deleteModel(file: File): Boolean {
        if (file.absolutePath == loadedPath) unload()
        return runCatching { file.delete() }.getOrDefault(false)
    }

    suspend fun importFromUri(context: Context, uri: Uri): File? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            var name = "imported_model_${System.currentTimeMillis()}.task"
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
            }
            val dest = File(modelsDir(context), name)
            resolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output, bufferSize = 32 * 1024) }
            } ?: return@runCatching null
            dest
        }.getOrNull()
    }

    suspend fun downloadModel(
        context: Context,
        config: PairingConfig,
        spec: LocalModelSpec,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dest = File(modelsDir(context), spec.filename)
            val part = File(modelsDir(context), "${spec.filename}.part")

            // 1. Prefer fast PC LAN mirror when paired (much faster than Hugging Face on mobile Wi-Fi).
            val lanUrl = if (config.isPaired) {
                "http://${config.host}:${config.port}/api/models/download/${spec.filename}?token=${config.token}"
            } else null

            var downloadedFromLan = false
            if (lanUrl != null) {
                runCatching {
                    downloadClient.newCall(Request.Builder().url(lanUrl).get().build()).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body ?: error("Empty LAN body")
                            val total = body.contentLength()
                            var written = 0L
                            part.outputStream().use { out ->
                                val buf = ByteArray(256 * 1024)
                                body.byteStream().use { input ->
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        written += n
                                        val pct = if (total > 0) (written.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                        onProgress(pct, "LAN Fast: ${written / (1024 * 1024)} / ${if (total > 0) total / (1024 * 1024) else "?"} MB")
                                    }
                                }
                            }
                            downloadedFromLan = true
                        }
                    }
                }
            }

            if (!downloadedFromLan) {
                val existing = if (part.exists()) part.length() else 0L
                val reqBuilder = Request.Builder().url(spec.url)
                if (existing > 0L) reqBuilder.addHeader("Range", "bytes=$existing-")

                downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 416) {
                        error("Download failed (HTTP ${resp.code})")
                    }
                    val append = resp.code == 206 && existing > 0L
                    val body = resp.body ?: error("Empty response body")
                    val total = if (append) existing + body.contentLength() else body.contentLength()
                    var written = if (append) existing else 0L

                    RandomAccessFile(part, "rw").use { raf ->
                        if (append) raf.seek(existing) else raf.setLength(0)
                        val buf = ByteArray(256 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                raf.write(buf, 0, n)
                                written += n
                                val pct = if (total > 0) (written.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                val mbDone = written / (1024 * 1024)
                                val mbTotal = if (total > 0) total / (1024 * 1024) else 0
                                onProgress(pct, if (mbTotal > 0) "$mbDone / $mbTotal MB" else "$mbDone MB")
                            }
                        }
                    }
                }
            }

            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            dest
        }
    }

    @Synchronized
    private fun ensureLoaded(context: Context, modelPath: String): LlmInference? {
        if (engine != null && loadedPath == modelPath) return engine
        unload()
        val f = File(modelPath)
        if (!f.exists() || !f.isFile) return null
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelPath)
            .setMaxTokens(512)
            .build()
        engine = runCatching { LlmInference.createFromOptions(context, options) }.getOrNull()
        loadedPath = if (engine != null) modelPath else null
        return engine
    }

    suspend fun generateJson(context: Context, modelPath: String, prompt: String): String? =
        withContext(Dispatchers.IO) {
            if (modelPath.isBlank()) return@withContext null
            val llm = ensureLoaded(context, modelPath) ?: return@withContext null
            idleUnloadJob?.cancel()
            val out = runCatching { llm.generateResponse(prompt) }.getOrNull()
            idleUnloadJob = idleScope.launch {
                delay(180_000L)
                unload()
            }
            out
        }

    @Synchronized
    fun unload() {
        idleUnloadJob?.cancel()
        runCatching { engine?.close() }
        engine = null
        loadedPath = null
    }
}
