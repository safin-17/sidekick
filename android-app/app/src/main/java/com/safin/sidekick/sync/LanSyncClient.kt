package com.safin.sidekick.sync

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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
import com.safin.sidekick.ai.RouterContext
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
import okhttp3.WebSocketListener
import java.net.Inet4Address
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

enum class LanConnectionState { LAN, CLOUD, OFFLINE }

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
    val latestScreenshotPath: String? = null,
    val screenshotTimestamp: Long = 0L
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
    private val socketLock = Any()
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
        val url = "ws://${config.host}:${config.port}/ws/phone?token=${config.token}"
        val request = Request.Builder().url(url).build()
        _state.value = _state.value.copy(
            statusMessage = "Connecting...",
            pcDeviceName = config.pcDeviceName
        )

        var createdSocket: WebSocket? = null
        createdSocket = okHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== ws) return
                retryDelayMs = 2000L
                _state.value = _state.value.copy(
                    connectionState = LanConnectionState.LAN,
                    latencyMs = _state.value.latencyMs ?: 14,
                    statusMessage = "Connected — LAN ${_state.value.latencyMs ?: 14}ms",
                    activeTier = AndroidInferenceRouter.computeEffectiveTier(currentConfig)
                )
                sendTelemetry("hello")
                sendDeviceContext()
                sendNotificationSnapshot()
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
                _state.value = _state.value.copy(
                    connectionState = LanConnectionState.OFFLINE,
                    latencyMs = null,
                    statusMessage = "Offline — retrying LAN"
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

            "ai_config_sync" -> {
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
            }
        )
        if (relockAfter && !outcome.deferredForUnlock) {
            delay(800L)
            SideKickAccessibilityService.instance?.lockScreenNow()
        }
        return outcome to relockAfter
    }

    fun showFeedback(message: String, durationMs: Long = 2200L) {
        _state.value = _state.value.copy(killFeedback = message)
        scope.launch {
            delay(durationMs)
            if (_state.value.killFeedback == message) {
                _state.value = _state.value.copy(killFeedback = null)
            }
        }
    }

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
            showFeedback("PC offline — reconnect first", 2000L)
        }
    }

    fun openPcApp(appName: String = "", url: String = "") {
        sendEnvelope("open_pc_app", buildJsonObject {
            put("app_name", appName)
            put("url", url)
        })
    }

    fun downloadPcScreenshot(config: PairingConfig) {
        if (!config.isPaired) {
            showFeedback("Pair with PC first")
            return
        }
        scope.launch {
            showFeedback("Capturing PC screen...", 4000L)
            val result = runCatching {
                val req = Request.Builder()
                    .url("http://${config.host}:${config.port}/api/pc/screenshot")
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

        // Origin-side Safety Gate: only prompt on phone if NOT already approved on PC.
        if (plan.requiresConfirmation && !preApproved) {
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
            val routed = AndroidInferenceRouter.route(context, config, transcript, routerCtx)
            if (!coroutineContext.isActive) return@launch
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
                        .url("http://${currentConfig.host}:${currentConfig.port}/api/kill")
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
                .url("http://${currentConfig.host}:${currentConfig.port}/api/timeline/sync")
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
