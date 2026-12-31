package com.safin.sidekick.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.safin.sidekick.BuildConfig
import com.safin.sidekick.data.PairingConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ApkUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val filename: String,
    val sizeBytes: Long,
    val sha256: String,
    val notes: String
) {
    companion object {
        fun fromJsonObject(obj: JsonObject): ApkUpdateInfo? {
            val available = obj["available"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!available) return null
            val versionCode = obj["version_code"]?.jsonPrimitive?.intOrNull ?: return null
            if (versionCode <= BuildConfig.VERSION_CODE) return null
            return ApkUpdateInfo(
                versionCode = versionCode,
                versionName = obj["version_name"]?.jsonPrimitive?.contentOrNull ?: return null,
                filename = obj["filename"]?.jsonPrimitive?.contentOrNull ?: "SideKick-update.apk",
                sizeBytes = obj["size_bytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                sha256 = obj["sha256"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                notes = obj["notes"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
        }
    }
}

object ApkUpdater {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun checkForUpdate(config: PairingConfig, hostOverride: String? = null): ApkUpdateInfo? = withContext(Dispatchers.IO) {
        if (!config.isPaired) return@withContext null
        val targetHost = hostOverride?.takeIf { it.isNotBlank() } ?: config.host
        runCatching {
            val req = Request.Builder()
                .url("http://$targetHost:${config.port}/api/apk/latest")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string() ?: return@use null
                val obj = Json.parseToJsonElement(body).jsonObject
                ApkUpdateInfo.fromJsonObject(obj)
            }
        }.getOrNull()
    }

    suspend fun downloadAndInstall(
        context: Context,
        config: PairingConfig,
        info: ApkUpdateInfo,
        hostOverride: String? = null,
        onProgress: (Float) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val targetHost = hostOverride?.takeIf { it.isNotBlank() } ?: config.host
        runCatching {
            if (!context.packageManager.canRequestPackageInstalls()) {
                withContext(Dispatchers.Main) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                }
                return@runCatching "Allow 'Install unknown apps' for SideKick, then tap Update again."
            }

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updatesDir, info.filename)
            val url = "http://$targetHost:${config.port}/api/apk/download?token=${config.token}"
            val req = Request.Builder().url(url).get().build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                val body = resp.body ?: error("Empty download response")
                val total = if (info.sizeBytes > 0) info.sizeBytes else body.contentLength()
                val digest = MessageDigest.getInstance("SHA-256")
                var readTotal = 0L
                body.byteStream().use { input ->
                    apkFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n <= 0) break
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            readTotal += n
                            if (total > 0) {
                                onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (info.sha256.isNotBlank() && !actualSha.equals(info.sha256, ignoreCase = true)) {
                    apkFile.delete()
                    error("APK checksum mismatch — download aborted.")
                }
            }

            withContext(Dispatchers.Main) {
                val apkUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            }
            "Ready to install v${info.versionName}"
        }
    }
}
