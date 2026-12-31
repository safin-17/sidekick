package com.safin.sidekick.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.safin.sidekick.SideKickApp
import com.safin.sidekick.sync.SideKickSyncService
import com.safin.sidekick.ui.theme.LiquidTokens
import com.safin.sidekick.ui.theme.SideKickTheme
import com.safin.sidekick.ui.theme.TierPillBadge
import com.safin.sidekick.ui.theme.liquidCrimsonGlass
import com.safin.sidekick.ui.theme.liquidGlassCard
import com.safin.sidekick.ui.theme.liquidOrb
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private enum class OverlayPhase { LISTENING, THINKING, DONE, ERROR }

/**
 * Floating translucent Liquid Glass voice pill launched directly from the home-screen widget
 * or Quick Settings tile so users can speak commands without opening the full SideKick app.
 */
class VoiceOverlayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        runCatching { startForegroundService(Intent(this, SideKickSyncService::class.java)) }

        val app = application as SideKickApp
        setContent {
            SideKickTheme {
                VoiceOverlaySheet(
                    app = app,
                    onDismiss = { finish() }
                )
            }
        }
    }
}

@Composable
private fun VoiceOverlaySheet(
    app: SideKickApp,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncState by app.syncClient.state.collectAsState()

    var phase by remember { mutableStateOf(OverlayPhase.LISTENING) }
    var statusTitle by remember { mutableStateOf("Listening...") }
    var messageText by remember { mutableStateOf("Speak a command for your phone or PC") }
    var hasMic by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val voiceInput = remember { AndroidVoiceInput(context) }
    DisposableEffect(Unit) {
        onDispose { voiceInput.destroy() }
    }

    val beginListening: () -> Unit = {
        phase = OverlayPhase.LISTENING
        statusTitle = "Listening..."
        messageText = "Speak a command for your phone or PC"
        voiceInput.start(
            onPartial = { partial ->
                if (partial.isNotBlank()) messageText = partial
            },
            onFinal = { spoken ->
                val clean = spoken.trim()
                if (clean.isBlank()) {
                    phase = OverlayPhase.ERROR
                    statusTitle = "Didn't catch that"
                    messageText = "Tap the orb to try again"
                    return@start
                }
                phase = OverlayPhase.THINKING
                statusTitle = "Thinking..."
                messageText = clean
                scope.launch {
                    val config = app.prefs.configFlow.first()
                    app.syncClient.sendPhoneCommand(clean, config) { reply ->
                        phase = OverlayPhase.DONE
                        statusTitle = "Done"
                        messageText = reply.ifBlank { "Sent" }
                        scope.launch {
                            delay(1600L)
                            onDismiss()
                        }
                    }
                }
            },
            onError = { err ->
                phase = OverlayPhase.ERROR
                statusTitle = "Voice paused"
                messageText = err
            }
        )
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMic = granted
        if (granted) {
            beginListening()
        } else {
            phase = OverlayPhase.ERROR
            statusTitle = "Mic required"
            messageText = "Grant microphone permission to use voice from the widget."
            scope.launch {
                delay(1800L)
                onDismiss()
            }
        }
    }

    LaunchedEffect(Unit) {
        if (hasMic) {
            beginListening()
        } else {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "voice_pulse")
    val orbScale by pulseTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_scale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) {
                voiceInput.cancel()
                onDismiss()
            }
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 22.dp)
                .fillMaxWidth()
                .liquidGlassCard(RoundedCornerShape(28.dp), elevated = true)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) {}
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .scale(if (phase == OverlayPhase.LISTENING || phase == OverlayPhase.THINKING) orbScale else 1f)
                        .liquidOrb(CircleShape)
                        .clickable {
                            if (phase == OverlayPhase.ERROR) {
                                if (hasMic) beginListening() else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else if (phase == OverlayPhase.LISTENING) {
                                voiceInput.stop()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (phase == OverlayPhase.LISTENING) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                        contentDescription = "Voice",
                        tint = LiquidTokens.OnPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = statusTitle,
                            color = LiquidTokens.OnSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        TierPillBadge(tier = syncState.activeTier)
                    }
                    Text(
                        text = "SideKick · Home Screen Voice",
                        color = LiquidTokens.OnSurfaceVariant.copy(alpha = 0.72f),
                        fontSize = 10.sp
                    )
                }

                IconButton(
                    onClick = {
                        voiceInput.cancel()
                        onDismiss()
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = LiquidTokens.OnSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x6605080E))
                    .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(
                    text = messageText,
                    color = if (phase == OverlayPhase.ERROR) Color(0xFFFCA5A5) else LiquidTokens.OnSurface,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
            }

            if (phase == OverlayPhase.LISTENING) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .liquidCrimsonGlass(CircleShape)
                            .clickable {
                                voiceInput.cancel()
                                onDismiss()
                            }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Cancel", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1.3f)
                            .liquidOrb(CircleShape)
                            .clickable { voiceInput.stop() }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = null,
                            tint = LiquidTokens.OnPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Send Now", color = LiquidTokens.OnPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
