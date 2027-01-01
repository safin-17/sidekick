package com.safin.sidekick.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPasteGo
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.BitmapFactory
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.ModeNight
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import com.safin.sidekick.BuildConfig
import com.safin.sidekick.ai.LocalLlmManager
import com.safin.sidekick.ai.LocalModelSpec
import com.safin.sidekick.data.ActivityEntity
import com.safin.sidekick.data.AiTier
import com.safin.sidekick.data.CustomRuleEntity
import com.safin.sidekick.data.PairingConfig
import com.safin.sidekick.data.PinnedItemEntity
import com.safin.sidekick.data.QueuedCommandEntity
import com.safin.sidekick.data.RoutingMode
import com.safin.sidekick.sync.ApkUpdateInfo
import com.safin.sidekick.sync.LanConnectionState
import com.safin.sidekick.sync.SyncUiState
import com.safin.sidekick.ui.theme.LiquidTokens
import com.safin.sidekick.ui.theme.TierPillBadge
import com.safin.sidekick.ui.theme.liquidCrimsonGlass
import com.safin.sidekick.ui.theme.liquidGlassCard
import com.safin.sidekick.ui.theme.liquidOrb
import com.safin.sidekick.ui.theme.liquidSuccessGlass
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    syncState: SyncUiState,
    activities: List<ActivityEntity>,
    transcript: String,
    isListening: Boolean,
    voiceError: String?,
    updateProgress: Float?,
    updateStatus: String?,
    canDrawOverlays: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onTranscriptChange: (String) -> Unit,
    onToggleMic: () -> Unit,
    onInstallUpdate: (ApkUpdateInfo) -> Unit,
    onApprovePending: () -> Unit,
    onCancelPending: () -> Unit,
    onSendCommand: (String) -> Unit,
    onDeleteActivity: (String) -> Unit,
    onClearActivities: () -> Unit,
    onPushClipboard: () -> Unit,
    onSendQuickNote: (String, String) -> Unit,
    onKillSwitch: () -> Unit
) {
    var noteDialogOpen by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val uiScope = rememberCoroutineScope()
    var justSent by remember { mutableStateOf(false) }
    var clipFlashed by remember { mutableStateOf(false) }

    val statusColor = when (syncState.connectionState) {
        LanConnectionState.LAN, LanConnectionState.REMOTE -> LiquidTokens.StatusLan
        LanConnectionState.CLOUD -> LiquidTokens.StatusCloud
        LanConnectionState.OFFLINE -> LiquidTokens.StatusOffline
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        syncState.availableUpdate?.let { update ->
            UpdateBannerCard(update, updateProgress, updateStatus, onInstallUpdate)
        }

        if (!canDrawOverlays) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(RoundedCornerShape(22.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Allow Instant App Launch", color = LiquidTokens.OnSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("Grant \"Display over other apps\" so PC commands open YouTube, Instagram, alarms, and timers immediately even when SideKick is minimized.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
                Button(
                    onClick = onRequestOverlayPermission,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Enable Instant Launch", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }

        // Safety Gate Confirmation Card
        syncState.pendingConfirmation?.let { pending ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(RoundedCornerShape(24.dp), elevated = true)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Shield, contentDescription = null, tint = LiquidTokens.Primary, modifier = Modifier.size(18.dp))
                        Text("Safety Gate Confirmation", color = LiquidTokens.OnSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TierPillBadge(tier = pending.tier, highlighted = true)
                }
                Text(pending.plan.spokenReply, color = LiquidTokens.OnSurfaceVariant, fontSize = 13.sp)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onCancelPending,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FFFFFF), contentColor = LiquidTokens.OnSurface),
                        modifier = Modifier.weight(1f)
                    ) { Text("Cancel") }
                    Button(
                        onClick = onApprovePending,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary),
                        modifier = Modifier.weight(1f)
                    ) { Text("Approve") }
                }
            }
        }

        // Hero Connection Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(26.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.18f))
                        .border(1.dp, statusColor.copy(alpha = 0.45f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                    Text(
                        text = syncState.statusMessage,
                        color = statusColor,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                TierPillBadge(tier = syncState.activeTier, highlighted = true)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(syncState.pcDeviceName, color = LiquidTokens.OnSurface, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text("Paired via Local Wi-Fi · Active AI Brain", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
                }
                Icon(Icons.Rounded.LaptopWindows, contentDescription = null, tint = LiquidTokens.Primary, modifier = Modifier.size(28.dp))
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AiTier.entries.forEach { tier ->
                    TierPillBadge(tier = tier, highlighted = tier == syncState.activeTier)
                }
            }
            if (syncState.lastTier != null || syncState.pcHealth != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    syncState.lastTier?.let { lt ->
                        Text(
                            text = "Last: ${lt.badge}" + if (syncState.lastLatencyMs > 0) " · ${syncState.lastLatencyMs}ms" else "",
                            color = LiquidTokens.OnSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                    syncState.pcHealth?.let { h ->
                        Text(
                            text = "PC: ${if (h.acOnline) "AC" else "${h.batteryPct}%"} · RAM ${h.ramUsedPct}%",
                            color = LiquidTokens.OnSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }

        // Push-to-Talk Voice Control
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(26.dp), elevated = true)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (isListening) "Listening..." else "Push-to-Talk", color = LiquidTokens.OnSurface, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(if (isListening) "Tap to Stop" else "Live Mic", color = if (isListening) Color(0xFFFCA5A5) else LiquidTokens.Primary, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .then(if (isListening) Modifier.liquidCrimsonGlass(CircleShape) else Modifier.liquidOrb(CircleShape))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleMic()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isListening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                        contentDescription = if (isListening) "Stop listening" else "Speak command",
                        tint = if (isListening) Color.White else LiquidTokens.OnPrimary,
                        modifier = Modifier.size(26.dp)
                    )
                }

                OutlinedTextField(
                    value = transcript,
                    onValueChange = onTranscriptChange,
                    placeholder = { Text("Tap mic to speak or type...") },
                    modifier = Modifier.weight(1f),
                    maxLines = 3,
                    shape = RoundedCornerShape(18.dp)
                )

                val canSend = transcript.isNotBlank()
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .then(
                            when {
                                justSent -> Modifier.liquidSuccessGlass(CircleShape)
                                canSend -> Modifier.liquidOrb(CircleShape)
                                else -> Modifier
                                    .clip(CircleShape)
                                    .background(Color(0x28FFFFFF))
                                    .border(1.dp, Color(0x24FFFFFF), CircleShape)
                            }
                        )
                        .clickable(enabled = canSend) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val toSend = transcript.trim()
                            justSent = true
                            onSendCommand(toSend)
                            uiScope.launch {
                                delay(1200L)
                                justSent = false
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (justSent) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.Send,
                        contentDescription = if (justSent) "Sent" else "Send",
                        tint = when {
                            justSent -> LiquidTokens.StatusLan
                            canSend -> LiquidTokens.OnPrimary
                            else -> LiquidTokens.OnSurfaceVariant.copy(alpha = 0.5f)
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            if (!voiceError.isNullOrBlank()) {
                Text(voiceError, color = Color(0xFFFCA5A5), fontSize = 11.sp)
            }
        }

        // Shared Quick Utilities
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (clipFlashed) Modifier.liquidSuccessGlass(RoundedCornerShape(20.dp))
                        else Modifier.liquidGlassCard(RoundedCornerShape(20.dp))
                    )
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        clipFlashed = true
                        onPushClipboard()
                        uiScope.launch {
                            delay(1100L)
                            clipFlashed = false
                        }
                    }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    if (clipFlashed) Icons.Rounded.Check else Icons.Rounded.ContentPasteGo,
                    contentDescription = null,
                    tint = if (clipFlashed) LiquidTokens.StatusLan else LiquidTokens.Primary
                )
                Column {
                    Text(if (clipFlashed) "Pushed ✓" else "Clipboard Push", color = LiquidTokens.OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("PC ↔ Phone", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .liquidGlassCard(RoundedCornerShape(20.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        noteDialogOpen = true
                    }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Rounded.AddLink, contentDescription = null, tint = LiquidTokens.Primary)
                Column {
                    Text("Quick Note/Link", color = LiquidTokens.OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("Send to PC", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }

        // Recent Activity Preview
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(26.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Unified Activity Timeline", color = LiquidTokens.OnSurface, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                if (activities.isNotEmpty()) {
                    TextButton(onClick = onClearActivities) {
                        Text("Clear All", color = Color(0xFFFCA5A5), fontSize = 11.sp)
                    }
                }
            }
            if (activities.isEmpty()) {
                Text("No activity yet. Tap the mic and try \"Set alarm for 7:30 am\" or \"What is the time?\".", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
            } else {
                activities.take(4).forEach { item ->
                    ActivityRow(item, onDelete = { onDeleteActivity(item.id) })
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidCrimsonGlass(CircleShape)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onKillSwitch()
                    }
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.StopCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Stop / Kill Switch", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (noteDialogOpen) {
        var title by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("") }
        Dialog(onDismissRequest = { noteDialogOpen = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(RoundedCornerShape(26.dp), elevated = true)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Quick Note / Link", color = LiquidTokens.OnSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Note or URL") }, modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { noteDialogOpen = false }) { Text("Cancel", color = LiquidTokens.OnSurfaceVariant) }
                    Button(
                        onClick = {
                            if (title.isNotBlank()) {
                                onSendQuickNote(title.trim(), body.trim())
                                noteDialogOpen = false
                            }
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary)
                    ) { Text("Send") }
                }
            }
        }
    }
}

@Composable
private fun UpdateBannerCard(
    update: ApkUpdateInfo,
    progress: Float?,
    status: String?,
    onInstall: (ApkUpdateInfo) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(RoundedCornerShape(24.dp), elevated = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Update Available — v${update.versionName}", color = LiquidTokens.StatusLan, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("LAN OTA", color = LiquidTokens.Primary, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        if (update.notes.isNotBlank()) {
            Text(update.notes, color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
        }
        if (progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = LiquidTokens.Primary)
        }
        if (!status.isNullOrBlank()) {
            Text(status, color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
        }
        Button(
            onClick = { onInstall(update) },
            enabled = progress == null,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (progress != null) "Downloading..." else "Download & Install")
        }
    }
}

@Composable
private fun ActivityRow(
    item: ActivityEntity,
    onDelete: () -> Unit,
    onPinRule: ((String, String) -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x8005080E))
            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(item.transcript, color = LiquidTokens.OnSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            TierPillBadge(tier = AiTier.fromRaw(item.aiTier))
            IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = LiquidTokens.OnSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
        if (item.spokenReply.isNotBlank()) {
            Text(item.spokenReply, color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
        }
        if (item.stepsSummary.isNotBlank()) {
            Text(item.stepsSummary, color = LiquidTokens.Primary.copy(alpha = 0.8f), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
        if (onPinRule != null && !item.planJson.isNullOrBlank() && item.status == "completed" &&
            item.aiTier != AiTier.LOCAL_RULE.name && item.aiTier != AiTier.QUEUED.name
        ) {
            TextButton(
                onClick = { onPinRule(item.transcript, item.planJson) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)
            ) {
                Text("Pin as Local Rule", color = LiquidTokens.TierPhoneLocal, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PcRemoteScreen(
    syncState: SyncUiState,
    onPcControl: (String, Int?) -> Unit,
    onOpenPcApp: (String, String) -> Unit,
    onSendFiles: () -> Unit,
    onCaptureScreenshot: () -> Unit,
    onSaveScreenshot: (String) -> Unit,
    onShareScreenshot: (String) -> Unit,
    onDeleteScreenshot: () -> Unit,
    onMouseMove: (Int, Int) -> Unit,
    onMouseClick: (String, Boolean) -> Unit,
    onMouseScroll: (Int) -> Unit,
    onTrackpadActiveChange: (Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var volumeSlider by remember { mutableFloatStateOf(50f) }
    var brightnessSlider by remember { mutableFloatStateOf(70f) }
    var confirmSleep by remember { mutableStateOf(false) }

    val connLabel = when (syncState.connectionState) {
        LanConnectionState.LAN -> "Connected · LAN"
        LanConnectionState.REMOTE -> "Connected · Remote"
        else -> "Offline"
    }
    val connColor = if (syncState.connectionState == LanConnectionState.LAN || syncState.connectionState == LanConnectionState.REMOTE) {
        LiquidTokens.StatusLan
    } else LiquidTokens.StatusOffline

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("PC Remote Control", color = LiquidTokens.OnSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(connLabel, color = connColor, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }

            // Live Now Playing Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x6605080E))
                    .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = if (syncState.isMediaPlaying) LiquidTokens.Primary else LiquidTokens.OnSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = syncState.nowPlayingTitle.ifBlank { "Nothing playing on PC" },
                        color = LiquidTokens.OnSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    if (syncState.nowPlayingArtist.isNotBlank() || syncState.nowPlayingApp.isNotBlank()) {
                        Text(
                            text = listOf(syncState.nowPlayingArtist, syncState.nowPlayingApp).filter { it.isNotBlank() }.joinToString(" · "),
                            color = LiquidTokens.OnSurfaceVariant,
                            fontSize = 10.sp,
                            maxLines = 1
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (syncState.isMediaPlaying) LiquidTokens.StatusLan else Color(0x44FFFFFF))
                )
            }

            Text("Media Playback", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onPcControl("media_prev", null) }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FFFFFF), contentColor = LiquidTokens.OnSurface), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous")
                }
                Button(onClick = { onPcControl("media_play_pause", null) }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary), modifier = Modifier.weight(1.4f)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Play/Pause")
                }
                Button(onClick = { onPcControl("media_next", null) }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FFFFFF), contentColor = LiquidTokens.OnSurface), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next")
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Volume: ${volumeSlider.toInt()}%", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                TextButton(onClick = { onPcControl("mute", null) }) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeMute, contentDescription = null, tint = LiquidTokens.Primary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Mute / Unmute", color = LiquidTokens.Primary, fontSize = 11.sp)
                }
            }
            Slider(
                value = volumeSlider,
                onValueChange = { volumeSlider = it },
                onValueChangeFinished = { onPcControl("set_volume", volumeSlider.toInt()) },
                valueRange = 0f..100f
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(Icons.Rounded.BrightnessHigh, contentDescription = null, tint = LiquidTokens.Primary, modifier = Modifier.size(15.dp))
                    Text("Brightness: ${brightnessSlider.toInt()}%", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = {
                        brightnessSlider = (brightnessSlider - 15f).coerceAtLeast(5f)
                        onPcControl("brightness_down", null)
                    }) { Text("−", color = LiquidTokens.Primary, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                    TextButton(onClick = {
                        brightnessSlider = (brightnessSlider + 15f).coerceAtMost(100f)
                        onPcControl("brightness_up", null)
                    }) { Text("+", color = LiquidTokens.Primary, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                }
            }
            Slider(
                value = brightnessSlider,
                onValueChange = { brightnessSlider = it },
                onValueChangeFinished = { onPcControl("set_brightness", brightnessSlider.toInt()) },
                valueRange = 0f..100f
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Power & Screen", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onPcControl("lock_pc", null) }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Color(0x337DD3FC), contentColor = LiquidTokens.Primary), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Lock", fontSize = 12.sp)
                }
                Button(onClick = { onPcControl("screen_off", null) }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FFFFFF), contentColor = LiquidTokens.OnSurface), modifier = Modifier.weight(1f)) {
                    Text("Screen Off", fontSize = 11.sp)
                }
                Button(onClick = { confirmSleep = true }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = Color(0x55EF4444), contentColor = Color.White), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.ModeNight, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Sleep", fontSize = 12.sp)
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Quick Launch PC Apps", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Chrome", "YouTube", "VS Code", "Spotify", "Files", "Discord").forEach { app ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0x6605080E))
                            .border(1.dp, Color(0x26FFFFFF), CircleShape)
                            .clickable { onOpenPcApp(app, "") }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(app, color = LiquidTokens.OnSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // Interactive Glass Trackpad
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.TouchApp, contentDescription = null, tint = LiquidTokens.Primary, modifier = Modifier.size(18.dp))
                Text("Glass Trackpad", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(175.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0x8805080E))
                    .border(1.dp, Color(0x2E7DD3FC), RoundedCornerShape(20.dp))
                    .pointerInput(Unit) {
                        var lastTapTime = 0L
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            onTrackpadActiveChange(true)
                            try {
                                var moved = false
                                var maxPointers = 1
                                var accX = 0f
                                var accY = 0f
                                var scrollAcc = 0f
                                var lastSend = 0L
                                val downTime = System.currentTimeMillis()
                                val lastPos = mutableMapOf(down.id to down.position)

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val active = event.changes.filter { it.pressed }
                                    if (active.isEmpty()) break
                                    if (active.size > maxPointers) maxPointers = active.size

                                    if (active.size >= 2) {
                                        var avgDy = 0f
                                        var cnt = 0
                                        active.forEach { ch ->
                                            val prev = lastPos[ch.id] ?: ch.previousPosition
                                            avgDy += (ch.position.y - prev.y)
                                            lastPos[ch.id] = ch.position
                                            cnt++
                                        }
                                        if (cnt > 0) {
                                            val dy = avgDy / cnt
                                            if (kotlin.math.abs(dy) > 1.5f) moved = true
                                            scrollAcc += dy
                                            if (kotlin.math.abs(scrollAcc) >= 22f) {
                                                val steps = (-scrollAcc / 22f).toInt()
                                                if (steps != 0) onMouseScroll(steps)
                                                scrollAcc = 0f
                                            }
                                        }
                                        active.forEach { it.consume() }
                                    } else {
                                        val ch = active[0]
                                        val prev = lastPos[ch.id] ?: ch.previousPosition
                                        val dx = ch.position.x - prev.x
                                        val dy = ch.position.y - prev.y
                                        lastPos[ch.id] = ch.position
                                        if (kotlin.math.abs(dx) > 1f || kotlin.math.abs(dy) > 1f) {
                                            moved = true
                                            val speed = kotlin.math.hypot(dx, dy)
                                            val gain = 1.2f + (speed / 10f).coerceAtMost(3.0f)
                                            accX += dx * gain
                                            accY += dy * gain
                                            val now = System.currentTimeMillis()
                                            if (now - lastSend >= 14L) {
                                                val ix = accX.toInt()
                                                val iy = accY.toInt()
                                                if (ix != 0 || iy != 0) {
                                                    onMouseMove(ix, iy)
                                                    accX -= ix
                                                    accY -= iy
                                                    lastSend = now
                                                }
                                            }
                                        }
                                        ch.consume()
                                    }
                                }
                                val ix = accX.toInt()
                                val iy = accY.toInt()
                                if (ix != 0 || iy != 0) onMouseMove(ix, iy)

                                val elapsed = System.currentTimeMillis() - downTime
                                if (!moved && elapsed < 260L) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (maxPointers >= 2) {
                                        onMouseClick("right", false)
                                    } else {
                                        val now = System.currentTimeMillis()
                                        val dbl = (now - lastTapTime) < 280L
                                        onMouseClick("left", dbl)
                                        lastTapTime = if (dbl) 0L else now
                                    }
                                }
                            } finally {
                                onTrackpadActiveChange(false)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "1 finger: move & tap · 2 fingers: scroll & right-click",
                    color = LiquidTokens.OnSurfaceVariant.copy(alpha = 0.55f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "Left" to { onMouseClick("left", false) },
                    "Right" to { onMouseClick("right", false) },
                    "Scroll ↑" to { onMouseScroll(2) },
                    "Scroll ↓" to { onMouseScroll(-2) }
                ).forEach { (label, action) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(Color(0x33FFFFFF))
                            .border(1.dp, Color(0x22FFFFFF), CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                action()
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = LiquidTokens.OnSurface, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Fast File Transfer", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSendFiles()
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary)
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Send Files", fontSize = 12.sp)
                }
            }
            Text("Pick any photo, video, PDF, or file to beam to your PC over LAN or Remote VPN.", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
        }

        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Live PC Screenshot", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Button(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCaptureScreenshot()
                }, shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary)) {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Capture", fontSize = 12.sp)
                }
            }
            val path = syncState.latestScreenshotPath
            val bitmap = remember(path, syncState.screenshotTimestamp) {
                if (!path.isNullOrBlank()) BitmapFactory.decodeFile(path) else null
            }
            if (bitmap != null && path != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "PC screenshot",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onSaveScreenshot(path) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save", fontSize = 12.sp)
                    }
                    Button(
                        onClick = { onShareScreenshot(path) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FFFFFF), contentColor = LiquidTokens.OnSurface),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Share", fontSize = 12.sp)
                    }
                    Button(
                        onClick = onDeleteScreenshot,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0x55EF4444), contentColor = Color.White),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Delete", fontSize = 12.sp)
                    }
                }
            } else {
                Text("Tap Capture to grab an instant screenshot from your Windows laptop.", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
            }
        }
    }

    if (confirmSleep) {
        AlertDialog(
            onDismissRequest = { confirmSleep = false },
            title = { Text("Put PC to sleep?") },
            text = { Text("Your Windows laptop will enter sleep mode immediately.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSleep = false
                    onPcControl("sleep_pc", null)
                }) { Text("Sleep PC", color = Color(0xFFEF4444)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSleep = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun ActivityScreen(
    activities: List<ActivityEntity>,
    queuedCommands: List<QueuedCommandEntity> = emptyList(),
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit,
    onPinRule: (String, String) -> Unit = { _, _ -> },
    onRetryQueued: (QueuedCommandEntity) -> Unit = {},
    onCancelQueued: (String) -> Unit = {}
) {
    val activeQueue = queuedCommands.filter { it.status == "queued" || it.status == "expired" }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (activeQueue.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(RoundedCornerShape(26.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Queue Manager (${activeQueue.size})", color = LiquidTokens.TierQueued, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                activeQueue.forEach { q ->
                    val expired = q.status == "expired" || q.expiresTs <= System.currentTimeMillis()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x8005080E))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(q.transcript, color = LiquidTokens.OnSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text(if (expired) "Expired (15-min TTL)" else q.reason, color = LiquidTokens.OnSurfaceVariant, fontSize = 10.sp)
                        }
                        Row {
                            TextButton(onClick = { onRetryQueued(q) }) { Text("Retry", color = LiquidTokens.Primary, fontSize = 11.sp) }
                            TextButton(onClick = { onCancelQueued(q.id) }) { Text("Cancel", color = Color(0xFFFCA5A5), fontSize = 11.sp) }
                        }
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(26.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Activity & Audit Log", color = LiquidTokens.OnSurface, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                if (activities.isNotEmpty()) {
                    TextButton(onClick = onClearAll) {
                        Text("Clear All", color = Color(0xFFFCA5A5), fontSize = 12.sp)
                    }
                }
            }
            if (activities.isEmpty()) {
                Text("No commands recorded yet.", color = LiquidTokens.OnSurfaceVariant, fontSize = 13.sp)
            } else {
                activities.forEach { ActivityRow(it, onDelete = { onDelete(it.id) }, onPinRule = onPinRule) }
            }
        }
    }
}

@Composable
fun WidgetsRulesScreen(
    pinned: List<PinnedItemEntity>,
    automations: List<com.safin.sidekick.data.AutomationEntity>,
    onDeletePinned: (String) -> Unit,
    onCreateAutomation: (name: String, target: String, triggerType: String, triggerConfigJson: String, actionCommand: String) -> Unit,
    onToggleAutomation: (String, Boolean) -> Unit,
    onRunAutomation: (String) -> Unit,
    onDeleteAutomation: (String) -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(26.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, tint = LiquidTokens.Primary, modifier = Modifier.size(18.dp))
                    Text("Automations (${automations.size})", color = LiquidTokens.OnSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { showCreateDialog = true },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New", fontSize = 12.sp)
                }
            }
            Text(
                "Synced with PC. Say \"Create an automation on my PC to lock when my phone disconnects\".",
                color = LiquidTokens.OnSurfaceVariant,
                fontSize = 11.sp
            )
            if (automations.isEmpty()) {
                Text("No automations yet.", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
            } else {
                automations.forEach { rule ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0x8005080E))
                            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(rule.name, color = LiquidTokens.OnSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(
                                    rule.target.uppercase(),
                                    color = LiquidTokens.Primary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.sp
                                )
                            }
                            Text(rule.actionCommand, color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
                            Text(
                                "${rule.triggerType.replace('_', ' ')} · Runs: ${rule.runCount}",
                                color = LiquidTokens.TierPhoneLocal,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { onRunAutomation(rule.id) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Run", tint = LiquidTokens.Primary, modifier = Modifier.size(18.dp))
                            }
                            Switch(
                                checked = rule.enabled,
                                onCheckedChange = { onToggleAutomation(rule.id, it) }
                            )
                            IconButton(onClick = { onDeleteAutomation(rule.id) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = LiquidTokens.OnSurfaceVariant, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(26.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Pinned Notes & Reminders", color = LiquidTokens.OnSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("Synced live with PC. Try saying \"Remind me to buy milk\".", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
            if (pinned.isEmpty()) {
                Text("No pinned notes yet.", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
            } else {
                pinned.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0x8005080E))
                            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(16.dp))
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title, color = LiquidTokens.OnSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            if (item.body.isNotBlank()) Text(item.body, color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
                        }
                        IconButton(onClick = { onDeletePinned(item.id) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = LiquidTokens.OnSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("") }
        var target by remember { mutableStateOf("pc") }
        var triggerType by remember { mutableStateOf("phone_disconnected") }
        var triggerValue by remember { mutableStateOf("") }
        var actionCmd by remember { mutableStateOf("") }
        Dialog(onDismissRequest = { showCreateDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(RoundedCornerShape(26.dp), elevated = true)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("New Cross-Device Automation", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("pc", "phone", "both").forEach { t ->
                        val active = target == t
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) LiquidTokens.Primary else Color(0x33FFFFFF))
                                .clickable { target = t }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(t.uppercase(), color = if (active) LiquidTokens.OnPrimary else LiquidTokens.OnSurface, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("phone_disconnected" to "On Disconnect", "schedule_daily" to "Daily", "battery_below" to "Battery ≤").forEach { (id, lbl) ->
                        val active = triggerType == id
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) LiquidTokens.TierPhoneLocal.copy(alpha = 0.25f) else Color(0x22FFFFFF))
                                .border(1.dp, if (active) LiquidTokens.TierPhoneLocal else Color(0x22FFFFFF), CircleShape)
                                .clickable { triggerType = id }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text(lbl, color = LiquidTokens.OnSurface, fontSize = 10.sp)
                        }
                    }
                }
                if (triggerType == "schedule_daily" || triggerType == "battery_below") {
                    OutlinedTextField(
                        value = triggerValue,
                        onValueChange = { triggerValue = it },
                        label = { Text(if (triggerType == "schedule_daily") "Time (e.g. 23:00)" else "Battery % (e.g. 20)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
                OutlinedTextField(
                    value = actionCmd,
                    onValueChange = { actionCmd = it },
                    label = { Text("Action (e.g. Lock my PC)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showCreateDialog = false }) { Text("Cancel", color = LiquidTokens.OnSurfaceVariant) }
                    Button(
                        onClick = {
                            if (name.isNotBlank() && actionCmd.isNotBlank()) {
                                val cfgJson = when (triggerType) {
                                    "schedule_daily" -> "{\"time\":\"${triggerValue.trim().ifBlank { "23:00" }}\"}"
                                    "battery_below" -> "{\"percent\":${triggerValue.toIntOrNull()?.coerceIn(1, 100) ?: 20}}"
                                    else -> "{}"
                                }
                                onCreateAutomation(name.trim(), target, triggerType, cfgJson, actionCmd.trim())
                                showCreateDialog = false
                            }
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary)
                    ) { Text("Save") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    config: PairingConfig,
    availableUpdate: ApkUpdateInfo?,
    updateProgress: Float?,
    diagnosticResult: String?,
    updateStatus: String?,
    installedModels: List<File>,
    modelDownloadProgress: Float?,
    modelDownloadLabel: String?,
    onDownloadModel: (LocalModelSpec) -> Unit,
    onImportModel: () -> Unit,
    onSelectLocalModel: (String) -> Unit,
    onDeleteLocalModel: (File) -> Unit,
    onSaveAiConfig: (ollamaEp: String, ollamaModel: String, c1Model: String, gKey: String?, c2Ep: String, c2Model: String, c2Key: String?) -> Unit,
    onCheckForUpdate: () -> Unit,
    onInstallUpdate: (ApkUpdateInfo) -> Unit,
    onOpenQrScanner: () -> Unit,
    onTestConnections: () -> Unit,
    onSelectMode: (RoutingMode) -> Unit,
    onToggleDryRun: (Boolean) -> Unit,
    onSaveRemoteHost: (String) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onToggleConfirmMessages: (Boolean) -> Unit,
    canDrawOverlays: Boolean,
    onRequestOverlayPermission: () -> Unit,
    accessibilityEnabled: Boolean,
    onRequestAccessibility: () -> Unit,
    notificationsEnabled: Boolean,
    onRequestNotificationListener: () -> Unit,
    batteryUnrestricted: Boolean,
    onRequestBatteryUnrestricted: () -> Unit
) {
    var ollamaEp by remember(config.ollamaEndpoint, config.host) { mutableStateOf(config.effectiveOllamaEndpoint) }
    var ollamaModel by remember(config.ollamaModel) { mutableStateOf(config.ollamaModel) }
    var cloud1Model by remember(config.cloud1Model) { mutableStateOf(config.cloud1Model) }
    var geminiKey by remember { mutableStateOf("") }
    var cloud2Ep by remember(config.cloud2Endpoint) { mutableStateOf(config.cloud2Endpoint) }
    var cloud2Model by remember(config.cloud2Model) { mutableStateOf(config.cloud2Model) }
    var cloud2Key by remember { mutableStateOf("") }
    var remoteHostInput by remember(config.remoteHost) { mutableStateOf(config.remoteHost) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        availableUpdate?.let { UpdateBannerCard(it, updateProgress, updateStatus, onInstallUpdate) }

        // Pairing Card
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("PC Pairing", color = LiquidTokens.OnSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (config.isPaired) "Paired: ${config.pcDeviceName} (${config.host}:${config.port})" else "Not paired yet.",
                color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp
            )
            Button(
                onClick = onOpenQrScanner, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Scan PC QR Code", fontWeight = FontWeight.SemiBold)
            }
            OutlinedTextField(
                value = remoteHostInput,
                onValueChange = { remoteHostInput = it },
                label = { Text("Remote / VPN IP (optional)") },
                placeholder = { Text("100.x.y.z (NetBird / Tailscale)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "Away from home Wi-Fi? Install NetBird or Tailscale on both devices; SideKick auto-switches using this 100.x IP.",
                color = LiquidTokens.OnSurfaceVariant, fontSize = 10.sp
            )
            Button(
                onClick = { onSaveRemoteHost(remoteHostInput) },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0x337DD3FC), contentColor = LiquidTokens.Primary),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save Remote IP & Reconnect") }
        }

        // Hands-Free Wake Word Card
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Silent Wake Word", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("Say \"Hey SideKick\" silently (zero mic beeps, uses AudioRecord).", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
                }
                Switch(checked = config.wakeWordEnabled, onCheckedChange = onToggleWakeWord)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Confirm Before Messages", color = LiquidTokens.OnSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("Show Red Safety Gate before sending SMS/WhatsApp/Messenger.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
                }
                Switch(checked = config.confirmBeforeMessages, onCheckedChange = onToggleConfirmMessages)
            }
        }

        // Background App Launch Permission Card
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Instant App Launch", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(if (canDrawOverlays) "Enabled" else "Off", color = if (canDrawOverlays) LiquidTokens.StatusLan else Color(0xFFFCA5A5), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            Text("Allows SideKick to open YouTube, Instagram, alarms, and timers on your phone automatically from PC commands.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            if (!canDrawOverlays) {
                Button(
                    onClick = onRequestOverlayPermission,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary.copy(alpha = 0.25f), contentColor = LiquidTokens.Primary),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Allow Instant Launch") }
            }
        }

        // In-App Automation (AccessibilityService) Card
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("In-App Automation", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(if (accessibilityEnabled) "Enabled" else "Off", color = if (accessibilityEnabled) LiquidTokens.StatusLan else Color(0xFFFCA5A5), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            Text("Optional Accessibility permission so SideKick can search contacts, type messages, and tap Send inside Messenger, Instagram, WhatsApp, and Telegram. On Samsung: Installed apps → SideKick In-App Automation → On.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            Button(
                onClick = onRequestAccessibility,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary.copy(alpha = 0.25f), contentColor = LiquidTokens.Primary),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (accessibilityEnabled) "Manage In-App Automation" else "Enable In-App Automation") }
        }

        // Notification Mirror & Quick-Reply Card
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Notification Mirror", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(if (notificationsEnabled) "Enabled" else "Off", color = if (notificationsEnabled) LiquidTokens.StatusLan else Color(0xFFFCA5A5), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            Text("Mirror active phone alerts to PC and reply silently to Messenger, WhatsApp, Instagram, and SMS right from your laptop — even while locked.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            Button(
                onClick = onRequestNotificationListener,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary.copy(alpha = 0.25f), contentColor = LiquidTokens.Primary),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (notificationsEnabled) "Manage Notification Access" else "Enable Notification Mirror") }
        }

        // Keep Alive When Screen Locked Card
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Keep Alive While Locked", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(if (batteryUnrestricted) "Unrestricted" else "Optimized", color = if (batteryUnrestricted) LiquidTokens.StatusLan else Color(0xFFFCA5A5), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            Text("Disables battery sleep for SideKick so your PC stays connected and silent actions run immediately even when your phone screen is off.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            if (!batteryUnrestricted) {
                Button(
                    onClick = onRequestBatteryUnrestricted,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary.copy(alpha = 0.25f), contentColor = LiquidTokens.Primary),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Allow Unrestricted Battery") }
            }
        }

        // Setup Guide Card
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("How to Set Up Free AI Models", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("• Tier 0 Local Rule: Works offline right now (alarms, timers, apps, SMS draft, time, reminders).", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            Text("• Tier 1 Laptop LAN: Install Ollama on PC → run `ollama pull llama3.2:3b` (free, RTX accelerated).", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            Text("• Tier 2 Cloud 1: Free Gemini API key from aistudio.google.com/apikey.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            Text("• Tier 3 Cloud 2: Free Groq key from console.groq.com/keys (auto-backup on HTTP 429).", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
            Text("• Tier 4 Phone Local AI: Download Qwen 2.5 below (no login needed) or import a `.task` file.", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
        }

        // Routing Controls
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Routing Controls", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RoutingMode.entries.forEach { mode ->
                    val active = config.routingMode == mode
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) LiquidTokens.Primary.copy(alpha = 0.24f) else Color(0x6605080E))
                            .border(1.dp, if (active) LiquidTokens.Primary else Color(0x26FFFFFF), CircleShape)
                            .clickable { onSelectMode(mode) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(mode.label, color = if (active) LiquidTokens.Primary else LiquidTokens.OnSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("Dry-Run Mode", color = LiquidTokens.OnSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Preview planned JSON actions safely", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)
                }
                Switch(checked = config.dryRun, onCheckedChange = onToggleDryRun)
            }
            Button(
                onClick = onTestConnections, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0x337DD3FC), contentColor = LiquidTokens.Primary),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Test All Connections") }
            if (!diagnosticResult.isNullOrBlank()) {
                Text(diagnosticResult, color = LiquidTokens.StatusLan, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }

        // AI Tier Endpoints & Encrypted API Keys
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("AI Tiers & Encrypted API Keys", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(value = ollamaEp, onValueChange = { ollamaEp = it }, label = { Text("Tier 1 Ollama Endpoint") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = ollamaModel, onValueChange = { ollamaModel = it }, label = { Text("Tier 1 Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = cloud1Model, onValueChange = { cloud1Model = it }, label = { Text("Tier 2 Gemini Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = geminiKey, onValueChange = { geminiKey = it },
                label = { Text(if (config.geminiApiKey.isNotBlank()) "Gemini Key (Saved — enter to replace)" else "Gemini API Key") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(value = cloud2Ep, onValueChange = { cloud2Ep = it }, label = { Text("Tier 3 Groq/OpenRouter Endpoint") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = cloud2Model, onValueChange = { cloud2Model = it }, label = { Text("Tier 3 Model") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = cloud2Key, onValueChange = { cloud2Key = it },
                label = { Text(if (config.cloud2ApiKey.isNotBlank()) "Cloud 2 Key (Saved — enter to replace)" else "Groq / OpenRouter API Key") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    onSaveAiConfig(
                        ollamaEp, ollamaModel, cloud1Model,
                        geminiKey.takeIf { it.isNotBlank() },
                        cloud2Ep, cloud2Model,
                        cloud2Key.takeIf { it.isNotBlank() }
                    )
                    geminiKey = ""
                    cloud2Key = ""
                },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.Primary, contentColor = LiquidTokens.OnPrimary),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save AI Settings") }
        }

        // Local Model Manager (Tier 4 On-Device AI)
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Local Model Manager", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                TierPillBadge(tier = AiTier.PHONE_LOCAL_AI)
            }
            Text("Free ungated offline models from Hugging Face (no account needed). Saved in app-private storage: /data/user/0/com.safin.sidekick/files/models/", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp)

            if (modelDownloadProgress != null) {
                LinearProgressIndicator(progress = { modelDownloadProgress }, modifier = Modifier.fillMaxWidth(), color = LiquidTokens.TierPhoneLocal)
                Text(modelDownloadLabel ?: "Downloading...", color = LiquidTokens.TierPhoneLocal, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }

            LocalLlmManager.CATALOG.forEach { spec ->
                val isDownloaded = installedModels.any { it.name == spec.filename }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0x8005080E))
                        .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(spec.name, color = LiquidTokens.OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("${spec.sizeLabel} · ${spec.ramHint}", color = LiquidTokens.OnSurfaceVariant, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    Button(
                        onClick = { onDownloadModel(spec) },
                        enabled = modelDownloadProgress == null && !isDownloaded,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = LiquidTokens.TierPhoneLocal.copy(alpha = 0.25f), contentColor = LiquidTokens.TierPhoneLocal),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (isDownloaded) "Downloaded" else "Download (${spec.sizeLabel})")
                    }
                }
            }

            Button(
                onClick = onImportModel,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FFFFFF), contentColor = LiquidTokens.OnSurface),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Import .task / .litertlm From Storage") }

            if (installedModels.isNotEmpty()) {
                Text("Installed Models", color = LiquidTokens.OnSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                installedModels.forEach { file ->
                    val active = config.localModelPath == file.absolutePath
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(file.name, color = if (active) LiquidTokens.TierPhoneLocal else LiquidTokens.OnSurface, fontSize = 11.sp, maxLines = 1)
                            Text("${file.length() / (1024 * 1024)} MB" + if (active) " · Active" else "", color = LiquidTokens.OnSurfaceVariant, fontSize = 10.sp)
                        }
                        if (!active) {
                            TextButton(onClick = { onSelectLocalModel(file.absolutePath) }) {
                                Text("Use", color = LiquidTokens.Primary, fontSize = 11.sp)
                            }
                        }
                        IconButton(onClick = { onDeleteLocalModel(file) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete model", tint = LiquidTokens.OnSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Over-the-Air LAN App Updates
        Column(
            modifier = Modifier.fillMaxWidth().liquidGlassCard(RoundedCornerShape(26.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("App Updates (LAN OTA)", color = LiquidTokens.OnSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("v${BuildConfig.VERSION_NAME}", color = LiquidTokens.Primary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
            Text("Checks automatically on Wi-Fi whenever SideKick PC Companion is open.", color = LiquidTokens.OnSurfaceVariant, fontSize = 12.sp)
            Button(
                onClick = onCheckForUpdate, shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0x334ADE80), contentColor = LiquidTokens.StatusLan),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Check for App Update") }
            if (!updateStatus.isNullOrBlank()) {
                Text(updateStatus, color = LiquidTokens.OnSurfaceVariant, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }
}
