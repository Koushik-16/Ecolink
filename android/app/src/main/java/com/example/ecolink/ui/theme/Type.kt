package com.example.ecolink.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.example.ecolink.R

/** One variable font file for all weights. Android fills in scripts it does not contain. */
@OptIn(ExperimentalTextApi::class)
private val Manrope = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold)
        .map { Font(R.font.manrope, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight))) }
)

private fun TextStyle.manrope(weight: FontWeight) = copy(fontFamily = Manrope, fontWeight = weight)

internal val EcolinkTypography = Typography().run {
    copy(
        displayLarge = displayLarge.manrope(FontWeight.Bold),
        displayMedium = displayMedium.manrope(FontWeight.Bold),
        displaySmall = displaySmall.manrope(FontWeight.Bold),
        headlineLarge = headlineLarge.manrope(FontWeight.ExtraBold),
        headlineMedium = headlineMedium.manrope(FontWeight.ExtraBold),
        headlineSmall = headlineSmall.manrope(FontWeight.Bold),
        titleLarge = titleLarge.manrope(FontWeight.Bold),
        titleMedium = titleMedium.manrope(FontWeight.Bold),
        titleSmall = titleSmall.manrope(FontWeight.Bold),
        bodyLarge = bodyLarge.manrope(FontWeight.Medium),
        bodyMedium = bodyMedium.manrope(FontWeight.Medium),
        bodySmall = bodySmall.manrope(FontWeight.Medium),
        labelLarge = labelLarge.manrope(FontWeight.Bold),
        labelMedium = labelMedium.manrope(FontWeight.SemiBold),
        labelSmall = labelSmall.manrope(FontWeight.SemiBold),
    )
}
