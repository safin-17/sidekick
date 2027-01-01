package com.safin.sidekick

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.glance.appwidget.updateAll
import com.safin.sidekick.actions.SideKickAccessibilityService
import com.safin.sidekick.widgets.PinnedOutputWidget
import com.safin.sidekick.ai.AndroidInferenceRouter
import com.safin.sidekick.ai.LocalLlmManager
import com.safin.sidekick.data.PairingConfig
import com.safin.sidekick.sync.ApkUpdateInfo
import com.safin.sidekick.sync.ApkUpdater
import com.safin.sidekick.sync.FeedbackTone
import com.safin.sidekick.sync.LanConnectionState
import com.safin.sidekick.sync.SideKickNotificationListener
import com.safin.sidekick.sync.SideKickSyncService
import com.safin.sidekick.ui.qr.QrScannerDialog
import com.safin.sidekick.ui.screens.ActivityScreen
import com.safin.sidekick.ui.screens.HomeScreen
import com.safin.sidekick.ui.screens.PcRemoteScreen
import com.safin.sidekick.ui.screens.SettingsScreen
import com.safin.sidekick.ui.screens.WidgetsRulesScreen
import com.safin.sidekick.ui.theme.LiquidTokens
import com.safin.sidekick.ui.theme.LiquidWallpaper
import com.safin.sidekick.ui.theme.SideKickTheme
import com.safin.sidekick.ui.theme.liquidCrimsonGlass
import com.safin.sidekick.ui.theme.liquidGlassCard
import com.safin.sidekick.ui.theme.liquidSuccessGlass
import com.safin.sidekick.voice.AndroidVoiceInput
import com.safin.sidekick.voice.SilentWakeWordDetector
import kotlinx.coroutines.launch
import java.io.File

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    PC("PC", Icons.Rounded.LaptopWindows),
    ACTIVITY("Activity", Icons.Rounded.History),
    WIDGETS("Widgets", Icons.Rounded.Widgets),
    SETTINGS("Settings", Icons.Rounded.Settings)
}

