package com.galaxyrio.gracelauncher.search

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Match the launcher's default settings type. Device fonts supply missing glyphs, including CJK.
private val josefin = FontFamily((100..700 step 100).map { weight ->
    Font(R.font.josefin_sans, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
})

private fun style(size: Int, height: Int, tracking: Float, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = josefin, fontSize = size.sp, lineHeight = height.sp, fontWeight = weight, letterSpacing = tracking.sp)

internal val searchTypography = Typography(
    fontFamily = josefin,
    headlineLarge = style(32, 38, -.4f, FontWeight.SemiBold),
    headlineSmall = style(24, 30, 0f, FontWeight.SemiBold),
    titleLarge = style(21, 27, 0f, FontWeight.SemiBold),
    titleMedium = style(16, 22, .1f, FontWeight.SemiBold),
    bodyLarge = style(16, 23, .15f),
    bodyMedium = style(14, 20, .15f),
    labelLarge = style(14, 20, .1f, FontWeight.SemiBold),
    labelMedium = style(12, 16, .3f, FontWeight.SemiBold),
)
