package com.example.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Deep Space Neumorphism & Glassmorphism Palette
val SpacePureBlack = Color(0xFF000000)
val SpaceDeepNavy = Color(0xFF0A0B10)
val SpaceGlassDark = Color(0xCC0D101B)       // ~80% translucent deep space glass
val SpaceGlassElevated = Color(0xD9141828)   // ~85% translucent elevated glass
val SpaceGlassHighlight = Color(0x1AFFFFFF)  // Subtle top specular sheen

// Primary Electric Violet -> Sunset Orange Accent Gradient
val ElectricViolet = Color(0xFF8A2BE2)
val ElectricVioletSoft = Color(0xFFA855F7)
val SunsetOrange = Color(0xFFFF7F50)
val SunsetCoral = Color(0xFFFF9A76)
val SoftWhite = Color(0xFFF5F5F5)
val MutedNebula = Color(0xFFA3AEC6)

val NexusAccentBrush = Brush.linearGradient(
    colors = listOf(ElectricViolet, SunsetOrange)
)

val NexusAccentHorizontalBrush = Brush.horizontalGradient(
    colors = listOf(ElectricViolet, SunsetOrange)
)

val GlassBorderBrush = Brush.linearGradient(
    colors = listOf(
        ElectricViolet.copy(alpha = 0.65f),
        Color.White.copy(alpha = 0.16f),
        SunsetOrange.copy(alpha = 0.55f)
    )
)

val GlassSubtleBorderBrush = Brush.linearGradient(
    colors = listOf(
        Color.White.copy(alpha = 0.22f),
        ElectricViolet.copy(alpha = 0.28f),
        SunsetOrange.copy(alpha = 0.22f)
    )
)

// Backwards-compatible theme tokens mapped cleanly to Deep Space Glassmorphism
val MidnightBg = SpacePureBlack
val MidnightDeep = SpaceDeepNavy
val MidnightSurface = Color(0xFF0E1019)
val MidnightSurfaceElevated = Color(0xFF151826)
val MidnightSurfaceVariant = Color(0xFF1D2134)
val MidnightOutline = Color(0xFF2B314C)

val EmeraldPrimary = Color(0xFF10B981)
val EmeraldBright = Color(0xFF34D399)
val EmeraldOnPrimary = Color(0xFF022C22)
val EmeraldContainer = Color(0xFF064E3B)
val EmeraldOnContainer = Color(0xFFA7F3D0)

val AmberSecondary = SunsetOrange
val AmberBright = SunsetCoral
val AmberOnSecondary = Color(0xFF2B0E00)
val AmberContainer = Color(0xFF3F1A0D)
val AmberOnContainer = Color(0xFFFFD8C7)

val CyanTertiary = Color(0xFF38BDF8)
val CyanBright = Color(0xFF7DD3FC)
val CyanContainer = Color(0xFF0B2F4A)

val VioletPrimary = ElectricViolet
val VioletBright = Color(0xFFC084FC)
val VioletContainer = Color(0xFF2D1252)

val TelegramSky = Color(0xFF29B6F6)
val TelegramDeep = Color(0xFF0284C7)

val CrimsonError = Color(0xFFEF4444)
val CrimsonContainer = Color(0xFF450A0A)
val CrimsonOnContainer = Color(0xFFFECACA)

val TextPrimary = SoftWhite
val TextSecondary = MutedNebula

// Light fallback palette
val LightBg = Color(0xFFF8FAFC)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFE2E8F0)
val LightOutline = Color(0xFFCBD5E1)
val EmeraldDarkPrimary = Color(0xFF059669)
val AmberDarkSecondary = Color(0xFFD97706)
