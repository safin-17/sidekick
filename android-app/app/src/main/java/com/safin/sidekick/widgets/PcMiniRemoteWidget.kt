package com.safin.sidekick.widgets

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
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
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.unit.ColorProvider
import com.safin.sidekick.R
import com.safin.sidekick.SideKickApp
import com.safin.sidekick.voice.VoiceOverlayActivity

val PC_CMD_KEY = ActionParameters.Key<String>("pc_cmd")

class PcQuickCmdAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val cmd = parameters[PC_CMD_KEY] ?: return
        (context.applicationContext as? SideKickApp)?.syncClient?.sendPcControl(cmd, null)
    }
}

class PcMiniRemoteWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ImageProvider(R.drawable.widget_liquid_glass_bg))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RemoteIconBtn(R.drawable.ic_widget_play, "Play/Pause", "media_play_pause", GlanceModifier.defaultWeight())
                    Spacer(modifier = GlanceModifier.width(6.dp))
                    RemoteIconBtn(R.drawable.ic_widget_next, "Next", "media_next", GlanceModifier.defaultWeight())
                    Spacer(modifier = GlanceModifier.width(6.dp))
                    RemoteIconBtn(R.drawable.ic_widget_mute, "Mute", "mute", GlanceModifier.defaultWeight())
                }
                Spacer(modifier = GlanceModifier.height(6.dp))
                Row(
                    modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RemoteIconBtn(R.drawable.ic_widget_lock, "Lock PC", "lock_pc", GlanceModifier.defaultWeight())
                    Spacer(modifier = GlanceModifier.width(6.dp))
                    RemoteIconBtn(R.drawable.ic_widget_screen, "Screen Off", "screen_off", GlanceModifier.defaultWeight())
                    Spacer(modifier = GlanceModifier.width(6.dp))
                    Box(
                        modifier = GlanceModifier
                            .defaultWeight()
                            .height(42.dp)
                            .background(ImageProvider(R.drawable.widget_orb_pill))
                            .clickable(actionStartActivity<VoiceOverlayActivity>()),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            provider = ImageProvider(R.drawable.ic_widget_mic),
                            contentDescription = "Voice",
                            colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF070B12))),
                            modifier = GlanceModifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun RemoteIconBtn(iconRes: Int, label: String, cmd: String, modifier: GlanceModifier) {
    Box(
        modifier = modifier
            .height(42.dp)
            .background(ImageProvider(R.drawable.widget_glass_chip))
            .clickable(actionRunCallback<PcQuickCmdAction>(actionParametersOf(PC_CMD_KEY to cmd))),
        contentAlignment = Alignment.Center
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = label,
            colorFilter = ColorFilter.tint(ColorProvider(Color(0xFFE2E8F0))),
            modifier = GlanceModifier.size(19.dp)
        )
    }
}

class PcMiniRemoteWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PcMiniRemoteWidget()
}
