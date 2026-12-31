package com.safin.sidekick.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.safin.sidekick.data.AiTier

// Exact tokens from SideKick DESIGN.md — Liquid Glass (Stitch project 661171552807195397)
object LiquidTokens {
    val Background = Color(0xFF070B12)
    val SurfaceLowest = Color(0xFF05080E)
    val SurfaceLow = Color(0xFF0D1520)
    val SurfaceContainer = Color(0xFF131D2B)
    val Primary = Color(0xFF7DD3FC)
    val OnPrimary = Color(0xFF04283D)
    val OnSurface = Color(0xFFF1F5F9)
    val OnSurfaceVariant = Color(0xFFCBD5E1)
    val StatusLan = Color(0xFF4ADE80)
    val StatusCloud = Color(0xFFFBBF24)
    val StatusOffline = Color(0xFFDC2626)

    val TierLocalRule = Color(0xFFCBD5E1)
    val TierLaptop = Color(0xFF7DD3FC)
    val TierCloudOne = Color(0xFFC4B5FD)
    val TierCloudTwo = Color(0xFFFDBA74)
    val TierPhoneLocal = Color(0xFF6EE7B7)
    val TierQueued = Color(0xFFFDE047)

    fun tierColor(tier: AiTier): Color = when (tier) {
        AiTier.LOCAL_RULE -> TierLocalRule
        AiTier.LAPTOP -> TierLaptop
        AiTier.CLOUD_1 -> TierCloudOne
        AiTier.CLOUD_2 -> TierCloudTwo
        AiTier.PHONE_LOCAL_AI -> TierPhoneLocal
        AiTier.QUEUED -> TierQueued
    }
}

private val SideKickDarkScheme = darkColorScheme(
    primary = LiquidTokens.Primary,
    onPrimary = LiquidTokens.OnPrimary,
    background = LiquidTokens.Background,
    onBackground = LiquidTokens.OnSurface,
    surface = LiquidTokens.Background,
    onSurface = LiquidTokens.OnSurface,
    onSurfaceVariant = LiquidTokens.OnSurfaceVariant,
    surfaceContainerLowest = LiquidTokens.SurfaceLowest,
    surfaceContainerLow = LiquidTokens.SurfaceLow,
    surfaceContainer = LiquidTokens.SurfaceContainer
)

@Composable
fun SideKickTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SideKickDarkScheme,
        content = content
    )
}

@Composable
fun LiquidWallpaper(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(LiquidTokens.Background)
            .drawBehind {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x380EA5E9), Color.Transparent),
                        center = Offset(size.width * 0.15f, size.height * 0.10f),
                        radius = size.maxDimension * 0.65f
                    )
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x2438BDF8), Color.Transparent),
                        center = Offset(size.width * 0.88f, size.height * 0.28f),
                        radius = size.maxDimension * 0.55f
                    )
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x1F10B981), Color.Transparent),
                        center = Offset(size.width * 0.45f, size.height * 0.88f),
                        radius = size.maxDimension * 0.60f
                    )
                )
            },
        content = content
    )
}

fun Modifier.liquidGlassCard(
    shape: Shape = RoundedCornerShape(26.dp),
    elevated: Boolean = false
): Modifier = this
    .clip(shape)
    .background(
        brush = Brush.linearGradient(
            colors = if (elevated) {
                listOf(Color(0x1F0F172A), Color(0xCC0F172A), Color(0xE0070B12))
            } else {
                listOf(Color(0x18FFFFFF), Color(0x08FFFFFF), Color(0x940C1422))
            }
        )
    )
    .border(
        width = 1.dp,
        brush = Brush.verticalGradient(
            colors = if (elevated) {
                listOf(Color(0x4DFFFFFF), Color(0x1AFFFFFF), Color(0x12FFFFFF))
            } else {
                listOf(Color(0x38FFFFFF), Color(0x14FFFFFF), Color(0x0DFFFFFF))
            }
        ),
        shape = shape
    )

fun Modifier.liquidOrb(shape: Shape = CircleShape): Modifier = this
    .clip(shape)
    .background(
        brush = Brush.linearGradient(
            colors = listOf(Color(0xF5BAE6FD), Color(0xEB7DD3FC), Color(0xEB38BDF8))
        )
    )
    .border(1.dp, Color(0xBFE0F2FE), shape)

fun Modifier.liquidCrimsonGlass(shape: Shape = CircleShape): Modifier = this
    .clip(shape)
    .background(
        brush = Brush.linearGradient(
            colors = listOf(Color(0x61EF4444), Color(0x94B91C1C))
        )
    )
    .border(1.dp, Color(0x73FCA5A5), shape)

fun Modifier.liquidSuccessGlass(shape: Shape = CircleShape): Modifier = this
    .clip(shape)
    .background(
        brush = Brush.linearGradient(
            colors = listOf(Color(0x6610B981), Color(0x8C0284C7))
        )
    )
    .border(1.dp, Color(0x806EE7B7), shape)

@Composable
fun TierPillBadge(tier: AiTier, highlighted: Boolean = false, modifier: Modifier = Modifier) {
    val accent = LiquidTokens.tierColor(tier)
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(accent.copy(alpha = if (highlighted) 0.25f else 0.14f))
            .border(1.dp, accent.copy(alpha = if (highlighted) 0.65f else 0.35f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = tier.badge,
            color = accent,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium
        )
    }
}
