package com.safin.sidekick.sync

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.glance.appwidget.updateAll
import com.safin.sidekick.actions.ActionExecutor
import com.safin.sidekick.actions.SideKickAccessibilityService
import com.safin.sidekick.actions.WakeUnlockActivity
import com.safin.sidekick.ai.AndroidInferenceRouter
import com.safin.sidekick.ai.PcHealthState
import com.safin.sidekick.ai.RouterContext
import com.safin.sidekick.data.CustomRuleEntity
import com.safin.sidekick.data.QueuedCommandEntity
import com.safin.sidekick.widgets.AgentDockWidget
import com.safin.sidekick.widgets.PinnedOutputWidget
import com.safin.sidekick.data.ActionPlanDto
import com.safin.sidekick.data.ActivityEntity
import com.safin.sidekick.data.AiTier
import com.safin.sidekick.data.AutomationEntity
import com.safin.sidekick.data.PairingConfig
import com.safin.sidekick.data.PinnedItemEntity
import com.safin.sidekick.data.SideKickDao
import com.safin.sidekick.data.SideKickJson
import com.safin.sidekick.data.SideKickPreferences
import com.safin.sidekick.data.StepStatus
import com.safin.sidekick.data.TelemetryPayload
import com.safin.sidekick.data.TimelineEventDto
import com.safin.sidekick.data.WsEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.WebSocketListener
import java.net.Inet4Address
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

enum class LanConnectionState { LAN, REMOTE, CLOUD, OFFLINE }

enum class FeedbackTone { INFO, SUCCESS, ERROR }

data class PendingConfirmation(
    val eventId: String,
    val transcript: String,
    val tier: AiTier,
    val plan: ActionPlanDto
)

data class SyncUiState(
    val connectionState: LanConnectionState = LanConnectionState.OFFLINE,
    val latencyMs: Int? = null,
    val statusMessage: String = "Offline",
    val activeTier: AiTier = AiTier.LOCAL_RULE,
    val pcDeviceName: String = "No PC paired",
    val availableUpdate: ApkUpdateInfo? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val killFeedback: String? = null,
    val feedbackTone: FeedbackTone = FeedbackTone.INFO,
    val latestScreenshotPath: String? = null,
    val screenshotTimestamp: Long = 0L,
    val nowPlayingTitle: String = "",
    val nowPlayingArtist: String = "",
    val nowPlayingApp: String = "",
    val isMediaPlaying: Boolean = false,
    val lastTier: AiTier? = null,
    val lastLatencyMs: Long = 0L,
    val pcHealth: PcHealthState? = null
)

data class QueuedUnlockPlan(
    val eventId: String,
    val transcript: String,
    val source: String,
    val tier: AiTier,
    val plan: ActionPlanDto
)

