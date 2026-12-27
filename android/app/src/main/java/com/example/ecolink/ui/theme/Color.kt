package com.example.ecolink.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** The two colours of the app icon. */
private val BrandBlue = Color(0xFF2A5BFF)
private val BrandTeal = Color(0xFF00BFA6)

/** Dark enough for white text everywhere. */
val BrandGradient = Brush.linearGradient(listOf(Color(0xFF2450E6), Color(0xFF0B6FB0), Color(0xFF008573)))

/** For shapes without text, such as progress and the mark. */
val BrandAccent = Brush.linearGradient(listOf(BrandBlue, BrandTeal))

/** Tertiary means "connected" in the whole app. */
internal val LightColors = lightColorScheme(
    primary = Color(0xFF2352DC),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE5FF),
    onPrimaryContainer = Color(0xFF00174D),
    secondary = Color(0xFF4B5A7B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E8F9),
    onSecondaryContainer = Color(0xFF121E38),
    tertiary = Color(0xFF00705F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC4F4E8),
    onTertiaryContainer = Color(0xFF00201A),
    background = Color(0xFFF4F7FD),
    onBackground = Color(0xFF141B2B),
    surface = Color(0xFFF4F7FD),
    onSurface = Color(0xFF141B2B),
    surfaceVariant = Color(0xFFE2E8F4),
    onSurfaceVariant = Color(0xFF515C74),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFECF1FA),
    surfaceContainerHigh = Color(0xFFE5EBF7),
    surfaceContainerHighest = Color(0xFFDDE4F2),
    outline = Color(0xFF757F96),
    outlineVariant = Color(0xFFD2DAE9),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFABC1FF),
    onPrimary = Color(0xFF002780),
    primaryContainer = Color(0xFF23418F),
    onPrimaryContainer = Color(0xFFDDE5FF),
    secondary = Color(0xFFB9C6E6),
    onSecondary = Color(0xFF23304C),
    secondaryContainer = Color(0xFF2B395A),
    onSecondaryContainer = Color(0xFFDDE6FC),
    tertiary = Color(0xFF55DCC2),
    onTertiary = Color(0xFF00382E),
    tertiaryContainer = Color(0xFF0E4A40),
    onTertiaryContainer = Color(0xFFC4F4E8),
    background = Color(0xFF0B1122),
    onBackground = Color(0xFFE3E9F7),
    surface = Color(0xFF0B1122),
    onSurface = Color(0xFFE3E9F7),
    surfaceVariant = Color(0xFF27324C),
    onSurfaceVariant = Color(0xFFABB6CE),
    surfaceContainerLowest = Color(0xFF070C19),
    surfaceContainerLow = Color(0xFF141D33),
    surfaceContainer = Color(0xFF18223A),
    surfaceContainerHigh = Color(0xFF1F2A45),
    surfaceContainerHighest = Color(0xFF283451),
    outline = Color(0xFF7F8AA3),
    outlineVariant = Color(0xFF313D59),
)
