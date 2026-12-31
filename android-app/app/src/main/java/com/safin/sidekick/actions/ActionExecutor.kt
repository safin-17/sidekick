package com.safin.sidekick.actions

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.updateAll
import com.safin.sidekick.data.ActionPlanDto
import com.safin.sidekick.data.PairingConfig
import com.safin.sidekick.data.PinnedItemEntity
import com.safin.sidekick.data.SideKickDao
import com.safin.sidekick.sync.SideKickNotificationListener
import com.safin.sidekick.widgets.PinnedOutputWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

data class ExecutionOutcome(
    val logs: List<String>,
    val deferredForUnlock: Boolean = false
)

object ActionExecutor {
    private const val ACTION_CHANNEL_ID = "sidekick_actions"

    private val APP_PACKAGE_ALIASES = mapOf(
        "youtube" to listOf("com.google.android.youtube", "app.revanced.android.youtube"),
        "yt" to listOf("com.google.android.youtube"),
        "instagram" to listOf("com.instagram.android"),
        "insta" to listOf("com.instagram.android"),
        "ig" to listOf("com.instagram.android"),
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "wa" to listOf("com.whatsapp"),
        "spotify" to listOf("com.spotify.music"),
        "chrome" to listOf("com.android.chrome"),
        "browser" to listOf("com.android.chrome", "com.sec.android.app.sbrowser"),
        "telegram" to listOf("org.telegram.messenger"),
        "gmail" to listOf("com.google.android.gm"),
        "maps" to listOf("com.google.android.apps.maps"),
        "googlemaps" to listOf("com.google.android.apps.maps"),
        "facebook" to listOf("com.facebook.katana"),
        "fb" to listOf("com.facebook.katana"),
        "messenger" to listOf("com.facebook.orca"),
        "clock" to listOf("com.sec.android.app.clockpackage", "com.google.android.deskclock"),
        "calculator" to listOf("com.sec.android.app.popupcalculator", "com.google.android.calculator"),
        "camera" to listOf("com.sec.android.app.camera", "com.android.camera", "com.google.android.GoogleCamera"),
        "gallery" to listOf("com.sec.android.gallery3d", "com.google.android.apps.photos"),
        "photos" to listOf("com.google.android.apps.photos", "com.sec.android.gallery3d"),
        "messages" to listOf("com.google.android.apps.messaging", "com.samsung.android.messaging"),
        "phone" to listOf("com.samsung.android.dialer", "com.google.android.dialer"),
        "discord" to listOf("com.discord"),
        "snapchat" to listOf("com.snapchat.android"),
        "signal" to listOf("org.thoughtcrime.securesms"),
        "viber" to listOf("com.viber.voip")
    )

    private val UI_ONLY_ACTIONS = setOf(
        "open_app",
        "in_app_search",
        "screen_task",
        "draft_sms",
        "draft_whatsapp",
        "calendar_event"
    )