class LanSyncClient(
    private val context: Context,
    private val prefs: SideKickPreferences,
    private val dao: SideKickDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(SyncUiState())
    val state: StateFlow<SyncUiState> = _state.asStateFlow()

    @Volatile
    private var ws: WebSocket? = null
    @Volatile
    private var activeHost: String = ""
    @Volatile
    private var useRemoteNext: Boolean = false
    private val socketLock = Any()

    fun activeBaseUrl(): String {
        val h = activeHost.ifBlank { currentConfig.host }
        return "http://$h:${currentConfig.port}"
    }

    fun getActiveHost(): String = activeHost.ifBlank { currentConfig.host }
    private var currentConfig: PairingConfig = PairingConfig()
    private var reconnectJob: Job? = null
    private var telemetryJob: Job? = null
    private var activeCommandJob: Job? = null
    private var retryDelayMs = 2000L
    private var manualDisconnect = false
    private val pendingUnlockQueue = CopyOnWriteArrayList<QueuedUnlockPlan>()
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var networkCallbackRegistered = false
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var nsdListener: NsdManager.DiscoveryListener? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!manualDisconnect && currentConfig.isPaired && ws == null) {
                scheduleReconnect(immediate = true)
            }
        }
    }

    fun start() {
        manualDisconnect = false
        registerNetworkCallback()
        startMdnsDiscovery()
        wireNotificationListener()
        scope.launch {
            prefs.configFlow.collect { config ->
                val endpointChanged = config.host != currentConfig.host ||
                    config.port != currentConfig.port ||
                    config.token != currentConfig.token
                currentConfig = config
                val dynamicTier = if (ws == null) AndroidInferenceRouter.computeEffectiveTier(config) else _state.value.activeTier
                _state.value = _state.value.copy(pcDeviceName = config.pcDeviceName, activeTier = dynamicTier)
                if (config.isPaired && (endpointChanged || ws == null)) {
                    reconnectNow()
                } else if (!config.isPaired) {
                    closeSocket()
                    _state.value = SyncUiState(
                        connectionState = LanConnectionState.OFFLINE,
                        statusMessage = "Not paired — scan PC QR code",
                        pcDeviceName = "No PC paired"
                    )
                }
            }
        }
    }

    fun stop() {
        manualDisconnect = true
        reconnectJob?.cancel()
        telemetryJob?.cancel()
        closeSocket()
        unregisterNetworkCallback()
        stopMdnsDiscovery()
    }

    fun reconnectNow() {
        if (!currentConfig.isPaired) return
        retryDelayMs = 2000L
        synchronized(socketLock) {
            closeSocketLocked()
            openSocketLocked(currentConfig)
        }
    }

    private fun closeSocket() {
        synchronized(socketLock) { closeSocketLocked() }
    }

    private fun closeSocketLocked() {
        val old = ws
        ws = null
        old?.close(1000, "Replaced")
    }

    private fun openSocketLocked(config: PairingConfig) {
        val chosenRemote = useRemoteNext && config.remoteHost.isNotBlank()
        val targetHost = if (chosenRemote) config.remoteHost else config.host
        activeHost = targetHost
        val url = "ws://$targetHost:${config.port}/ws/phone?token=${config.token}"
        val request = Request.Builder().url(url).build()
        _state.value = _state.value.copy(
            statusMessage = if (chosenRemote) "Connecting (Remote VPN)..." else "Connecting...",
            pcDeviceName = config.pcDeviceName
        )

        var createdSocket: WebSocket? = null
        createdSocket = okHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== ws) return
                retryDelayMs = 2000L
                val modeState = if (chosenRemote) LanConnectionState.REMOTE else LanConnectionState.LAN
                val label = if (chosenRemote) "Connected — Remote VPN" else "Connected — LAN ${_state.value.latencyMs ?: 14}ms"
                _state.value = _state.value.copy(
                    connectionState = modeState,
                    latencyMs = _state.value.latencyMs ?: 14,
                    statusMessage = label,
                    activeTier = AndroidInferenceRouter.computeEffectiveTier(currentConfig)
                )
                sendTelemetry("hello")
                sendDeviceContext()
                sendNotificationSnapshot()
                sendPinnedSnapshot()
                startTelemetryLoop()
                scope.launch { runCatching { AgentDockWidget().updateAll(context) } }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== ws) return
                handleIncoming(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== ws) return
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== ws) return
                ws = null
                telemetryJob?.cancel()
                if (config.remoteHost.isNotBlank()) useRemoteNext = !useRemoteNext
                _state.value = _state.value.copy(
                    connectionState = LanConnectionState.OFFLINE,
                    latencyMs = null,
                    statusMessage = if (code == 4401) "Token rejected — rescan QR" else "Offline"
                )
                if (!manualDisconnect && code != 4401) scheduleReconnect()
                scope.launch { runCatching { AgentDockWidget().updateAll(context) } }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== ws) return
                ws = null
                telemetryJob?.cancel()
                if (config.remoteHost.isNotBlank()) useRemoteNext = !useRemoteNext
                _state.value = _state.value.copy(
                    connectionState = LanConnectionState.OFFLINE,
                    latencyMs = null,
                    statusMessage = if (config.remoteHost.isNotBlank()) "Offline — trying LAN / Remote VPN" else "Offline — retrying LAN"
                )
                if (!manualDisconnect) scheduleReconnect()
                scope.launch { runCatching { AgentDockWidget().updateAll(context) } }
            }
        })
        ws = createdSocket
    }

    private fun wireNotificationListener() {
        SideKickNotificationListener.onSnapshotChanged = { list ->
            sendNotificationSnapshot(list)
        }
        SideKickNotificationListener.onPosted = { notif ->
            sendEnvelope("notification_posted", SideKickJson.encodeToJsonElement(notif).jsonObject)
        }
        SideKickNotificationListener.onRemoved = { key ->
            sendEnvelope("notification_removed", buildJsonObject { put("key", key) })
        }
    }

    private fun sendNotificationSnapshot(list: List<MirroredNotification> = SideKickNotificationListener.listActive()) {
        val arr = kotlinx.serialization.json.buildJsonArray {
            list.forEach { add(SideKickJson.encodeToJsonElement(it)) }
        }
        sendEnvelope("notification_snapshot", buildJsonObject { put("items", arr) })
    }

    private fun sendDeviceContext() {
        val apps = runCatching {
            val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val pm = context.packageManager
            pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
                .map { it.loadLabel(pm).toString().trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .sorted()
                .take(80)
        }.getOrDefault(emptyList())
        val appsJson = kotlinx.serialization.json.buildJsonArray {
            apps.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
        }
        sendEnvelope("device_context", buildJsonObject {
            put("is_locked", keyguardManager.isKeyguardLocked)
            put("installed_apps", appsJson)
        })
    }

    private inline fun withShortWakeLock(tag: String, block: () -> Unit) {
        val wl = runCatching {
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SideKick::$tag").apply {
                acquire(15_000L)
            }
        }.getOrNull()
        try {
            block()
        } finally {
            runCatching { if (wl?.isHeld == true) wl.release() }
        }
    }

    fun flushUnlockQueue() {
        if (pendingUnlockQueue.isEmpty()) return
        val items = ArrayList(pendingUnlockQueue)
        pendingUnlockQueue.clear()
        scope.launch {
            delay(450L)
            for (item in items) {
                val outcome = ActionExecutor.execute(context, dao, currentConfig, item.plan)
                saveAndSync(
                    item.eventId, System.currentTimeMillis(), item.source, item.transcript,
                    "completed", item.tier, item.plan.spokenReply, outcome.logs,
                    SideKickJson.encodeToString(item.plan), false, false
                )
            }
        }
    }

    private fun scheduleReconnect(immediate: Boolean = false) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            if (!immediate) {
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(20_000L)
            }
            val cfg = prefs.configFlow.first()
            if (cfg.isPaired && !manualDisconnect) {
                synchronized(socketLock) {
                    if (ws == null) openSocketLocked(cfg)
                }
            }
        }
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            while (ws != null) {
                delay(30_000L)
                sendTelemetry("telemetry")
            }
        }
    }

    private fun readBatteryInfo(): Pair<Int?, Boolean> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return pct to charging
    }

    private fun sendEnvelope(type: String, payload: JsonObject): Boolean {
        val socket = ws ?: return false
        val frame = WsEnvelope(type = type, id = UUID.randomUUID().toString(), payload = payload)
        return socket.send(SideKickJson.encodeToString(frame))
    }

    private fun sendTelemetry(type: String = "telemetry") {
        val (pct, charging) = readBatteryInfo()
        val payload = TelemetryPayload(
            deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
            batteryPct = pct,
            isCharging = charging,
            networkType = "wifi",
            activeTier = _state.value.activeTier.name
        )
        sendEnvelope(type, SideKickJson.encodeToJsonElement(payload).jsonObject)
    }

    private fun handleIncoming(raw: String) {
        val frame = runCatching { SideKickJson.decodeFromString<WsEnvelope>(raw) }.getOrNull() ?: return
        val payload = frame.payload

        when (frame.type) {
            "hello" -> {
                val device = payload["device_name"]?.jsonPrimitive?.contentOrNull
                val remoteIp = payload["remote_host"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (remoteIp.isNotBlank() && remoteIp != currentConfig.remoteHost) {
                    scope.launch { prefs.saveRemoteHost(remoteIp) }
                }
                val latestApk = payload["latest_apk"]?.let {
                    runCatching { ApkUpdateInfo.fromJsonObject(it.jsonObject) }.getOrNull()
                }
                val serverTier = payload["active_tier"]?.jsonPrimitive?.contentOrNull?.let { AiTier.fromRaw(it) }
                _state.value = _state.value.copy(
                    pcDeviceName = if (!device.isNullOrBlank()) device else _state.value.pcDeviceName,
                    activeTier = serverTier ?: _state.value.activeTier,
                    availableUpdate = latestApk ?: _state.value.availableUpdate
                )
            }

            "ai_tier_status" -> {
                val serverTier = payload["active_tier"]?.jsonPrimitive?.contentOrNull?.let { AiTier.fromRaw(it) }
                if (serverTier != null) {
                    _state.value = _state.value.copy(activeTier = serverTier)
                }
            }

            "ping" -> {
                val sentTs = payload["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                val rtt = (System.currentTimeMillis() - sentTs).coerceIn(1L, 999L).toInt()
                _state.value = _state.value.copy(
                    latencyMs = rtt,
                    statusMessage = "Connected — LAN ${rtt}ms"
                )
                sendEnvelope("pong", buildJsonObject { put("ts", sentTs) })
            }

            "command_dispatch" -> {
                val eventId = payload["event_id"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()
                val transcript = payload["transcript"]?.jsonPrimitive?.contentOrNull ?: return
                val tier = AiTier.fromRaw(payload["ai_tier"]?.jsonPrimitive?.contentOrNull)
                val dryRun = payload["dry_run"]?.jsonPrimitive?.booleanOrNull ?: false
                val preApproved = payload["approved"]?.jsonPrimitive?.booleanOrNull ?: false
                val plan = payload["plan"]?.jsonObject?.let {
                    runCatching { SideKickJson.decodeFromString<ActionPlanDto>(it.toString()) }.getOrNull()
                }
                if (plan != null) {
                    activeCommandJob?.cancel()
                    activeCommandJob = scope.launch {
                        processPlan(eventId, transcript, "pc", tier, plan, dryRun, preApproved = preApproved)
                    }
                }
            }

            "notification_reply" -> {
                val key = payload["key"]?.jsonPrimitive?.contentOrNull ?: return
                val msg = payload["message"]?.jsonPrimitive?.contentOrNull ?: return
                val appName = payload["app_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sender = payload["sender"]?.jsonPrimitive?.contentOrNull.orEmpty()
                scope.launch {
                    withShortWakeLock("NotifReply") {
                        val listener = SideKickNotificationListener.instance
                        val (ok, detail) = if (listener == null) {
                            false to "Enable Notification Mirror on phone to reply"
                        } else {
                            val primary = listener.replyToNotification(key, msg)
                            if (!primary.first && sender.isNotBlank()) {
                                val alt = SideKickNotificationListener.findReplyable(sender, appName)
                                if (alt != null) listener.replyToNotification(alt.info.key, msg) else primary
                            } else primary
                        }
                        sendEnvelope("notification_reply_result", buildJsonObject {
                            put("key", key)
                            put("ok", ok)
                            put("detail", detail)
                        })
                    }
                }
            }

            "notification_dismiss" -> {
                val key = payload["key"]?.jsonPrimitive?.contentOrNull ?: return
                SideKickNotificationListener.instance?.dismissByKey(key)
            }

            "clipboard_push" -> {
                val text = payload["text"]?.jsonPrimitive?.contentOrNull ?: return
                scope.launch(Dispatchers.Main) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("SideKick", text))
                }
                scope.launch {
                    dao.upsertActivity(
                        ActivityEntity(
                            id = UUID.randomUUID().toString(),
                            ts = System.currentTimeMillis(),
                            source = "pc",
                            transcript = "Clipboard received from PC (${text.length} chars)",
                            status = "completed",
                            aiTier = AiTier.LOCAL_RULE.name,
                            spokenReply = "Copied to Android clipboard.",
                            stepsSummary = "Clipboard updated",
                            planJson = null,
                            requiresConfirmation = false,
                            dryRun = false
                        )
                    )
                }
            }

            "quick_note" -> {
                val id = payload["id"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()
                val title = payload["title"]?.jsonPrimitive?.contentOrNull ?: "Quick Note"
                val body = payload["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val isUrl = payload["is_url"]?.jsonPrimitive?.booleanOrNull ?: false
                scope.launch {
                    dao.upsertPinned(
                        PinnedItemEntity(
                            id = id,
                            title = title,
                            body = body,
                            isUrl = isUrl,
                            sourceDevice = payload["source_device"]?.jsonPrimitive?.contentOrNull ?: "pc",
                            ts = System.currentTimeMillis()
                        )
                    )
                    dao.upsertActivity(
                        ActivityEntity(
                            id = UUID.randomUUID().toString(),
                            ts = System.currentTimeMillis(),
                            source = "pc",
                            transcript = "Quick Note from PC: $title",
                            status = "completed",
                            aiTier = AiTier.LOCAL_RULE.name,
                            spokenReply = body.ifBlank { title },
                            stepsSummary = "Saved to Widgets & Rules",
                            planJson = null,
                            requiresConfirmation = false,
                            dryRun = false
                        )
                    )
                    runCatching { PinnedOutputWidget().updateAll(context) }
                }
            }

            "pc_control_result" -> {
                val detail = payload["detail"]?.jsonPrimitive?.contentOrNull ?: "Done"
                val shotPath = payload["screenshot_path"]?.jsonPrimitive?.contentOrNull
                _state.value = _state.value.copy(killFeedback = detail)
                scope.launch {
                    if (!shotPath.isNullOrBlank()) {
                        downloadPcScreenshot(currentConfig)
                    }
                    delay(2200L)
                    if (_state.value.killFeedback == detail) {
                        _state.value = _state.value.copy(killFeedback = null)
                    }
                }
            }

            "pc_media_status" -> {
                _state.value = _state.value.copy(
                    nowPlayingTitle = payload["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    nowPlayingArtist = payload["artist"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    nowPlayingApp = payload["app"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    isMediaPlaying = payload["playing"]?.jsonPrimitive?.booleanOrNull ?: false
                )
            }

            "pc_health" -> {
                _state.value = _state.value.copy(
                    pcHealth = PcHealthState(
                        acOnline = payload["ac_online"]?.jsonPrimitive?.booleanOrNull ?: true,
                        batteryPct = payload["battery_pct"]?.jsonPrimitive?.intOrNull ?: 100,
                        ramUsedPct = payload["ram_used_pct"]?.jsonPrimitive?.intOrNull ?: 0,
                        ollamaOnline = payload["ollama_online"]?.jsonPrimitive?.booleanOrNull ?: false,
                        laptopRecommended = payload["laptop_llm_recommended"]?.jsonPrimitive?.booleanOrNull ?: false,
                        skipReason = payload["skip_reason"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    )
                )
            }

            "custom_rules_sync" -> {
                val arr = payload["items"]?.jsonArray ?: return
                val items = arr.mapNotNull { el ->
                    runCatching {
                        val o = el.jsonObject
                        CustomRuleEntity(
                            id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                            phrase = o["phrase"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                            normalizedPhrase = o["normalized_phrase"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            planJson = o["plan_json"]?.toString() ?: "{}",
                            createdBy = o["created_by"]?.jsonPrimitive?.contentOrNull ?: "pc",
                            useCount = o["use_count"]?.jsonPrimitive?.intOrNull ?: 0,
                            createdTs = o["created_ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                        )
                    }.getOrNull()
                }
                scope.launch {
                    dao.clearCustomRules()
                    if (items.isNotEmpty()) dao.upsertCustomRules(items)
                }
            }

            "pc_notification" -> {
                val title = payload["title"]?.jsonPrimitive?.contentOrNull ?: "PC Alert"
                val body = payload["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val appName = payload["app_name"]?.jsonPrimitive?.contentOrNull ?: "SideKick PC"
                postPcMirrorNotification(appName, title, body)
            }

            "timeline_delete" -> {
                val id = payload["id"]?.jsonPrimitive?.contentOrNull ?: return
                scope.launch { dao.deleteActivity(id) }
            }

            "timeline_clear" -> {
                scope.launch { dao.clearActivities() }
            }

            "automations_sync" -> {
                val arr = payload["items"]?.jsonArray ?: return
                val items = arr.mapNotNull { el ->
                    runCatching {
                        val o = el.jsonObject
                        AutomationEntity(
                            id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                            name = o["name"]?.jsonPrimitive?.contentOrNull ?: "Automation",
                            enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                            target = o["target"]?.jsonPrimitive?.contentOrNull ?: "pc",
                            triggerType = o["trigger_type"]?.jsonPrimitive?.contentOrNull ?: "manual",
                            triggerConfigJson = o["trigger_config"]?.toString() ?: "{}",
                            actionCommand = o["action_command"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            actionStepsJson = o["action_steps"]?.toString() ?: "[]",
                            createdBy = o["created_by"]?.jsonPrimitive?.contentOrNull ?: "pc",
                            lastRunTs = o["last_run_ts"]?.jsonPrimitive?.longOrNull,
                            runCount = o["run_count"]?.jsonPrimitive?.intOrNull ?: 0,
                            createdTs = o["created_ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                        )
                    }.getOrNull()
                }
                scope.launch {
                    dao.clearAutomations()
                    if (items.isNotEmpty()) dao.upsertAutomations(items)
                }
            }

            "clipboard_image_push" -> {
                val clipId = payload["id"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()
                val dlPath = payload["download_path"]?.jsonPrimitive?.contentOrNull ?: return
                scope.launch {
                    showFeedback("Receiving image from PC...", FeedbackTone.INFO, 3000L)
                    val ok = runCatching {
                        val req = Request.Builder()
                            .url("${activeBaseUrl()}$dlPath")
                            .addHeader("Authorization", "Bearer ${currentConfig.token}")
                            .get()
                            .build()
                        okHttp.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("HTTP ${resp.code}")
                            val bytes = resp.body?.bytes() ?: error("Empty image")
                            val dir = File(context.cacheDir, "screenshots").apply { mkdirs() }
                            val file = File(dir, "clip_${clipId.take(8)}.png")
                            file.writeBytes(bytes)
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                            launch(Dispatchers.Main) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "SideKick Image", uri))
                            }
                        }
                    }.isSuccess
                    if (ok) showFeedback("Image copied to clipboard ✓", FeedbackTone.SUCCESS)
                    else showFeedback("Failed to receive clipboard image", FeedbackTone.ERROR)
                }
            }

            "file_incoming" -> {
                val filename = payload["filename"]?.jsonPrimitive?.contentOrNull ?: "file.bin"
                val mime = payload["mime_type"]?.jsonPrimitive?.contentOrNull ?: "application/octet-stream"
                val dlPath = payload["download_path"]?.jsonPrimitive?.contentOrNull ?: return
                scope.launch {
                    showFeedback("Downloading $filename...", FeedbackTone.INFO, 5000L)
                    val res = downloadIncomingFile(filename, mime, dlPath)
                    if (res.isSuccess) showFeedback("Saved $filename to Downloads/SideKick ✓", FeedbackTone.SUCCESS, 3000L)
                    else showFeedback("Download failed: $filename", FeedbackTone.ERROR)
                }
            }

            "pinned_sync" -> {
                val arr = payload["items"]?.jsonArray ?: return
                scope.launch {
                    for (el in arr) {
                        runCatching {
                            val o = el.jsonObject
                            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@runCatching
                            val title = o["title"]?.jsonPrimitive?.contentOrNull ?: "Pinned"
                            val body = o["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val isUrl = o["is_url"]?.jsonPrimitive?.booleanOrNull ?: false
                            val src = o["source_device"]?.jsonPrimitive?.contentOrNull ?: "pc"
                            val ts = o["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
                            dao.upsertPinned(PinnedItemEntity(id, title, body, isUrl, src, ts))
                        }
                    }
                    runCatching { PinnedOutputWidget().updateAll(context) }
                }
            }

            "pinned_delete" -> {
                val id = payload["id"]?.jsonPrimitive?.contentOrNull ?: return
                scope.launch {
                    dao.deletePinned(id)
                    runCatching { PinnedOutputWidget().updateAll(context) }
                }
            }

            "ai_config_sync" -> {
                payload["remote_host"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { rIp ->
                    if (rIp != currentConfig.remoteHost) scope.launch { prefs.saveRemoteHost(rIp) }
                }
                payload["active_tier"]?.jsonPrimitive?.contentOrNull?.let {
                    _state.value = _state.value.copy(activeTier = AiTier.fromRaw(it))
                }
                scope.launch {
                    prefs.saveAiConfig(
                        ollamaEndpoint = payload["ollama_endpoint"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        ollamaModel = payload["ollama_model"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        cloud1Model = payload["cloud1_model"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        geminiApiKey = payload["gemini_api_key"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        cloud2Endpoint = payload["cloud2_endpoint"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        cloud2Model = payload["cloud2_model"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        cloud2ApiKey = payload["cloud2_api_key"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    )
                }
            }

            "kill_switch" -> {
                activeCommandJob?.cancel()
                activeCommandJob = null
                AndroidInferenceRouter.cancelInFlight()
                SideKickAccessibilityService.cancelCurrentAutomation()
                _state.value = _state.value.copy(
                    pendingConfirmation = null,
                    killFeedback = "Stopped — active tasks & mic cancelled"
                )
                scope.launch {
                    dao.abortActiveActivities()
                    delay(2500L)
                    if (_state.value.killFeedback != null) {
                        _state.value = _state.value.copy(killFeedback = null)
                    }
                }
            }
        }
    }

    private suspend fun executeWithSmartUnlock(plan: ActionPlanDto): Pair<com.safin.sidekick.actions.ExecutionOutcome, Boolean> {
        var relockAfter = false
        if (keyguardManager.isKeyguardLocked && !keyguardManager.isDeviceLocked) {
            // Samsung Extend Unlock (trusted Bluetooth laptop): auto-wake, run, and re-lock!
            val unlocked = withTimeoutOrNull(2500L) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    WakeUnlockActivity.tryWakeAndUnlock(context) { ok ->
                        if (cont.isActive) cont.resume(ok)
                    }
                }
            } ?: false
            if (unlocked) {
                relockAfter = true
                delay(350L)
            }
        }
        val outcome = ActionExecutor.execute(
            context = context,
            dao = dao,
            config = currentConfig,
            plan = plan,
            onPcControl = { cmd, value ->
                sendPcControl(cmd, value)
                "Sent PC command: $cmd"
            },
            onOpenPcApp = { app, url ->
                openPcApp(app, url)
                "Opened on PC: ${app.ifBlank { url }}"
            },
            onCreateAutomation = { step ->
                val name = step["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { "Automation" } ?: "Automation"
                val target = step["target"]?.jsonPrimitive?.contentOrNull ?: "pc"
                val triggerType = step["trigger_type"]?.jsonPrimitive?.contentOrNull ?: "manual"
                val triggerCfg = step["trigger_config"]?.toString() ?: "{}"
                val actionCmd = step["action_command"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val actionSteps = step["action_steps"]?.toString() ?: "[]"
                createAutomation(name, target, triggerType, triggerCfg, actionCmd, actionSteps)
                "Created ${target.uppercase()} automation: $name"
            },
            onRunAutomation = { ref ->
                runAutomation(ref)
                "Triggered automation: $ref"
            },
            onManageAutomation = { op, ref ->
                manageAutomationByVoice(op, ref)
            },
            onPinnedCreated = { item ->
                sendEnvelope("quick_note", buildJsonObject {
                    put("id", item.id)
                    put("title", item.title)
                    put("body", item.body)
                    put("is_url", item.isUrl)
                    put("source_device", "phone")
                })
            }
        )
        if (relockAfter && !outcome.deferredForUnlock) {
            delay(800L)
            SideKickAccessibilityService.instance?.lockScreenNow()
        }
        return outcome to relockAfter
    }

    fun showFeedback(message: String, tone: FeedbackTone = FeedbackTone.SUCCESS, durationMs: Long = 2200L) {
        _state.value = _state.value.copy(killFeedback = message, feedbackTone = tone)
        scope.launch {
            delay(durationMs)
            if (_state.value.killFeedback == message) {
                _state.value = _state.value.copy(killFeedback = null)
            }
        }
    }

    private fun sendPinnedSnapshot() {
        scope.launch {
            val items = runCatching { dao.listPinnedOnce() }.getOrDefault(emptyList())
            if (items.isEmpty()) return@launch
            val arr = kotlinx.serialization.json.buildJsonArray {
                items.forEach { p ->
                    add(buildJsonObject {
                        put("id", p.id)
                        put("title", p.title)
                        put("body", p.body)
                        put("is_url", p.isUrl)
                        put("source_device", p.sourceDevice)
                        put("ts", p.ts)
                    })
                }
            }
            sendEnvelope("pinned_sync", buildJsonObject { put("items", arr) })
        }
    }

    fun deletePinnedItem(id: String) {
        scope.launch {
            dao.deletePinned(id)
            runCatching { PinnedOutputWidget().updateAll(context) }
            sendEnvelope("pinned_delete", buildJsonObject { put("id", id) })
            showFeedback("Pinned item removed ✓", FeedbackTone.SUCCESS)
        }
    }

    fun pushClipboardImageToPc(uri: Uri) {
        if (!currentConfig.isPaired) {
            showFeedback("Pair with PC first", FeedbackTone.ERROR)
            return
        }
        scope.launch {
            showFeedback("Pushing image to PC...", FeedbackTone.INFO, 4000L)
            val res = runCatching {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Could not read image")
                val tmp = File(File(context.cacheDir, "screenshots").apply { mkdirs() }, "upload_clip.png")
                tmp.writeBytes(bytes)
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("file", "phone_image.png", tmp.asRequestBody("image/png".toMediaType()))
                    .build()
                val req = Request.Builder()
                    .url("${activeBaseUrl()}/api/clipboard/from-phone-image")
                    .addHeader("Authorization", "Bearer ${currentConfig.token}")
                    .post(body)
                    .build()
                okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                }
                tmp.delete()
            }
            if (res.isSuccess) showFeedback("Image pushed to Windows clipboard ✓", FeedbackTone.SUCCESS)
            else showFeedback("Image push failed", FeedbackTone.ERROR)
        }
    }

    fun uploadFilesToPc(uris: List<Uri>) {
        if (!currentConfig.isPaired) {
            showFeedback("Pair with PC first", FeedbackTone.ERROR)
            return
        }
        if (uris.isEmpty()) return
        scope.launch {
            for (uri in uris) {
                val displayName = resolveDisplayName(uri) ?: "file_${System.currentTimeMillis()}.bin"
                val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
                showFeedback("Sending $displayName...", FeedbackTone.INFO, 6000L)
                val ok = runCatching {
                    val tmp = File(File(context.cacheDir, "transfers").apply { mkdirs() }, displayName)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("Cannot read file")
                    val body = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("file", displayName, tmp.asRequestBody(mime.toMediaType()))
                        .build()
                    val req = Request.Builder()
                        .url("${activeBaseUrl()}/api/files/upload-from-phone")
                        .addHeader("Authorization", "Bearer ${currentConfig.token}")
                        .post(body)
                        .build()
                    okHttp.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    }
                    tmp.delete()
                }.isSuccess
                if (ok) showFeedback("Sent $displayName to PC ✓", FeedbackTone.SUCCESS)
                else showFeedback("Failed to send $displayName", FeedbackTone.ERROR)
            }
        }
    }

    private fun downloadIncomingFile(filename: String, mime: String, dlPath: String): Result<Unit> = runCatching {
        val req = Request.Builder()
            .url("${activeBaseUrl()}$dlPath")
            .addHeader("Authorization", "Bearer ${currentConfig.token}")
            .get()
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val stream = resp.body?.byteStream() ?: error("Empty body")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, filename)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/SideKick")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Could not create download entry")
                resolver.openOutputStream(uri)?.use { out -> stream.copyTo(out) } ?: error("No output stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SideKick")
                    .apply { mkdirs() }
                File(dir, filename).outputStream().use { out -> stream.copyTo(out) }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun sendPcControl(command: String, value: Int? = null) {
        if (command == "screenshot") {
            downloadPcScreenshot(currentConfig)
            return
        }
        val payload = buildJsonObject {
            put("command", command)
            if (value != null) put("value", value)
        }
        val ok = sendEnvelope("pc_control", payload)
        if (!ok) {
            showFeedback("PC offline — reconnect first", FeedbackTone.ERROR, 2000L)
        }
    }

    fun openPcApp(appName: String = "", url: String = "") {
        sendEnvelope("open_pc_app", buildJsonObject {
            put("app_name", appName)
            put("url", url)
        })
    }

    fun sendMouseMove(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        sendEnvelope("m", buildJsonObject {
            put("x", dx)
            put("y", dy)
        })
    }

    fun sendMouseClick(button: String = "left", doubleClick: Boolean = false) {
        sendEnvelope("pc_mouse_click", buildJsonObject {
            put("button", button)
            put("double", doubleClick)
        })
    }

    fun sendMouseScroll(delta: Int) {
        if (delta == 0) return
        sendEnvelope("pc_mouse_scroll", buildJsonObject {
            put("delta", delta)
        })
    }

    fun pinAsLocalRule(phrase: String, planJson: String) {
        val norm = phrase.lowercase().replace(Regex("[^a-z0-9\\s]"), "").trim()
        if (norm.isBlank() || planJson.isBlank()) return
        val id = UUID.randomUUID().toString()
        scope.launch {
            dao.upsertCustomRule(
                CustomRuleEntity(
                    id = id,
                    phrase = phrase.trim(),
                    normalizedPhrase = norm,
                    planJson = planJson,
                    createdBy = "phone",
                    useCount = 0,
                    createdTs = System.currentTimeMillis()
                )
            )
            runCatching {
                val planEl = SideKickJson.parseToJsonElement(planJson)
                sendEnvelope("custom_rule_pin", buildJsonObject {
                    put("phrase", phrase.trim())
                    put("plan_json", planEl)
                })
            }
            showFeedback("Pinned as Local Rule ✓", FeedbackTone.SUCCESS)
        }
    }

    fun deleteCustomRule(id: String) {
        scope.launch {
            dao.deleteCustomRule(id)
            sendEnvelope("custom_rule_delete", buildJsonObject { put("id", id) })
            showFeedback("Pinned rule removed", FeedbackTone.INFO)
        }
    }

    fun retryQueuedCommand(item: QueuedCommandEntity, config: PairingConfig) {
        scope.launch {
            dao.updateQueuedStatus(item.id, "retried")
            sendPhoneCommand(item.transcript, config)
        }
    }

    fun cancelQueuedCommand(id: String) {
        scope.launch {
            dao.deleteQueuedCommand(id)
            showFeedback("Queued command removed", FeedbackTone.INFO)
        }
    }

    private fun postPcMirrorNotification(appName: String, title: String, body: String) {
        val channelId = "sidekick_pc_alerts"
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val existing = nm.getNotificationChannel(channelId)
            if (existing == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "SideKick PC Alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Live Windows notifications and automation alerts from your PC"
                    }
                )
            }
        }
        val canPost = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (canPost) {
            val notif = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(if (appName.isNotBlank() && appName != title) "$appName · $title" else title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
            nm.notify((System.currentTimeMillis() and 0x7FFFFFFF).toInt(), notif)
        } else {
            showFeedback("$title: ${body.take(60)}", FeedbackTone.INFO, 3000L)
        }
    }

    fun downloadPcScreenshot(config: PairingConfig) {
        if (!config.isPaired) {
            showFeedback("Pair with PC first")
            return
        }
        scope.launch {
            showFeedback("Capturing PC screen...", FeedbackTone.INFO, 4000L)
            val result = runCatching {
                val req = Request.Builder()
                    .url("${activeBaseUrl()}/api/pc/screenshot")
                    .get()
                    .build()
                okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val bytes = resp.body?.bytes() ?: error("Empty image")
                    if (bytes.isEmpty()) error("Empty image")
                    val dir = File(context.cacheDir, "screenshots").apply { mkdirs() }
                    val out = File(dir, "pc_screenshot.jpg")
                    out.writeBytes(bytes)
                    _state.value = _state.value.copy(
                        latestScreenshotPath = out.absolutePath,
                        screenshotTimestamp = System.currentTimeMillis()
                    )
                }
            }
            if (result.isSuccess) {
                showFeedback("Screenshot captured")
            } else {
                showFeedback("Could not capture PC screenshot")
            }
        }
    }

    fun deletePcScreenshot() {
        runCatching { _state.value.latestScreenshotPath?.let { File(it).delete() } }
        runCatching { File(context.cacheDir, "pc_screenshot.jpg").delete() }
        runCatching { File(File(context.cacheDir, "screenshots"), "pc_screenshot.jpg").delete() }
        _state.value = _state.value.copy(
            latestScreenshotPath = null,
            screenshotTimestamp = 0L
        )
        showFeedback("Screenshot deleted")
    }

    private suspend fun processPlan(
        eventId: String,
        transcript: String,
        source: String,
        tier: AiTier,
        plan: ActionPlanDto,
        dryRun: Boolean,
        preApproved: Boolean = false
    ) {
        _state.value = _state.value.copy(activeTier = tier)
        val planStr = SideKickJson.encodeToString(plan)
        val now = System.currentTimeMillis()

        if (dryRun) {
            saveAndSync(eventId, now, source, transcript, "dry_run", tier, plan.spokenReply, listOf("Dry-run preview"), planStr, false, true)
            return
        }

        // Origin-side Safety Gate: prompt on phone for sleep_pc or (when toggled) messages.
        val msgActions = setOf("draft_sms", "send_sms", "draft_whatsapp", "send_app_message", "reply_notification")
        val hasMsgStep = plan.steps.any { it["action"]?.jsonPrimitive?.contentOrNull in msgActions }
        val needsConfirm = (plan.requiresConfirmation || (currentConfig.confirmBeforeMessages && hasMsgStep)) && !preApproved
        if (needsConfirm) {
            _state.value = _state.value.copy(pendingConfirmation = PendingConfirmation(eventId, transcript, tier, plan))
            saveAndSync(eventId, now, source, transcript, "awaiting_confirmation", tier, plan.spokenReply, listOf("Awaiting approval on phone"), planStr, true, false)
            return
        }

        if (!coroutineContext.isActive) return
        val wl = runCatching {
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SideKick::ExecPlan").apply {
                acquire(15_000L)
            }
        }.getOrNull()
        val (outcome, relocked) = try {
            executeWithSmartUnlock(plan)
        } finally {
            runCatching { if (wl?.isHeld == true) wl.release() }
        }
        if (!coroutineContext.isActive) return

        val finalLogs = if (relocked) outcome.logs + "Auto-unlocked via PC trust & re-locked" else outcome.logs
        if (outcome.deferredForUnlock) {
            pendingUnlockQueue.add(QueuedUnlockPlan(eventId, transcript, source, tier, plan))
            saveAndSync(eventId, now, source, transcript, "queued", tier, "Queued for unlock: ${plan.spokenReply}", finalLogs, planStr, false, false)
        } else {
            saveAndSync(eventId, now, source, transcript, "completed", tier, plan.spokenReply, finalLogs, planStr, false, false)
        }
    }

    private suspend fun saveAndSync(
        id: String,
        ts: Long,
        source: String,
        transcript: String,
        status: String,
        tier: AiTier,
        reply: String,
        steps: List<String>,
        planJson: String?,
        reqConfirm: Boolean,
        dryRun: Boolean
    ) {
        dao.upsertActivity(
            ActivityEntity(
                id = id, ts = ts, source = source, transcript = transcript,
                status = status, aiTier = tier.name, spokenReply = reply,
                stepsSummary = steps.joinToString(" · "), planJson = planJson,
                requiresConfirmation = reqConfirm, dryRun = dryRun
            )
        )
        val dto = TimelineEventDto(
            id = id, ts = ts, source = source, transcript = transcript,
            status = status, aiTier = tier.name, spokenReply = reply,
            stepsStatus = steps.map { StepStatus(it, if (status == "completed") "done" else "active", ts) },
            requiresConfirmation = reqConfirm, dryRun = dryRun
        )
        if (!sendEnvelope("timeline_upsert", SideKickJson.encodeToJsonElement(dto).jsonObject) && currentConfig.isPaired) {
            postTimelineFallback(dto)
        }
    }

    fun approvePending() {
        val pending = _state.value.pendingConfirmation ?: return
        _state.value = _state.value.copy(pendingConfirmation = null)
        scope.launch {
            val (outcome, _) = executeWithSmartUnlock(pending.plan)
            if (outcome.deferredForUnlock) {
                pendingUnlockQueue.add(QueuedUnlockPlan(pending.eventId, pending.transcript, "phone", pending.tier, pending.plan))
            }
            saveAndSync(
                pending.eventId, System.currentTimeMillis(), "phone", pending.transcript,
                if (outcome.deferredForUnlock) "queued" else "completed",
                pending.tier, pending.plan.spokenReply, outcome.logs,
                SideKickJson.encodeToString(pending.plan), false, false
            )
        }
    }

    fun cancelPending() {
        val pending = _state.value.pendingConfirmation ?: return
        _state.value = _state.value.copy(pendingConfirmation = null)
        scope.launch {
            saveAndSync(
                pending.eventId, System.currentTimeMillis(), "phone", pending.transcript,
                "aborted", pending.tier, "Cancelled by user.", listOf("Cancelled"), null, false, false
            )
        }
    }

    fun sendPhoneCommand(
        transcript: String,
        config: PairingConfig,
        onResult: ((String) -> Unit)? = null
    ) {
        activeCommandJob?.cancel()
        val id = UUID.randomUUID().toString()
        activeCommandJob = scope.launch {
            val recent = runCatching { dao.observeActivities().first() }.getOrDefault(emptyList())
            val history = recent
                .take(10)
                .reversed()
                .flatMap { ev ->
                    buildList {
                        if (ev.transcript.isNotBlank() && !ev.transcript.startsWith("Stop / Kill Switch")) {
                            add("user" to ev.transcript)
                            if (ev.spokenReply.isNotBlank()) add("assistant" to ev.spokenReply)
                        }
                    }
                }
            val routerCtx = RouterContext(
                history = history.takeLast(10),
                notifications = SideKickNotificationListener.listActive().take(8)
            )
            dao.upsertActivity(
                ActivityEntity(
                    id = id, ts = System.currentTimeMillis(), source = "phone",
                    transcript = transcript, status = "pending", aiTier = _state.value.activeTier.name,
                    spokenReply = "Routing command...", stepsSummary = "Thinking...",
                    planJson = null, requiresConfirmation = false, dryRun = config.dryRun
                )
            )
            val rules = runCatching { dao.listCustomRulesOnce() }.getOrDefault(emptyList())
            val routed = AndroidInferenceRouter.route(
                context = context,
                config = config,
                transcript = transcript,
                routerContext = routerCtx,
                customRules = rules,
                pcHealth = _state.value.pcHealth
            )
            if (!coroutineContext.isActive) return@launch
            _state.value = _state.value.copy(
                lastTier = routed.tier,
                lastLatencyMs = routed.latencyMs
            )
            if (routed.tier == AiTier.QUEUED) {
                val now = System.currentTimeMillis()
                dao.upsertQueuedCommand(
                    QueuedCommandEntity(
                        id = id,
                        transcript = transcript,
                        source = "phone",
                        planJson = null,
                        status = "queued",
                        reason = "No AI tier available",
                        createdTs = now,
                        expiresTs = now + 15 * 60 * 1000L
                    )
                )
            }
            processPlan(id, transcript, "phone", routed.tier, routed.plan, config.dryRun)
            onResult?.invoke(routed.plan.spokenReply.ifBlank { "Done" })
        }
    }

    fun deleteActivity(id: String) {
        scope.launch {
            dao.deleteActivity(id)
            sendEnvelope("timeline_delete", buildJsonObject { put("id", id) })
        }
    }

    fun clearActivities() {
        scope.launch {
            dao.clearActivities()
            sendEnvelope("timeline_clear", buildJsonObject {})
        }
    }

    fun pushClipboardToPc(text: String) {
        if (text.isBlank()) return
        val ok = sendEnvelope("clipboard_push", buildJsonObject {
            put("text", text)
            put("source_device", Build.MODEL)
        })
        scope.launch {
            dao.upsertActivity(
                ActivityEntity(
                    id = UUID.randomUUID().toString(),
                    ts = System.currentTimeMillis(),
                    source = "phone",
                    transcript = "Clipboard Push → PC (${text.length} chars)",
                    status = if (ok) "completed" else "queued",
                    aiTier = if (ok) AiTier.LOCAL_RULE.name else AiTier.QUEUED.name,
                    spokenReply = if (ok) "Sent to Windows clipboard." else "PC offline.",
                    stepsSummary = if (ok) "Delivered over LAN" else "Queued",
                    planJson = null, requiresConfirmation = false, dryRun = false
                )
            )
        }
    }

    fun sendQuickNoteToPc(title: String, body: String) {
        val id = UUID.randomUUID().toString()
        val isUrl = body.startsWith("http://") || body.startsWith("https://")
        scope.launch {
            dao.upsertPinned(PinnedItemEntity(id, title, body, isUrl, Build.MODEL, System.currentTimeMillis()))
            runCatching { PinnedOutputWidget().updateAll(context) }
            sendEnvelope("quick_note", buildJsonObject {
                put("id", id); put("title", title); put("body", body)
                put("is_url", isUrl); put("source_device", Build.MODEL)
            })
        }
    }

    fun createAutomation(
        name: String,
        target: String,
        triggerType: String,
        triggerConfigJson: String,
        actionCommand: String,
        actionStepsJson: String = "[]"
    ) {
        val entity = AutomationEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim().take(120),
            enabled = true,
            target = target.lowercase().takeIf { it in setOf("pc", "phone", "both") } ?: "pc",
            triggerType = triggerType.lowercase(),
            triggerConfigJson = triggerConfigJson.ifBlank { "{}" },
            actionCommand = actionCommand.trim().take(400),
            actionStepsJson = actionStepsJson.ifBlank { "[]" },
            createdBy = "phone",
            lastRunTs = null,
            runCount = 0,
            createdTs = System.currentTimeMillis()
        )
        scope.launch {
            dao.upsertAutomation(entity)
            val cfgEl = runCatching { SideKickJson.parseToJsonElement(entity.triggerConfigJson) }
                .getOrDefault(buildJsonObject {})
            val stepsEl = runCatching { SideKickJson.parseToJsonElement(entity.actionStepsJson) }
                .getOrDefault(kotlinx.serialization.json.buildJsonArray {})
            sendEnvelope("automation_upsert", buildJsonObject {
                put("id", entity.id)
                put("name", entity.name)
                put("enabled", entity.enabled)
                put("target", entity.target)
                put("trigger_type", entity.triggerType)
                put("trigger_config", cfgEl)
                put("action_command", entity.actionCommand)
                put("action_steps", stepsEl)
                put("created_by", "phone")
            })
            showFeedback("Automation saved: ${entity.name}")
        }
    }

    fun toggleAutomation(id: String, enabled: Boolean) {
        scope.launch {
            val all = dao.listAutomationsOnce()
            all.firstOrNull { it.id == id }?.let { dao.upsertAutomation(it.copy(enabled = enabled)) }
            sendEnvelope("automation_toggle", buildJsonObject {
                put("id", id)
                put("enabled", enabled)
            })
        }
    }

    fun deleteAutomation(id: String) {
        scope.launch {
            dao.deleteAutomation(id)
            sendEnvelope("automation_delete", buildJsonObject { put("id", id) })
            showFeedback("Automation deleted")
        }
    }

    fun runAutomation(nameOrId: String) {
        scope.launch {
            val sent = sendEnvelope("automation_run", buildJsonObject {
                put("name_or_id", nameOrId)
            })
            if (!sent) {
                showFeedback("PC offline — cannot trigger remote automation")
            } else {
                showFeedback("Automation triggered")
            }
        }
    }

    private suspend fun manageAutomationByVoice(op: String, ref: String): String {
        val list = dao.listAutomationsOnce()
        if (op == "list") {
            return if (list.isEmpty()) "No automations configured."
            else "Automations: " + list.joinToString(", ") { "${it.name} [${if (it.enabled) "on" else "off"}]" }
        }
        val match = list.firstOrNull { it.id == ref }
            ?: list.firstOrNull { it.name.equals(ref, ignoreCase = true) }
            ?: list.firstOrNull { it.name.contains(ref, ignoreCase = true) }
            ?: return "Automation not found: $ref"
        return when (op) {
            "enable" -> {
                toggleAutomation(match.id, true)
                "Enabled automation: ${match.name}"
            }
            "disable" -> {
                toggleAutomation(match.id, false)
                "Disabled automation: ${match.name}"
            }
            "delete" -> {
                deleteAutomation(match.id)
                "Deleted automation: ${match.name}"
            }
            else -> "Unknown automation op: $op"
        }
    }

    fun triggerKillSwitch() {
        activeCommandJob?.cancel()
        activeCommandJob = null
        pendingUnlockQueue.clear()
        AndroidInferenceRouter.cancelInFlight()
        SideKickAccessibilityService.cancelCurrentAutomation()
        _state.value = _state.value.copy(
            pendingConfirmation = null,
            killFeedback = "Stopped — active tasks & mic cancelled"
        )
        val payload = buildJsonObject {
            put("reason", "Phone Kill Switch")
            put("source_device", Build.MODEL)
        }
        val sentWs = sendEnvelope("kill_switch", payload)
        scope.launch {
            dao.abortActiveActivities()
            dao.upsertActivity(
                ActivityEntity(
                    id = UUID.randomUUID().toString(),
                    ts = System.currentTimeMillis(),
                    source = "phone",
                    transcript = "Stop / Kill Switch triggered",
                    status = "aborted",
                    aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Active tasks, AI calls & mic cancelled.",
                    stepsSummary = if (sentWs) "Sent to PC over LAN" else "Local abort (trying PC HTTP)",
                    planJson = null,
                    requiresConfirmation = false,
                    dryRun = false
                )
            )
            if (!sentWs && currentConfig.isPaired) {
                runCatching {
                    val body = payload.toString().toRequestBody("application/json".toMediaType())
                    val req = Request.Builder()
                        .url("${activeBaseUrl()}/api/kill")
                        .post(body)
                        .build()
                    okHttp.newCall(req).execute().close()
                }
            }
            delay(2500L)
            if (_state.value.killFeedback != null) {
                _state.value = _state.value.copy(killFeedback = null)
            }
        }
    }

    private fun postTimelineFallback(dto: TimelineEventDto) {
        runCatching {
            val body = SideKickJson.encodeToString(dto).toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("${activeBaseUrl()}/api/timeline/sync")
                .addHeader("Authorization", "Bearer ${currentConfig.token}")
                .post(body).build()
            okHttp.newCall(req).execute().close()
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    private fun startMdnsDiscovery() {
        if (nsdListener != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType.contains("_sidekick._tcp")) {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val hostAddr = info.host as? Inet4Address ?: return
                            val ip = hostAddr.hostAddress ?: return
                            if (ip.startsWith("127.") || ip.startsWith("169.254.")) return
                            if (currentConfig.isPaired && (ip != currentConfig.host || info.port != currentConfig.port)) {
                                scope.launch { prefs.updateHost(ip, info.port) }
                            }
                        }
                    })
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        runCatching {
            nsdManager.discoverServices("_sidekick._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            nsdListener = listener
        }
    }

    private fun stopMdnsDiscovery() {
        nsdListener?.let { runCatching { nsdManager.stopServiceDiscovery(it) } }
        nsdListener = null
    }
}
