package com.safin.sidekick.widgets

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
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

class AgentDockWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val tabKey = ActionParameters.Key<String>("sidekick_open_tab")
        val syncState = (context.applicationContext as? SideKickApp)?.syncClient?.state?.value
        val connected = syncState?.connectionState == LanConnectionState.LAN
        val subtitle = if (connected) {
            "Connected · LAN ${syncState?.latencyMs ?: 14}ms"
        } else {
            "Ready · Tap to Speak"
        }
        val subtitleColor = if (connected) Color(0xFF4ADE80) else Color(0xFF94A3B8)

        provideContent {
            Row(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ImageProvider(R.drawable.widget_liquid_glass_bg))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    provider = ImageProvider(R.mipmap.ic_launcher_foreground),
                    contentDescription = "SideKick",
                    modifier = GlanceModifier.size(40.dp)
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = "SideKick",
                        style = TextStyle(
                            color = ColorProvider(Color(0xFFF8FAFC)),
                            fontSize = 15.sp,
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
                Row(
                    modifier = GlanceModifier
                        .background(ImageProvider(R.drawable.widget_glass_chip))
                        .padding(horizontal = 11.dp, vertical = 8.dp)
                        .clickable(
                            actionStartActivity<MainActivity>(
                                actionParametersOf(tabKey to "PC")
                            )
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PC",
                        style = TextStyle(
                            color = ColorProvider(Color(0xFF7DD3FC)),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
                Spacer(modifier = GlanceModifier.width(6.dp))
                Row(
                    modifier = GlanceModifier
                        .background(ImageProvider(R.drawable.widget_orb_pill))
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .clickable(actionStartActivity<VoiceOverlayActivity>()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Speak",
                        style = TextStyle(
                            color = ColorProvider(Color(0xFF070B12)),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
            }
        }
    }
}

class AgentDockWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AgentDockWidget()
}
