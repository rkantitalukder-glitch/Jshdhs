package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val AutoTaskDarkColorScheme = darkColorScheme(
    primary = ElectricVioletSoft,
    onPrimary = SoftWhite,
    primaryContainer = VioletContainer,
    onPrimaryContainer = VioletBright,
    secondary = SunsetOrange,
    onSecondary = AmberOnSecondary,
    secondaryContainer = AmberContainer,
    onSecondaryContainer = AmberOnContainer,
    tertiary = CyanTertiary,
    tertiaryContainer = CyanContainer,
    background = SpacePureBlack,
    onBackground = SoftWhite,
    surface = SpaceDeepNavy,
    onSurface = SoftWhite,
    surfaceVariant = MidnightSurfaceVariant,
    onSurfaceVariant = MutedNebula,
    surfaceContainerLowest = SpacePureBlack,
    surfaceContainerLow = SpaceDeepNavy,
    surfaceContainer = MidnightSurface,
    surfaceContainerHigh = MidnightSurfaceElevated,
    surfaceContainerHighest = MidnightSurfaceVariant,
    outline = MidnightOutline,
    outlineVariant = MidnightOutline.copy(alpha = 0.5f),
    error = CrimsonError,
    errorContainer = CrimsonContainer,
    onErrorContainer = CrimsonOnContainer
)

private val AutoTaskLightColorScheme = lightColorScheme(
    primary = EmeraldDarkPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD1FAE5),
    onPrimaryContainer = Color(0xFF064E3B),
    secondary = AmberDarkSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFEF3C7),
    onSecondaryContainer = Color(0xFF78350F),
    background = LightBg,
    onBackground = Color(0xFF0F172A),
    surface = LightSurface,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = Color(0xFF475569),
    outline = LightOutline,
    error = CrimsonError
)

private val AutoTaskShapes = Shapes(
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(24.dp),
    large = RoundedCornerShape(28.dp)
)

@Composable
fun AutoTaskTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) AutoTaskDarkColorScheme else AutoTaskLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = AutoTaskTypography,
        shapes = AutoTaskShapes,
        content = content
    )
}
