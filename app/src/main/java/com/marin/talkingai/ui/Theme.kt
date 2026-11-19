package com.marin.talkingai.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val MarinPink = Color(0xFFFF7EB0)
val MarinPinkDeep = Color(0xFFE0558F)
val MarinGold = Color(0xFFF2CF8A)
val NightBrown = Color(0xFF1A1210)
val CardBrown = Color(0xFF2A1E1A)
val SoftText = Color(0xFFF6EDE8)

private val colors = darkColorScheme(
    primary = MarinPink,
    onPrimary = Color(0xFF2B0A18),
    secondary = MarinGold,
    onSecondary = Color(0xFF2A1E00),
    background = NightBrown,
    onBackground = SoftText,
    surface = CardBrown,
    onSurface = SoftText,
    surfaceVariant = Color(0xFF3A2A25),
    onSurfaceVariant = Color(0xFFD9C6BE),
    error = Color(0xFFFF8A80),
)

@Composable
fun MarinTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
