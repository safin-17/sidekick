package com.safin.sidekick.widgets

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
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
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.safin.sidekick.MainActivity
import com.safin.sidekick.R
import com.safin.sidekick.data.SideKickDatabase

class RefreshPinnedAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        PinnedOutputWidget().updateAll(context)
    }
}

class PinnedOutputWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dao = SideKickDatabase.get(context).dao()
        val initial = runCatching { dao.listPinnedOnce() }.getOrDefault(emptyList())

        provideContent {
            // Live Room Flow keeps the home-screen widget synced automatically on every insert/delete.
            val items by dao.observePinned().collectAsState(initial = initial)

            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ImageProvider(R.drawable.widget_liquid_glass_bg))
                    .padding(14.dp)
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
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = GlanceModifier.defaultWeight()
                    )
                    if (items.isNotEmpty()) {
                        Box(
                            modifier = GlanceModifier
                                .background(ImageProvider(R.drawable.widget_glass_chip))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${items.size}",
                                style = TextStyle(
                                    color = ColorProvider(Color(0xFF7DD3FC)),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }
                        Spacer(modifier = GlanceModifier.width(6.dp))
                    }
                    Box(
                        modifier = GlanceModifier
                            .background(ImageProvider(R.drawable.widget_glass_chip))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .clickable(actionRunCallback<RefreshPinnedAction>()),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "↻",
                            style = TextStyle(
                                color = ColorProvider(Color(0xFFE2E8F0)),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }

                Spacer(modifier = GlanceModifier.height(10.dp))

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
                            text = "Say \"remind me...\" or push a note from PC.",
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
                                .padding(horizontal = 10.dp, vertical = 7.dp),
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
                            Text(
                                text = if (item.sourceDevice.equals("pc", ignoreCase = true)) "PC" else "Phone",
                                style = TextStyle(
                                    color = ColorProvider(Color(0xFF7DD3FC)),
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }
                        if (idx < items.take(4).lastIndex) {
                            Spacer(modifier = GlanceModifier.height(6.dp))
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
