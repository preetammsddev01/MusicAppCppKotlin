package com.example.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

val AetherShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

/** Ensures dynamic album-art accents keep crisp contrast on light platinum glass surfaces. */
private fun ensureReadableOnLightGlass(color: Color): Color {
    val lum = color.luminance()
    if (lum <= 0.34f) return color
    val factor = (0.58f / lum.coerceAtLeast(0.35f)).coerceIn(0.38f, 0.72f)
    return Color(
        red = (color.red * factor).coerceIn(0f, 1f),
        green = (color.green * factor).coerceIn(0f, 1f),
        blue = (color.blue * factor).coerceIn(0f, 1f),
        alpha = 1f
    )
}

@Composable
fun AetherAudioTheme(
    dynamicAccent: Color = StudioAmber,
    dynamicSecondary: Color = LosslessCyan,
    content: @Composable () -> Unit
) {
    val readablePrimary = ensureReadableOnLightGlass(dynamicAccent)
    val readableSecondary = ensureReadableOnLightGlass(dynamicSecondary)

    val animatedPrimary by animateColorAsState(
        targetValue = readablePrimary,
        animationSpec = tween(durationMillis = 500),
        label = "primaryAccentAnim"
    )
    val animatedSecondary by animateColorAsState(
        targetValue = readableSecondary,
        animationSpec = tween(durationMillis = 500),
        label = "secondaryAccentAnim"
    )

    val onPrimaryColor = if (animatedPrimary.luminance() > 0.45f) TextPrimary else Color.White

    val colorScheme = lightColorScheme(
        primary = animatedPrimary,
        onPrimary = onPrimaryColor,
        primaryContainer = animatedPrimary.copy(alpha = 0.14f),
        onPrimaryContainer = animatedPrimary,
        secondary = animatedSecondary,
        onSecondary = Color.White,
        secondaryContainer = animatedSecondary.copy(alpha = 0.14f),
        onSecondaryContainer = animatedSecondary,
        tertiary = VerifiedEmerald,
        onTertiary = Color.White,
        background = ObsidianBg,
        onBackground = TextPrimary,
        surface = StudioConsole,
        onSurface = TextPrimary,
        surfaceVariant = TonalRack,
        onSurfaceVariant = TextSecondary,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = ElevatedRack,
        surfaceContainer = StudioConsole,
        surfaceContainerHigh = TonalRack,
        outline = HairlineBorder,
        outlineVariant = HairlineBorder.copy(alpha = 0.65f),
        error = ErrorCoral,
        onError = Color.White
    )

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AetherTypography,
        shapes = AetherShapes,
        content = content
    )
}
