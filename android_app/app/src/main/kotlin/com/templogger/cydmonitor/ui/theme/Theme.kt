package com.templogger.cydmonitor.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.templogger.cydmonitor.model.TempMood

private val DarkColorScheme = darkColorScheme(
    primary = AccentBlue,
    secondary = AccentEmerald,
    tertiary = AccentAmber,
    background = BgObsidian,
    surface = CardGlass,
    surfaceVariant = CardGlassElevated,
    onPrimary = BgObsidian,
    onSecondary = BgObsidian,
    onTertiary = BgObsidian,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    onSurfaceVariant = TextMuted,
    outline = CardBorder,
    error = AccentError,
)

@Composable
fun CYDTempMonitorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = Typography,
        content = content,
    )
}

fun moodAccentColor(mood: TempMood): Color = when (mood) {
    TempMood.COLD -> AccentBlue
    TempMood.HOT -> AccentAmber
    TempMood.COMFY, TempMood.NONE -> AccentEmerald
}

@Composable
fun rememberMoodAmbientColor(mood: TempMood): Color {
    val target = moodAccentColor(mood)
    val animated by animateColorAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = 700),
        label = "moodAmbientColor",
    )
    return animated
}

@Composable
fun MoodAmbientBackground(
    mood: TempMood,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val ambient = rememberMoodAmbientColor(mood)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BgObsidian)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        ambient.copy(alpha = 0.22f),
                        BgSlate.copy(alpha = 0.72f),
                        BgObsidian,
                    ),
                    center = Offset(240f, 180f),
                    radius = 1150f,
                )
            )
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        AccentBlue.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                    center = Offset(900f, 1600f),
                    radius = 900f,
                )
            ),
        content = content,
    )
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    borderColor: Color = CardBorder.copy(alpha = 0.75f),
    borderWidth: Dp = 1.dp,
    containerColor: Color = CardGlass.copy(alpha = 0.84f),
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        border = BorderStroke(borderWidth, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        content = content,
    )
}
