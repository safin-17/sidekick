package com.safin.sidekick.widgets

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.safin.sidekick.MainActivity
import com.safin.sidekick.R
import com.safin.sidekick.SideKickApp
import com.safin.sidekick.sync.LanConnectionState
import com.safin.sidekick.voice.VoiceOverlayActivity

class PlayPausePcAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        (context.applicationContext as? SideKickApp)?.syncClient?.sendPcControl("media_play_pause", null)
    }
}

class LockPcAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        (context.applicationContext as? SideKickApp)?.syncClient?.sendPcControl("lock_pc", null)
    }
}

class AgentDockWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val syncState = (context.applicationContext as? SideKickApp)?.syncClient?.state?.value
        val connected = syncState?.connectionState == LanConnectionState.LAN ||
            syncState?.connectionState == LanConnectionState.REMOTE
        val subtitle = when (syncState?.connectionState) {
            LanConnectionState.LAN -> "LAN ${syncState.latencyMs ?: 14}ms"
            LanConnectionState.REMOTE -> "Remote VPN"
            else -> "Ready · Tap Mic"
        }
        val subtitleColor = if (connected) Color(0xFF4ADE80) else Color(0xFF94A3B8)

        provideContent {
            Row(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ImageProvider(R.drawable.widget_liquid_glass_bg))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    provider = ImageProvider(R.mipmap.ic_launcher_foreground),
                    contentDescription = "SideKick",
                    modifier = GlanceModifier.size(38.dp)
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = "SideKick",
                        style = TextStyle(
                            color = ColorProvider(Color(0xFFF8FAFC)),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                    Text(
                        text = subtitle,
                        style = TextStyle(
                            color = ColorProvider(subtitleColor),
                            fontSize = 10.sp
                        ),
                        maxLines = 1
                    )
                }
                Spacer(modifier = GlanceModifier.width(6.dp))
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .background(ImageProvider(R.drawable.widget_glass_chip))
                        .clickable(actionRunCallback<PlayPausePcAction>()),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_play),
                        contentDescription = "Play/Pause PC",
                        colorFilter = ColorFilter.tint(ColorProvider(Color(0xFFE2E8F0))),
                        modifier = GlanceModifier.size(18.dp)
                    )
                }
                Spacer(modifier = GlanceModifier.width(6.dp))
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .background(ImageProvider(R.drawable.widget_glass_chip))
                        .clickable(actionRunCallback<LockPcAction>()),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_lock),
                        contentDescription = "Lock PC",
                        colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF7DD3FC))),
                        modifier = GlanceModifier.size(17.dp)
                    )
                }
                Spacer(modifier = GlanceModifier.width(6.dp))
                Box(
                    modifier = GlanceModifier
                        .size(40.dp)
                        .background(ImageProvider(R.drawable.widget_orb_pill))
                        .clickable(actionStartActivity<VoiceOverlayActivity>()),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_mic),
                        contentDescription = "Speak",
                        colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF070B12))),
                        modifier = GlanceModifier.size(20.dp)
                    )
                }
            }
        }
    }
}

class AgentDockWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AgentDockWidget()
}