class MainActivity : ComponentActivity() {
    private var autoVoiceTrigger = mutableStateOf(false)
    private var openTabTrigger = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent?.getBooleanExtra("sidekick_auto_voice", false) == true) {
            autoVoiceTrigger.value = true
        }
        intent?.getStringExtra("sidekick_open_tab")?.let { openTabTrigger.value = it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
        startForegroundService(Intent(this, SideKickSyncService::class.java))

        val app = application as SideKickApp
        setContent {
            SideKickTheme {
                SideKickRoot(
                    app = app,
                    autoVoice = autoVoiceTrigger.value,
                    openTab = openTabTrigger.value,
                    onAutoVoiceConsumed = { autoVoiceTrigger.value = false },
                    onOpenTabConsumed = { openTabTrigger.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("sidekick_auto_voice", false)) {
            autoVoiceTrigger.value = true
        }
        intent.getStringExtra("sidekick_open_tab")?.let { openTabTrigger.value = it }
    }
}

@Composable
private fun SideKickRoot(
    app: SideKickApp,
    autoVoice: Boolean = false,
    openTab: String? = null,
    onAutoVoiceConsumed: () -> Unit = {},
    onOpenTabConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncState by app.syncClient.state.collectAsState()
    val config by app.prefs.configFlow.collectAsState(initial = PairingConfig())
    val activities by app.db.dao().observeActivities().collectAsState(initial = emptyList())
    val pinned by app.db.dao().observePinned().collectAsState(initial = emptyList())
    val automations by app.db.dao().observeAutomations().collectAsState(initial = emptyList())
    val queuedCommands by app.db.dao().observeQueuedCommands().collectAsState(initial = emptyList())

    var tab by remember { mutableStateOf(AppTab.HOME) }
    var trackpadActive by remember { mutableStateOf(false) }
    var qrOpen by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf("") }
    var isListening by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf<String?>(null) }
    var diagnostic by remember { mutableStateOf<String?>(null) }
    var updateProgress by remember { mutableStateOf<Float?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var detectedUpdate by remember { mutableStateOf<ApkUpdateInfo?>(null) }

    var installedModels by remember { mutableStateOf<List<File>>(LocalLlmManager.listInstalled(context)) }
    var modelDownloadProgress by remember { mutableStateOf<Float?>(null) }
    var modelDownloadLabel by remember { mutableStateOf<String?>(null) }

    val voiceInput = remember { AndroidVoiceInput(context) }
    DisposableEffect(Unit) {
        onDispose { voiceInput.destroy() }
    }

    // Automatically check for OTA updates when paired, endpoint changes, or phone connects over LAN/VPN.
    LaunchedEffect(config.host, config.remoteHost, config.port, config.token, syncState.connectionState) {
        if (config.isPaired) {
            detectedUpdate = ApkUpdater.checkForUpdate(config, app.syncClient.getActiveHost())
        }
    }

    val startListening = {
        voiceError = null
        isListening = true
        voiceInput.start(
            onPartial = { transcript = it },
            onFinal = { spoken ->
                isListening = false
                if (spoken.isNotBlank()) {
                    transcript = ""
                    app.syncClient.sendPhoneCommand(spoken.trim(), config)
                }
            },
            onError = {
                voiceError = it
                isListening = false
            }
        )
    }

    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var hasMic by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }

    LaunchedEffect(autoVoice) {
        if (autoVoice) {
            onAutoVoiceConsumed()
            tab = AppTab.HOME
            if (hasMic && !isListening) startListening()
        }
    }

    // True silent "Hey Google"-style wake word detector (AudioRecord — ZERO system mic beeps!)
    val wakeDetector = remember {
        SilentWakeWordDetector(
            baseUrlProvider = { app.syncClient.activeBaseUrl() },
            configProvider = { config },
            pcOnlineProvider = { syncState.connectionState != LanConnectionState.OFFLINE },
            onWakeTriggered = { inlineCmd ->
                scope.launch(Dispatchers.Main) {
                    if (inlineCmd.isNotBlank()) {
                        app.syncClient.showFeedback("Wake: \"$inlineCmd\" ✓", FeedbackTone.SUCCESS, 1400L)
                        app.syncClient.sendPhoneCommand(inlineCmd, config)
                    } else {
                        tab = AppTab.HOME
                        startListening()
                    }
                }
            }
        )
    }
    DisposableEffect(Unit) {
        onDispose { wakeDetector.stop() }
    }
    LaunchedEffect(config.wakeWordEnabled, hasMic, isListening) {
        if (config.wakeWordEnabled && hasMic && !isListening) {
            wakeDetector.start()
            wakeDetector.resume()
        } else {
            wakeDetector.pause()
        }
    }

    LaunchedEffect(openTab) {
        if (openTab != null) {
            onOpenTabConsumed()
            if (openTab.equals("PC", ignoreCase = true)) tab = AppTab.PC
        }
    }
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var accessibilityEnabled by remember { mutableStateOf(SideKickAccessibilityService.isEnabled(context)) }
    var notificationsEnabled by remember { mutableStateOf(SideKickNotificationListener.isEnabled(context)) }
    val pm = remember { context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager }
    var batteryUnrestricted by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(context.packageName)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
                accessibilityEnabled = SideKickAccessibilityService.isEnabled(context)
                notificationsEnabled = SideKickNotificationListener.isEnabled(context)
                batteryUnrestricted = pm.isIgnoringBatteryOptimizations(context.packageName)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val openOverlaySettings = {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        runCatching { context.startActivity(intent) }
        Unit
    }
    val openAccessibilitySettings = {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        runCatching { context.startActivity(intent) }
        Unit
    }
    val openNotificationListenerSettings = {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        runCatching { context.startActivity(intent) }
        Unit
    }
    val openBatteryUnrestricted = {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
        runCatching { context.startActivity(intent) }
        Unit
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasMic = granted
        if (granted) startListening() else voiceError = "Microphone permission denied."
    }
    val importModelLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val imported = LocalLlmManager.importFromUri(context, uri)
                if (imported != null) {
                    app.prefs.setLocalModelPath(imported.absolutePath)
                    installedModels = LocalLlmManager.listInstalled(context)
                }
            }
        }
    }
    val sendFilesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            app.syncClient.uploadFilesToPc(uris)
        }
    }

    val activeUpdate = detectedUpdate ?: syncState.availableUpdate
    val installUpdate: (ApkUpdateInfo) -> Unit = { info ->
        scope.launch {
            updateProgress = 0f
            updateStatus = "Downloading v${info.versionName}..."
            val res = ApkUpdater.downloadAndInstall(context, config, info, app.syncClient.getActiveHost()) { p -> updateProgress = p }
            updateProgress = null
            updateStatus = res.getOrElse { it.message ?: "Update failed" }
        }
    }

    LiquidWallpaper {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState(), enabled = !trackpadActive)
                    .padding(start = 16.dp, end = 16.dp, top = 76.dp, bottom = 104.dp)
            ) {
                when (tab) {
                    AppTab.HOME -> HomeScreen(
                        syncState = syncState.copy(availableUpdate = activeUpdate),
                        activities = activities,
                        transcript = transcript,
                        isListening = isListening,
                        voiceError = voiceError,
                        updateProgress = updateProgress,
                        updateStatus = updateStatus,
                        canDrawOverlays = canDrawOverlays,
                        onRequestOverlayPermission = openOverlaySettings,
                        onTranscriptChange = { transcript = it },
                        onToggleMic = {
                            if (isListening) {
                                voiceInput.stop()
                                isListening = false
                            } else if (hasMic) {
                                startListening()
                            } else {
                                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onInstallUpdate = installUpdate,
                        onApprovePending = { app.syncClient.approvePending() },
                        onCancelPending = { app.syncClient.cancelPending() },
                        onSendCommand = { text ->
                            transcript = ""
                            app.syncClient.showFeedback("Command sent ✓", FeedbackTone.SUCCESS, 1300L)
                            app.syncClient.sendPhoneCommand(text, config)
                        },
                        onDeleteActivity = { app.syncClient.deleteActivity(it) },
                        onClearActivities = { app.syncClient.clearActivities() },
                        onPushClipboard = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip
                            val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                            val uri = item?.uri
                            val mime = uri?.let { runCatching { context.contentResolver.getType(it) }.getOrNull() }
                            if (uri != null && mime?.startsWith("image/") == true) {
                                app.syncClient.pushClipboardImageToPc(uri)
                            } else {
                                val text = item?.coerceToText(context)?.toString().orEmpty()
                                if (text.isNotBlank()) app.syncClient.pushClipboardToPc(text)
                                else app.syncClient.showFeedback("Clipboard is empty", FeedbackTone.INFO)
                            }
                        },
                        onSendQuickNote = { title, body -> app.syncClient.sendQuickNoteToPc(title, body) },
                        onKillSwitch = {
                            voiceInput.cancel()
                            isListening = false
                            voiceError = null
                            app.syncClient.triggerKillSwitch()
                        }
                    )

                    AppTab.PC -> PcRemoteScreen(
                        syncState = syncState,
                        onPcControl = { cmd, value -> app.syncClient.sendPcControl(cmd, value) },
                        onOpenPcApp = { appName, url -> app.syncClient.openPcApp(appName, url) },
                        onSendFiles = { sendFilesLauncher.launch(arrayOf("*/*")) },
                        onCaptureScreenshot = { app.syncClient.sendPcControl("screenshot", null) },
                        onSaveScreenshot = { path ->
                            scope.launch(Dispatchers.IO) {
                                val res = saveScreenshotToGallery(context, path)
                                app.syncClient.showFeedback(
                                    res.getOrElse { "Save failed: ${it.message}" },
                                    if (res.isSuccess) FeedbackTone.SUCCESS else FeedbackTone.ERROR
                                )
                            }
                        },
                        onShareScreenshot = { path ->
                            shareScreenshot(context, path).onFailure {
                                app.syncClient.showFeedback("Share failed: ${it.message}", FeedbackTone.ERROR)
                            }
                        },
                        onDeleteScreenshot = { app.syncClient.deletePcScreenshot() },
                        onMouseMove = { dx, dy -> app.syncClient.sendMouseMove(dx, dy) },
                        onMouseClick = { btn, dbl -> app.syncClient.sendMouseClick(btn, dbl) },
                        onMouseScroll = { delta -> app.syncClient.sendMouseScroll(delta) },
                        onTrackpadActiveChange = { active -> trackpadActive = active }
                    )

                    AppTab.ACTIVITY -> ActivityScreen(
                        activities = activities,
                        queuedCommands = queuedCommands,
                        onDelete = { app.syncClient.deleteActivity(it) },
                        onClearAll = { app.syncClient.clearActivities() },
                        onPinRule = { phrase, planJson -> app.syncClient.pinAsLocalRule(phrase, planJson) },
                        onRetryQueued = { q -> app.syncClient.retryQueuedCommand(q, config) },
                        onCancelQueued = { id -> app.syncClient.cancelQueuedCommand(id) }
                    )

                    AppTab.WIDGETS -> WidgetsRulesScreen(
                        pinned = pinned,
                        automations = automations,
                        onDeletePinned = { id -> app.syncClient.deletePinnedItem(id) },
                        onCreateAutomation = { name, target, triggerType, triggerConfigJson, actionCmd ->
                            app.syncClient.createAutomation(name, target, triggerType, triggerConfigJson, actionCmd)
                        },
                        onToggleAutomation = { id, enabled -> app.syncClient.toggleAutomation(id, enabled) },
                        onRunAutomation = { id -> app.syncClient.runAutomation(id) },
                        onDeleteAutomation = { id -> app.syncClient.deleteAutomation(id) }
                    )

                    AppTab.SETTINGS -> SettingsScreen(
                        config = config,
                        availableUpdate = activeUpdate,
                        updateProgress = updateProgress,
                        diagnosticResult = diagnostic,
                        updateStatus = updateStatus,
                        installedModels = installedModels,
                        modelDownloadProgress = modelDownloadProgress,
                        modelDownloadLabel = modelDownloadLabel,
                        onDownloadModel = { spec ->
                            scope.launch {
                                modelDownloadProgress = 0f
                                modelDownloadLabel = "Starting ${spec.name}..."
                                val res = LocalLlmManager.downloadModel(context, config, spec) { pct, lbl ->
                                    modelDownloadProgress = pct
                                    modelDownloadLabel = lbl
                                }
                                modelDownloadProgress = null
                                res.onSuccess { file ->
                                    app.prefs.setLocalModelPath(file.absolutePath)
                                    installedModels = LocalLlmManager.listInstalled(context)
                                    modelDownloadLabel = "Ready: ${file.name}"
                                }.onFailure { err ->
                                    modelDownloadLabel = err.message ?: "Download failed"
                                }
                            }
                        },
                        onImportModel = { importModelLauncher.launch(arrayOf("*/*")) },
                        onSelectLocalModel = { path -> scope.launch { app.prefs.setLocalModelPath(path) } },
                        onDeleteLocalModel = { file ->
                            scope.launch {
                                LocalLlmManager.deleteModel(file)
                                if (config.localModelPath == file.absolutePath) app.prefs.setLocalModelPath("")
                                installedModels = LocalLlmManager.listInstalled(context)
                            }
                        },
                        onSaveAiConfig = { oEp, oModel, c1Model, gKey, c2Ep, c2Model, c2Key ->
                            scope.launch {
                                app.prefs.saveAiConfig(oEp, oModel, c1Model, gKey, c2Ep, c2Model, c2Key)
                                diagnostic = "AI settings saved securely."
                            }
                        },
                        onCheckForUpdate = {
                            scope.launch {
                                if (!config.isPaired) {
                                    updateStatus = "Pair with PC first."
                                    return@launch
                                }
                                updateStatus = "Checking PC for newer APK..."
                                val found = ApkUpdater.checkForUpdate(config)
                                detectedUpdate = found
                                updateStatus = if (found != null) "Update v${found.versionName} ready!" else "You're on the latest version."
                            }
                        },
                        onInstallUpdate = installUpdate,
                        onOpenQrScanner = { qrOpen = true },
                        onTestConnections = {
                            scope.launch {
                                diagnostic = AndroidInferenceRouter.runDiagnostics(
                                    config,
                                    syncState.connectionState == LanConnectionState.LAN,
                                    syncState.latencyMs
                                )
                            }
                        },
                        onSelectMode = { mode -> scope.launch { app.prefs.setRoutingMode(mode) } },
                        onToggleDryRun = { enabled -> scope.launch { app.prefs.setDryRun(enabled) } },
                        onSaveRemoteHost = { remoteIp ->
                            scope.launch {
                                app.prefs.saveRemoteHost(remoteIp)
                                app.syncClient.reconnectNow()
                                app.syncClient.showFeedback(
                                    if (remoteIp.isBlank()) "Remote IP cleared" else "Saved Remote IP ✓",
                                    FeedbackTone.SUCCESS
                                )
                            }
                        },
                        onToggleWakeWord = { enabled ->
                            scope.launch {
                                app.prefs.setWakeWordEnabled(enabled)
                                app.syncClient.showFeedback(
                                    if (enabled) "Silent wake word on" else "Wake word off",
                                    FeedbackTone.INFO
                                )
                            }
                        },
                        onToggleConfirmMessages = { enabled ->
                            scope.launch {
                                app.prefs.setConfirmBeforeMessages(enabled)
                                app.syncClient.showFeedback(
                                    if (enabled) "Message confirmation on" else "Message confirmation off",
                                    FeedbackTone.INFO
                                )
                            }
                        },
                        canDrawOverlays = canDrawOverlays,
                        onRequestOverlayPermission = openOverlaySettings,
                        accessibilityEnabled = accessibilityEnabled,
                        onRequestAccessibility = openAccessibilitySettings,
                        notificationsEnabled = notificationsEnabled,
                        onRequestNotificationListener = openNotificationListenerSettings,
                        batteryUnrestricted = batteryUnrestricted,
                        onRequestBatteryUnrestricted = openBatteryUnrestricted
                    )
                }
            }

            // Floating Top Liquid Glass Header
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .fillMaxWidth()
                    .liquidGlassCard(CircleShape, elevated = true)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = LiquidTokens.Primary, modifier = Modifier.size(20.dp))
                    Text("SideKick", color = LiquidTokens.OnSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier
                        .liquidCrimsonGlass(CircleShape)
                        .clickable {
                            voiceInput.cancel()
                            isListening = false
                            voiceError = null
                            app.syncClient.triggerKillSwitch()
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.StopCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                    Text("Stop", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            syncState.killFeedback?.let { feedback ->
                val pillMod = when (syncState.feedbackTone) {
                    FeedbackTone.ERROR -> Modifier.liquidCrimsonGlass(CircleShape)
                    else -> Modifier.liquidSuccessGlass(CircleShape)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 86.dp, start = 20.dp, end = 20.dp)
                        .then(pillMod)
                        .padding(horizontal = 16.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = feedback,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Floating Bottom Liquid Glass Capsule Navigation Bar
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .fillMaxWidth()
                    .liquidGlassCard(CircleShape, elevated = true)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppTab.entries.forEach { item ->
                    val active = tab == item
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { tab = item }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = if (active) LiquidTokens.Primary else LiquidTokens.OnSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = item.label,
                            color = if (active) LiquidTokens.Primary else LiquidTokens.OnSurfaceVariant,
                            fontSize = 10.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }

    if (qrOpen) {
        QrScannerDialog(
            hasCameraPermission = hasCamera,
            onRequestCamera = { cameraLauncher.launch(Manifest.permission.CAMERA) },
            onDismiss = { qrOpen = false },
            onPaired = { payload ->
                qrOpen = false
                scope.launch {
                    // Saving prefs automatically triggers LanSyncClient configFlow once (no double reconnect race).
                    app.prefs.savePairing(payload)
                    tab = AppTab.HOME
                }
            }
        )
    }
}

private fun saveScreenshotToGallery(context: Context, path: String): Result<String> = runCatching {
    val src = File(path)
    require(src.exists()) { "Screenshot file missing" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val fileName = "SideKick_PC_$stamp.jpg"

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SideKick")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create MediaStore entry")
        resolver.openOutputStream(uri)?.use { out ->
            src.inputStream().use { input -> input.copyTo(out) }
        } ?: error("Could not open output stream")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        "Saved to Pictures/SideKick"
    } else {
        val destDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
        val dest = File(destDir, fileName)
        src.copyTo(dest, overwrite = true)
        "Saved: $fileName"
    }
}

private fun shareScreenshot(context: Context, path: String): Result<Unit> = runCatching {
    val file = File(path)
    require(file.exists()) { "Screenshot file missing" }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val share = Intent(Intent.ACTION_SEND).apply {
        type = "image/jpeg"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("PC Screenshot", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(share, "Share PC Screenshot"))
}
