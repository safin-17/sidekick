package com.safin.sidekick.sync

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import androidx.core.app.NotificationCompat
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class MirroredMessage(
    val sender: String,
    val text: String,
    val ts: Long
)

@Serializable
data class MirroredNotification(
    val key: String,
    @SerialName("package_name") val packageName: String,
    @SerialName("app_name") val appName: String,
    @SerialName("app_icon") val appIcon: String = "",
    val title: String,
    val text: String,
    val ts: Long,
    @SerialName("can_reply") val canReply: Boolean,
    @SerialName("is_ongoing") val isOngoing: Boolean = false,
    @SerialName("is_progress") val isProgress: Boolean = false,
    val progress: Int = 0,
    @SerialName("progress_max") val progressMax: Int = 0,
    val indeterminate: Boolean = false,
    @SerialName("sub_text") val subText: String = "",
    val messages: List<MirroredMessage> = emptyList()
)

data class CachedNotification(
    val info: MirroredNotification,
    val replyIntent: PendingIntent?,
    val remoteInput: RemoteInput?
)

private data class ProgressThrottleState(
    val lastSentMs: Long,
    val lastPct: Int,
    val lastText: String
)

class SideKickNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        refreshSnapshot()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val entry = sbn?.let { toCached(it) } ?: return
        cache[entry.info.key] = entry
        trimCache()

        if (entry.info.isProgress && !entry.info.canReply) {
            val now = System.currentTimeMillis()
            val pct = if (entry.info.progressMax > 0) {
                ((entry.info.progress * 100) / entry.info.progressMax).coerceIn(0, 100)
            } else -1
            val prev = progressThrottle[entry.info.key]
            val finished = pct == 100
            if (!finished && prev != null) {
                val elapsed = now - prev.lastSentMs
                val pctDelta = if (pct >= 0 && prev.lastPct >= 0) kotlin.math.abs(pct - prev.lastPct) else 0
                if (elapsed < 650L && pctDelta < 2 && prev.lastText == entry.info.text) {
                    return
                }
            }
            progressThrottle[entry.info.key] = ProgressThrottleState(now, pct, entry.info.text)
        }

        onPosted?.invoke(entry.info)
        onProgressOrNotificationPosted?.invoke(entry.info)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        progressThrottle.remove(key)
        if (cache.remove(key) != null) {
            onRemoved?.invoke(key)
        }
    }

    fun refreshSnapshot() {
        runCatching {
            val active = activeNotifications ?: emptyArray()
            cache.clear()
            for (sbn in active) {
                toCached(sbn)?.let { cache[it.info.key] = it }
            }
            trimCache()
            onSnapshotChanged?.invoke(listActive())
        }
    }

    fun replyToNotification(key: String, replyText: String): Pair<Boolean, String> {
        val cached = cache[key] ?: return false to "Notification is no longer active."
        val pending = cached.replyIntent ?: return false to "This notification does not support quick-reply."
        val ri = cached.remoteInput ?: return false to "No reply input found."
        return runCatching {
            val fillIn = Intent()
            val bundle = Bundle().apply {
                putCharSequence(ri.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(arrayOf(ri), fillIn, bundle)
            pending.send(this, 0, fillIn)
            true to "Replied to ${cached.info.title.ifBlank { cached.info.appName }}"
        }.getOrElse { err ->
            false to "Quick-reply failed: ${err.message ?: err::class.java.simpleName}"
        }
    }

    fun dismissByKey(key: String) {
        cache.remove(key)
        progressThrottle.remove(key)
        runCatching { cancelNotification(key) }
    }

    private fun getAppIconBase64(pkg: String): String {
        iconCache[pkg]?.let { return it }
        val encoded = runCatching {
            val drawable = packageManager.getApplicationIcon(pkg)
            val size = 48
            val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null) {
                Bitmap.createScaledBitmap(drawable.bitmap, size, size, true)
            } else {
                val created = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(created)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
                created
            }
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 85, bos)
            "data:image/png;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault("")
        if (encoded.isNotEmpty()) iconCache[pkg] = encoded
        return encoded
    }

    private fun extractMessages(
        sbn: StatusBarNotification,
        notif: Notification,
        title: String,
        text: String,
        ts: Long,
        isProgress: Boolean
    ): List<MirroredMessage> {
        if (isProgress) return emptyList()
        val combined = mutableListOf<MirroredMessage>()

        // Preserve previously seen messages for the same notification key
        cache[sbn.key]?.info?.messages?.let { combined.addAll(it) }

        val style = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)
        }.getOrNull()
        if (style != null && style.messages.isNotEmpty()) {
            style.messages.forEach { msg ->
                val body = msg.text?.toString()?.trim().orEmpty()
                if (body.isNotEmpty()) {
                    val sender = msg.person?.name?.toString()?.trim().orEmpty().ifBlank { title }
                    val msgTs = msg.timestamp.takeIf { it > 0 } ?: ts
                    combined.add(MirroredMessage(sender = sender, text = body.take(400), ts = msgTs))
                }
            }
        } else {
            val lines = notif.extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (lines != null && lines.isNotEmpty()) {
                lines.forEach { line ->
                    val body = line?.toString()?.trim().orEmpty()
                    if (body.isNotEmpty()) {
                        combined.add(MirroredMessage(sender = title, text = body.take(400), ts = ts))
                    }
                }
            } else if (text.isNotBlank()) {
                combined.add(MirroredMessage(sender = title, text = text.take(400), ts = ts))
            }
        }

        // Deduplicate chronologically keeping last 12
        val seen = HashSet<String>()
        val deduped = mutableListOf<MirroredMessage>()
        for (m in combined) {
            val sig = "${m.sender}|${m.text}|${m.ts}"
            if (seen.add(sig)) deduped.add(m)
        }
        return deduped.takeLast(12)
    }

    private fun toCached(sbn: StatusBarNotification): CachedNotification? {
        val pkg = sbn.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName) return null
        val notif = sbn.notification ?: return null
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null

        var replyIntent: PendingIntent? = null
        var remoteInput: RemoteInput? = null
        notif.actions?.forEach { action ->
            if (replyIntent != null) return@forEach
            val ri = action.remoteInputs?.firstOrNull { it.allowFreeFormInput }
            if (ri != null && action.actionIntent != null) {
                replyIntent = action.actionIntent
                remoteInput = ri
            }
        }
        val canReply = replyIntent != null && remoteInput != null
        val isOngoing = (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0

        val extras = notif.extras
        val title = (extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: extras?.getCharSequence(Notification.EXTRA_TITLE))?.toString()?.trim().orEmpty()
        val text = (extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return null

        val progress = extras?.getInt(Notification.EXTRA_PROGRESS, 0) ?: 0
        val progressMax = extras?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0
        val indeterminate = extras?.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false) ?: false

        val combinedLower = "$title $text $subText".lowercase()
        if (isIgnoredNotification(pkg, title, text, combinedLower)) return null
        val isNoisySystem = NOISY_SYSTEM_PHRASES.any { combinedLower.contains(it) }
        val looksLikeProgressTask = !isNoisySystem && (
            progressMax > 0 ||
                indeterminate ||
                notif.category == Notification.CATEGORY_PROGRESS ||
                (isOngoing && PROGRESS_KEYWORDS.any { combinedLower.contains(it) })
            )

        if (isOngoing && !canReply && !looksLikeProgressTask) return null

        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))

        val postTs = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis()
        val messages = extractMessages(sbn, notif, title, text, postTs, looksLikeProgressTask)

        return CachedNotification(
            info = MirroredNotification(
                key = sbn.key,
                packageName = pkg,
                appName = appLabel,
                appIcon = getAppIconBase64(pkg),
                title = title,
                text = text.take(400),
                ts = postTs,
                canReply = canReply,
                isOngoing = isOngoing,
                isProgress = looksLikeProgressTask,
                progress = progress.coerceAtLeast(0),
                progressMax = progressMax.coerceAtLeast(0),
                indeterminate = indeterminate,
                subText = subText.take(160),
                messages = messages
            ),
            replyIntent = replyIntent,
            remoteInput = remoteInput
        )
    }

    companion object {
        @Volatile
        var instance: SideKickNotificationListener? = null
            private set

        private val cache = ConcurrentHashMap<String, CachedNotification>()
        private val iconCache = ConcurrentHashMap<String, String>()
        private val progressThrottle = ConcurrentHashMap<String, ProgressThrottleState>()

        private val PROGRESS_KEYWORDS = listOf(
            "backup", "backing up", "download", "downloading", "upload", "uploading",
            "update", "updating", "install", "installing", "sync", "syncing",
            "restore", "restoring", "transfer", "copying", "exporting"
        )
        private val NOISY_SYSTEM_PHRASES = listOf(
            "displaying over other apps",
            "usb debugging",
            "charging this device",
            "fast charging",
            "wireless charging",
            "running in the background"
        )
        private val IGNORED_NOTIF_PHRASES = listOf(
            "chat heads active",
            "chat head active",
            "chat bubbles active",
            "chat bubble active",
            "bubbles active",
            "start a conversation",
            "messenger is displaying over other apps"
        )
        private val IGNORED_CONV_COUNT_REGEX = Regex("""^\d+\s+conversations?$""", RegexOption.IGNORE_CASE)

        private fun isIgnoredNotification(pkg: String, title: String, text: String, combinedLower: String): Boolean {
            if (IGNORED_NOTIF_PHRASES.any { combinedLower.contains(it) }) return true
            if (IGNORED_CONV_COUNT_REGEX.matches(text.trim())) {
                val pkgLow = pkg.lowercase()
                val titleLow = title.lowercase()
                if (pkgLow.contains("orca") || pkgLow.contains("messenger") ||
                    titleLow.contains("chat head") || titleLow.contains("bubble")
                ) return true
            }
            return false
        }

        var onSnapshotChanged: ((List<MirroredNotification>) -> Unit)? = null
        var onPosted: ((MirroredNotification) -> Unit)? = null
        var onRemoved: ((String) -> Unit)? = null
        var onProgressOrNotificationPosted: ((MirroredNotification) -> Unit)? = null

        fun listActive(): List<MirroredNotification> =
            cache.values
                .map { it.info }
                .sortedByDescending { it.ts }
                .take(50)

        fun findReplyable(recipient: String, appName: String? = null): CachedNotification? {
            val recLow = recipient.trim().lowercase()
            if (recLow.isBlank()) return null
            val appLow = appName?.trim()?.lowercase().orEmpty()
            return cache.values
                .filter { it.info.canReply && it.replyIntent != null && it.remoteInput != null }
                .sortedByDescending { it.info.ts }
                .firstOrNull { c ->
                    val senderMatch = c.info.title.lowercase().contains(recLow)
                    val appMatch = appLow.isBlank() || c.info.appName.lowercase().contains(appLow) ||
                        c.info.packageName.lowercase().contains(appLow)
                    senderMatch && appMatch
                }
        }

        private fun trimCache() {
            if (cache.size <= 60) return
            val keepKeys = cache.values
                .sortedByDescending { it.info.ts }
                .take(50)
                .map { it.info.key }
                .toSet()
            cache.keys.retainAll(keepKeys)
            progressThrottle.keys.retainAll(keepKeys)
        }

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val fullName = "${context.packageName}/${SideKickNotificationListener::class.java.name}"
            return enabled.contains(fullName, ignoreCase = true) ||
                enabled.contains(context.packageName, ignoreCase = true) && enabled.contains("SideKickNotificationListener", ignoreCase = true)
        }
    }
}
