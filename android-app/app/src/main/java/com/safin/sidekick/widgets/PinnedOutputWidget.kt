package com.safin.sidekick.widgets

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import androidx.glance.appwidget.updateAll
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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.safin.sidekick.MainActivity
import com.safin.sidekick.R
import com.safin.sidekick.SideKickApp
import com.safin.sidekick.data.SideKickDatabase
import com.safin.sidekick.voice.VoiceOverlayActivity

val PINNED_ID_KEY = ActionParameters.Key<String>("pinned_id")

class RefreshPinnedAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        PinnedOutputWidget().updateAll(context)
    }
}

class CompletePinnedAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[PINNED_ID_KEY] ?: return
        val app = context.applicationContext as? SideKickApp
        if (app != null) {
            app.syncClient.deletePinnedItem(id)
        } else {
            SideKickDatabase.get(context).dao().deletePinned(id)
            PinnedOutputWidget().updateAll(context)
        }
    }
}

class PinnedOutputWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dao = SideKickDatabase.get(context).dao()
        val initial = runCatching { dao.listPinnedOnce() }.getOrDefault(emptyList())

        provideContent {
            val items by dao.observePinned().collectAsState(initial = initial)

            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ImageProvider(R.drawable.widget_liquid_glass_bg))
                    .padding(12.dp)
                    .clickable(actionStartActivity<MainActivity>())
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Pinned & Reminders",
                        style = TextStyle(
                            color = ColorProvider(Color(0xFFF8FAFC)),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = GlanceModifier.defaultWeight()
                    )
                    Box(
                        modifier = GlanceModifier
                            .size(28.dp)
                            .background(ImageProvider(R.drawable.widget_orb_pill))
                            .clickable(actionStartActivity<VoiceOverlayActivity>()),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            provider = ImageProvider(R.drawable.ic_widget_mic),
                            contentDescription = "Add by voice",
                            colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF070B12))),
                            modifier = GlanceModifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = GlanceModifier.width(6.dp))
                    Box(
                        modifier = GlanceModifier
                            .background(ImageProvider(R.drawable.widget_glass_chip))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .clickable(actionRunCallback<RefreshPinnedAction>()),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "↻",
                            style = TextStyle(
                                color = ColorProvider(Color(0xFFE2E8F0)),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }

                Spacer(modifier = GlanceModifier.height(8.dp))

                if (items.isEmpty()) {
                    Column(
                        modifier = GlanceModifier
                            .fillMaxWidth()
                            .background(ImageProvider(R.drawable.widget_item_glass))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "Nothing pinned yet",
                            style = TextStyle(
                                color = ColorProvider(Color(0xFFE2E8F0)),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        )
                        Text(
                            text = "Tap the mic or push a note from PC.",
                            style = TextStyle(
                                color = ColorProvider(Color(0xFF94A3B8)),
                                fontSize = 10.sp
                            )
                        )
                    }
                } else {
                    items.take(4).forEachIndexed { idx, item ->
                        Row(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .background(ImageProvider(R.drawable.widget_item_glass))
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = GlanceModifier
                                    .width(3.dp)
                                    .height(20.dp)
                                    .background(ImageProvider(R.drawable.widget_accent_bar))
                            ) {}
                            Spacer(modifier = GlanceModifier.width(8.dp))
                            Column(modifier = GlanceModifier.defaultWeight()) {
                                Text(
                                    text = item.title,
                                    style = TextStyle(
                                        color = ColorProvider(Color(0xFFF1F5F9)),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    maxLines = 1
                                )
                                if (item.body.isNotBlank()) {
                                    Text(
                                        text = item.body,
                                        style = TextStyle(
                                            color = ColorProvider(Color(0xFF94A3B8)),
                                            fontSize = 10.sp
                                        ),
                                        maxLines = 1
                                    )
                                }
                            }
                            Spacer(modifier = GlanceModifier.width(6.dp))
                            Box(
                                modifier = GlanceModifier
                                    .size(26.dp)
                                    .background(ImageProvider(R.drawable.widget_glass_chip))
                                    .clickable(
                                        actionRunCallback<CompletePinnedAction>(
                                            actionParametersOf(PINNED_ID_KEY to item.id)
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    provider = ImageProvider(R.drawable.ic_widget_check),
                                    contentDescription = "Complete",
                                    colorFilter = ColorFilter.tint(ColorProvider(Color(0xFF6EE7B7))),
                                    modifier = GlanceModifier.size(14.dp)
                                )
                            }
                        }
                        if (idx < items.take(4).lastIndex) {
                            Spacer(modifier = GlanceModifier.height(5.dp))
                        }
                    }
                }
            }
        }
    }
}

class PinnedOutputWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PinnedOutputWidget()
}