    suspend fun execute(
        context: Context,
        dao: SideKickDao,
        config: PairingConfig,
        plan: ActionPlanDto,
        onPcControl: ((String, Int?) -> String)? = null,
        onOpenPcApp: ((String, String) -> String)? = null,
        onCreateAutomation: ((kotlinx.serialization.json.JsonObject) -> String)? = null,
        onRunAutomation: ((String) -> String)? = null,
        onManageAutomation: (suspend (String, String) -> String)? = null,
        onPinnedCreated: ((PinnedItemEntity) -> Unit)? = null
    ): ExecutionOutcome {
        val log = mutableListOf<String>()
        var lastContactPhone: String? = null
        val isLocked = (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true
        var deferred = false

        for (step in plan.steps) {
            val action = step["action"]?.jsonPrimitive?.contentOrNull ?: continue

            // Smart Lock-Screen Split: check if a UI-only step must wait until unlock.
            if (isLocked && action in UI_ONLY_ACTIONS) {
                postUnlockQueueNotification(context, plan.spokenReply.ifBlank { action })
                log += "Phone locked — queued '$action' to run automatically on unlock"
                deferred = true
                continue
            }

            when (action) {
                "open_app" -> {
                    val name = step["app_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val pkgHint = step["package_name"]?.jsonPrimitive?.contentOrNull
                    val outcome = launchAppByName(context, name, pkgHint)
                    log += outcome
                }

                "create_alarm" -> {
                    val hr = step["hour"]?.jsonPrimitive?.intOrNull ?: 7
                    val min = step["minute"]?.jsonPrimitive?.intOrNull ?: 0
                    val label = step["label"]?.jsonPrimitive?.contentOrNull ?: "SideKick"
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hr)
                        putExtra(AlarmClock.EXTRA_MINUTES, min)
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    log += launchActivitySafely(context, intent, "Alarm %02d:%02d".format(hr, min), "No clock app available")
                }

                "create_timer" -> {
                    val secs = step["duration_seconds"]?.jsonPrimitive?.intOrNull ?: 60
                    val label = step["label"]?.jsonPrimitive?.contentOrNull ?: "SideKick Timer"
                    val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, secs)
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    log += launchActivitySafely(context, intent, "Timer (${secs}s)", "No timer app available")
                }

                "reply_notification" -> {
                    val key = step["notification_key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val appName = step["app_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val sender = step["sender"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val message = step["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val listener = SideKickNotificationListener.instance
                    if (listener == null) {
                        log += "Notification Mirror not enabled — turn it on in Settings"
                    } else {
                        val (ok, detail) = listener.replyToNotification(key, message)
                        if (!ok && sender.isNotBlank()) {
                            val alt = SideKickNotificationListener.findReplyable(sender, appName)
                            if (alt != null) {
                                val (_, altDetail) = listener.replyToNotification(alt.info.key, message)
                                log += altDetail
                            } else {
                                log += detail
                            }
                        } else {
                            log += detail
                        }
                    }
                }

                "phone_control" -> {
                    val cmd = step["command"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                    val value = step["value"]?.jsonPrimitive?.intOrNull
                    log += executePhoneControl(context, cmd, value)
                }

                "pc_control" -> {
                    val cmd = step["command"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                    val value = step["value"]?.jsonPrimitive?.intOrNull
                    log += onPcControl?.invoke(cmd, value) ?: "PC not connected"
                }

                "open_pc_app" -> {
                    val appName = step["app_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val url = step["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    log += onOpenPcApp?.invoke(appName, url) ?: "PC not connected"
                }

                "calendar_event" -> {
                    val title = step["title"]?.jsonPrimitive?.contentOrNull ?: "SideKick Event"
                    val startIso = step["start_iso"]?.jsonPrimitive?.contentOrNull
                    val startMs = runCatching { Instant.parse(startIso).toEpochMilli() }.getOrElse { System.currentTimeMillis() + 3600_000L }
                    val intent = Intent(Intent.ACTION_INSERT).apply {
                        data = CalendarContract.Events.CONTENT_URI
                        putExtra(CalendarContract.Events.TITLE, title)
                        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                        step["location"]?.jsonPrimitive?.contentOrNull?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
                        step["notes"]?.jsonPrimitive?.contentOrNull?.let { putExtra(CalendarContract.Events.DESCRIPTION, it) }
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    log += launchActivitySafely(context, intent, "Calendar: $title", "No calendar app available")
                }

                "clipboard_write" -> {
                    val txt = step["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    withContext(Dispatchers.Main) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("SideKick", txt))
                    }
                    log += "Copied to clipboard"
                }

                "update_widget", "create_reminder" -> {
                    val title = step["title"]?.jsonPrimitive?.contentOrNull ?: "Reminder"
                    val body = step["body"]?.jsonPrimitive?.contentOrNull
                        ?: step["notes"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val pinnedItem = PinnedItemEntity(
                        id = UUID.randomUUID().toString(),
                        title = title,
                        body = body,
                        isUrl = body.startsWith("http://") || body.startsWith("https://"),
                        sourceDevice = "phone",
                        ts = System.currentTimeMillis()
                    )
                    dao.upsertPinned(pinnedItem)
                    onPinnedCreated?.invoke(pinnedItem)
                    runCatching { PinnedOutputWidget().updateAll(context) }
                    log += "Pinned: $title"
                }

                "find_contact" -> {
                    val query = step["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val match = findContact(context, query)
                    if (match != null) {
                        lastContactPhone = match.second
                        log += "Contact matched: ${match.first}"
                    } else {
                        log += "No contact matched '$query'"
                    }
                }

                "draft_sms", "send_sms" -> {
                    val who = step["recipient_query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val body = step["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val phone = step["phone_number"]?.jsonPrimitive?.contentOrNull
                        ?: lastContactPhone
                        ?: findContact(context, who)?.second
                        ?: ""
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")).apply {
                        putExtra("sms_body", body)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val title = "SMS draft: ${if (who.isNotBlank()) who else phone}"
                    log += launchActivitySafely(context, intent, title, "No SMS app available")
                }

                "draft_whatsapp" -> {
                    val who = step["recipient_query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val body = step["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val phone = (step["phone_number"]?.jsonPrimitive?.contentOrNull
                        ?: lastContactPhone
                        ?: findContact(context, who)?.second.orEmpty())
                        .filter { it.isDigit() }
                    val encoded = URLEncoder.encode(body, "UTF-8")
                    val url = if (phone.isNotBlank()) "https://wa.me/$phone?text=$encoded" else "https://wa.me/?text=$encoded"
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    log += launchActivitySafely(context, intent, "WhatsApp draft", "WhatsApp not installed")
                }

                "send_app_message" -> {
                    val appName = step["app_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val recipient = step["recipient"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val message = step["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val autoSend = step["auto_send"]?.jsonPrimitive?.booleanOrNull ?: true

                    // Always copy message to clipboard as fallback so user can paste immediately if needed.
                    withContext(Dispatchers.Main) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("SideKick", message))
                    }

                    // 1. If a matching replyable notification is active, reply silently via RemoteInput (works while locked!).
                    val listener = SideKickNotificationListener.instance
                    val matchedNotif = SideKickNotificationListener.findReplyable(recipient, appName)
                    if (listener != null && matchedNotif != null) {
                        val (ok, detail) = listener.replyToNotification(matchedNotif.info.key, message)
                        if (ok) {
                            log += "$detail (silent notification reply)"
                            continue
                        }
                    }

                    // 2. If phone is locked and no active notification exists, queue until unlock.
                    if (isLocked) {
                        postUnlockQueueNotification(context, "Send $appName to $recipient: \"$message\"")
                        log += "Phone locked — queued $appName message to $recipient for unlock"
                        deferred = true
                        continue
                    }

                    val pkg = resolvePackageForApp(context, appName)
                    val a11y = SideKickAccessibilityService.instance
                    if (a11y != null && pkg != null) {
                        log += a11y.automateAppMessage(context, config, appName, pkg, recipient, message, autoSend)
                    } else if (normalize(appName) == "whatsapp") {
                        val phone = (lastContactPhone ?: findContact(context, recipient)?.second.orEmpty())
                            .filter { it.isDigit() }
                        val encoded = URLEncoder.encode(message, "UTF-8")
                        val url = if (phone.isNotBlank()) "https://wa.me/$phone?text=$encoded" else "https://wa.me/?text=$encoded"
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        log += launchActivitySafely(context, intent, "WhatsApp to $recipient", "WhatsApp not installed")
                    } else {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, message)
                            if (pkg != null) setPackage(pkg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        val launched = launchActivitySafely(
                            context,
                            shareIntent,
                            "$appName share picker",
                            "Could not open $appName share picker"
                        )
                        log += "$launched — message \"$message\" pre-filled for $recipient (enable In-App Automation in Settings for automatic contact search & send)"
                    }
                }

                "in_app_search" -> {
                    val appName = step["app_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val query = step["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val playFirst = step["play_first"]?.jsonPrimitive?.booleanOrNull ?: false
                    val normApp = normalize(appName)
                    val encoded = URLEncoder.encode(query, "UTF-8")

                    when (normApp) {
                        "youtube", "yt" -> {
                            val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
                                setPackage("com.google.android.youtube")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val res = if (ytIntent.resolveActivity(context.packageManager) != null) {
                                launchActivitySafely(context, ytIntent, "YouTube search: $query", "Could not open YouTube")
                            } else {
                                launchActivitySafely(
                                    context,
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")),
                                    "YouTube search: $query",
                                    "Could not open YouTube search"
                                )
                            }
                            log += res
                            if (playFirst) {
                                SideKickAccessibilityService.instance?.let { a11y ->
                                    log += a11y.automateTapFirstResult("com.google.android.youtube", query)
                                }
                            }
                        }
                        "spotify" -> {
                            val spIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                                putExtra(SearchManager.QUERY, query)
                                setPackage("com.spotify.music")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val res = if (spIntent.resolveActivity(context.packageManager) != null) {
                                launchActivitySafely(context, spIntent, "Spotify: $query", "Could not open Spotify")
                            } else {
                                launchActivitySafely(
                                    context,
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/$encoded")),
                                    "Spotify search: $query",
                                    "Could not open Spotify"
                                )
                            }
                            log += res
                        }
                        "maps", "googlemaps" -> {
                            val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            log += launchActivitySafely(context, mapIntent, "Maps: $query", "Could not open Maps")
                        }
                        else -> {
                            log += launchAppByName(context, appName)
                        }
                    }
                }

                "screen_task" -> {
                    val appName = step["app_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val goal = step["goal"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val a11y = SideKickAccessibilityService.instance
                    if (a11y == null) {
                        log += "Enable In-App Automation in Settings so SideKick can read and control your screen."
                    } else {
                        val pkg = if (appName.isNotBlank()) resolvePackageForApp(context, appName) else null
                        log += a11y.runScreenAgent(context, config, pkg, goal)
                            ?: "Screen agent needs an active AI tier (Ollama, Gemini, or Groq)."
                    }
                }

                "create_automation" -> {
                    log += onCreateAutomation?.invoke(step) ?: "Automation handler unavailable"
                }

                "run_automation" -> {
                    val ref = step["name_or_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    log += onRunAutomation?.invoke(ref) ?: "Automation runner unavailable"
                }

                "manage_automation" -> {
                    val op = step["op"]?.jsonPrimitive?.contentOrNull ?: "list"
                    val ref = step["name_or_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    log += onManageAutomation?.invoke(op, ref) ?: "Automation manager unavailable"
                }

                "answer_only" -> {
                    log += step["text"]?.jsonPrimitive?.contentOrNull ?: plan.spokenReply
                }
            }
        }
        return ExecutionOutcome(logs = log, deferredForUnlock = deferred)
    }

    private fun executePhoneControl(context: Context, command: String, value: Int?): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (command) {
            "volume_up" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                "Volume turned up"
            }
            "volume_down" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                "Volume turned down"
            }
            "mute" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                "Media muted"
            }
            "unmute" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                "Media unmuted"
            }
            "set_volume" -> {
                val pct = (value ?: 50).coerceIn(0, 100)
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val target = (max * pct / 100.0).toInt().coerceIn(0, max)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                "Media volume set to $pct%"
            }
            "media_play_pause" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "Toggled media play/pause"
            }
            "media_next" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
                "Skipped to next track"
            }
            "media_prev" -> {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "Returned to previous track"
            }
            "dnd_on", "dnd_off" -> {
                val nm = context.getSystemService(NotificationManager::class.java)
                if (nm != null && nm.isNotificationPolicyAccessGranted) {
                    nm.setInterruptionFilter(
                        if (command == "dnd_on") NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        else NotificationManager.INTERRUPTION_FILTER_ALL
                    )
                    if (command == "dnd_on") "Do Not Disturb enabled" else "Do Not Disturb disabled"
                } else {
                    "Grant Do Not Disturb access in Android Settings first"
                }
            }
            else -> "Unsupported phone control: $command"
        }
    }

    private fun dispatchMediaKey(am: AudioManager, keyCode: Int) {
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun postUnlockQueueNotification(context: Context, summary: String) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                ACTION_CHANNEL_ID,
                "SideKick Quick Actions",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(channel)
            val notification = NotificationCompat.Builder(context, ACTION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("SideKick queued for unlock")
                .setContentText("Unlock phone to run: $summary")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
            nm.notify(summary.hashCode(), notification)
        }
    }

    private fun normalize(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]"), "")

    private fun launchActivitySafely(
        context: Context,
        intent: Intent,
        title: String,
        failureMsg: String
    ): String {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = runCatching { context.startActivity(intent) }.isSuccess
        if (!started) return failureMsg

        if (!Settings.canDrawOverlays(context)) {
            postActionNotification(context, title, intent)
            return "$title (tap notification if minimized — enable Instant Launch in Settings)"
        }
        return "Opened $title"
    }

    private fun postActionNotification(context: Context, title: String, intent: Intent) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                ACTION_CHANNEL_ID,
                "SideKick Quick Actions",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Tap to open apps or intents triggered while SideKick runs in background."
            }
            nm.createNotificationChannel(channel)
            val pi = PendingIntent.getActivity(
                context,
                title.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, ACTION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("SideKick Action")
                .setContentText("Tap to open $title")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(title.hashCode(), notification)
        }
    }

    private fun resolvePackageForApp(context: Context, query: String): String? {
        val norm = normalize(query)
        val pm = context.packageManager

        val aliases = APP_PACKAGE_ALIASES[norm]
        if (!aliases.isNullOrEmpty()) {
            for (pkg in aliases) {
                if (pm.getLaunchIntentForPackage(pkg) != null) return pkg
            }
        }

        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val labeled = apps.map { resolveInfo ->
            val label = resolveInfo.loadLabel(pm).toString()
            Triple(resolveInfo, label, normalize(label))
        }
        val match = labeled.firstOrNull { it.third == norm }
            ?: labeled.firstOrNull { norm.isNotEmpty() && it.third.startsWith(norm) }
            ?: labeled.firstOrNull { norm.isNotEmpty() && it.third.contains(norm) }
            ?: labeled.firstOrNull { norm.isNotEmpty() && normalize(it.first.activityInfo.packageName).contains(norm) }
        return match?.first?.activityInfo?.packageName
    }

    private fun launchAppByName(context: Context, query: String, packageHint: String? = null): String {
        val norm = normalize(query)
        val pm = context.packageManager

        // Special system destinations
        if (norm == "settings" || norm == "phonesettings") {
            return launchActivitySafely(context, Intent(Settings.ACTION_SETTINGS), "Settings", "Could not open Settings")
        }
        if (norm == "notifications" || norm == "notification" || norm == "notificationhistory") {
            val histIntent = Intent("android.settings.NOTIFICATION_HISTORY")
            return if (histIntent.resolveActivity(pm) != null) {
                launchActivitySafely(context, histIntent, "Notifications", "Could not open Notifications")
            } else {
                launchActivitySafely(
                    context,
                    Intent(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS),
                    "Notifications",
                    "Could not open Notifications"
                )
            }
        }

        // Direct package hint if provided
        if (!packageHint.isNullOrBlank()) {
            pm.getLaunchIntentForPackage(packageHint)?.let {
                return launchActivitySafely(context, it, query.ifBlank { packageHint }, "Could not open $query")
            }
        }

        // Query all launcher activities (visible via QUERY_ALL_PACKAGES + <queries>)
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)

        val labeled = apps.map { resolveInfo ->
            val label = resolveInfo.loadLabel(pm).toString()
            Triple(resolveInfo, label, normalize(label))
        }

        val match = labeled.firstOrNull { it.third == norm }
            ?: labeled.firstOrNull { norm.isNotEmpty() && it.third.startsWith(norm) }
            ?: labeled.firstOrNull { norm.isNotEmpty() && it.third.contains(norm) }
            ?: labeled.firstOrNull { norm.isNotEmpty() && normalize(it.first.activityInfo.packageName).contains(norm) }

        if (match != null) {
            val launch = pm.getLaunchIntentForPackage(match.first.activityInfo.packageName)
            if (launch != null) {
                return launchActivitySafely(context, launch, match.second, "Could not open ${match.second}")
            }
        }

        // Known alias / package fallback map
        val aliases = APP_PACKAGE_ALIASES[norm]
        if (!aliases.isNullOrEmpty()) {
            for (pkg in aliases) {
                val launch = pm.getLaunchIntentForPackage(pkg)
                if (launch != null) {
                    return launchActivitySafely(context, launch, query, "Could not open $query")
                }
            }
        }

        return "App not found: $query"
    }

    private fun findContact(context: Context, query: String): Pair<String, String>? {
        if (query.isBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        return runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$query%"),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0) to cursor.getString(1)
                } else null
            }
        }.getOrNull()
    }
}
