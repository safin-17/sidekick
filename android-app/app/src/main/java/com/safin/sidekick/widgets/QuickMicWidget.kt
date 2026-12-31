package com.safin.sidekick.widgets

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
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
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.unit.ColorProvider
import com.safin.sidekick.R
import com.safin.sidekick.SideKickApp
import com.safin.sidekick.voice.VoiceOverlayActivity

class PushClipboardWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? SideKickApp ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val uri = item?.uri
        val mime = uri?.let { runCatching { context.contentResolver.getType(it) }.getOrNull() }
        if (uri != null && mime?.startsWith("image/") == true) {
            app.syncClient.pushClipboardImageToPc(uri)
        } else {
            val txt = item?.coerceToText(context)?.toString().orEmpty()
            if (txt.isNotBlank()) app.syncClient.pushClipboardToPc(txt)
        }
    }
}

class QuickMicWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            Row(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ImageProvider(R.drawable.widget_liquid_glass_bg))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(44.dp)
                        .background(ImageProvider(R.drawable.widget_orb_pill))
                        .clickable(actionStartActivity<VoiceOverlayActivity>()),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_mic),
                        contentDescription = "Voice",
                        colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF070B12))),
                        modifier = GlanceModifier.size(22.dp)
                    )
                }
                Spacer(modifier = GlanceModifier.width(10.dp))
                Box(
                    modifier = GlanceModifier
                        .size(40.dp)
                        .background(ImageProvider(R.drawable.widget_glass_chip))
                        .clickable(actionRunCallback<PushClipboardWidgetAction>()),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_clip),
                        contentDescription = "Push Clipboard",
                        colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF7DD3FC))),
                        modifier = GlanceModifier.size(20.dp)
                    )
                }
            }
        }
    }
}

class QuickMicWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuickMicWidget()
}
