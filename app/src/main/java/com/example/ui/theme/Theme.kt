package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val NexPilotColorScheme = darkColorScheme(
    primary = PureWhite,
    onPrimary = OledBlack,
    primaryContainer = DarkGlassElevated,
    onPrimaryContainer = CrispWhite,
    secondary = AccentCyan,
    onSecondary = OledBlack,
    secondaryContainer = DarkGlassSurface,
    onSecondaryContainer = AccentCyan,
    tertiary = AccentViolet,
    onTertiary = OledBlack,
    background = OledBlack,
    onBackground = CrispWhite,
    surface = DarkGlassSurface,
    onSurface = CrispWhite,
    surfaceVariant = DarkGlassElevated,
    onSurfaceVariant = CoolSilver,
    outline = SubtleBorder,
    outlineVariant = SubtleBorderLight,
    error = DangerCoral,
    onError = OledBlack,
)

private val NexPilotShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun NexPilotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NexPilotColorScheme,
        typography = NexPilotTypography,
        shapes = NexPilotShapes,
        content = content,
    )
}
