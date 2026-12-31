package com.safin.sidekick.sync

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.safin.sidekick.SideKickApp
import com.safin.sidekick.ui.theme.LiquidTokens
import com.safin.sidekick.ui.theme.SideKickTheme
import com.safin.sidekick.ui.theme.liquidGlassCard
import com.safin.sidekick.ui.theme.liquidSuccessGlass
import kotlinx.coroutines.delay

class ShareToPcActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SideKickApp
        val syncClient = app.syncClient

        var label by mutableStateOf("Sending to PC...")
        var isDone by mutableStateOf(false)
        var isError by mutableStateOf(false)

        val sharedUris = extractSharedUris(intent)
        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()

        when {
            sharedUris.isNotEmpty() -> {
                label = if (sharedUris.size == 1) "Beaming file to PC..." else "Beaming ${sharedUris.size} files to PC..."
                syncClient.uploadFilesToPc(sharedUris)
                isDone = true
            }
            sharedText.isNotBlank() -> {
                val connected = syncClient.state.value.connectionState != LanConnectionState.OFFLINE
                if (connected) {
                    syncClient.pushClipboardToPc(sharedText)
                    label = "Copied to PC clipboard ✓"
                    isDone = true
                } else {
                    label = "PC offline — could not push"
                    isError = true
                }
            }
            else -> {
                label = "Nothing to share"
                isError = true
            }
        }

        setContent {
            SideKickTheme {
                LaunchedEffect(Unit) {
                    delay(1400L)
                    finish()
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 56.dp, start = 24.dp, end = 24.dp),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Row(
                        modifier = Modifier
                            .then(
                                if (isDone && !isError) Modifier.liquidSuccessGlass(CircleShape)
                                else Modifier.liquidGlassCard(CircleShape, elevated = true)
                            )
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = when {
                                isError -> Icons.Rounded.ErrorOutline
                                isDone -> Icons.Rounded.CheckCircle
                                else -> Icons.Rounded.LaptopWindows
                            },
                            contentDescription = null,
                            tint = when {
                                isError -> Color(0xFFFCA5A5)
                                isDone -> LiquidTokens.StatusLan
                                else -> LiquidTokens.Primary
                            },
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = label,
                            color = LiquidTokens.OnSurface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSharedUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                }
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                }
            }
            else -> emptyList()
        }
    }
}
