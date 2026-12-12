package com.collie.client.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Terracotta = Color(0xFFE07A5F)
val TerracottaDark = Color(0xFFC85A3F)
val CobaltAccent = Color(0xFF4A8FE7)
val EmeraldOk = Color(0xFF3FB984)
val AmberWarn = Color(0xFFF4A261)
val RoseError = Color(0xFFE76F51)

private val DarkScheme = darkColorScheme(
    primary = Terracotta,
    onPrimary = Color(0xFF14171F),
    primaryContainer = Color(0xFF3E241E),
    onPrimaryContainer = Color(0xFFFFDBD1),
    secondary = CobaltAccent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF1E2F47),
    onSecondaryContainer = Color(0xFFD6E4FF),
    tertiary = EmeraldOk,
    background = Color(0xFF0E1117),
    onBackground = Color(0xFFECEFF4),
    surface = Color(0xFF161B24),
    onSurface = Color(0xFFECEFF4),
    surfaceVariant = Color(0xFF202734),
    onSurfaceVariant = Color(0xFFAAB2C0),
    outline = Color(0xFF323B4C),
    error = RoseError
)

private val LightScheme = lightColorScheme(
    primary = TerracottaDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBD1),
    onPrimaryContainer = Color(0xFF3A0B01),
    secondary = Color(0xFF2B6CB0),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCEAFB),
    onSecondaryContainer = Color(0xFF0D2B4E),
    tertiary = Color(0xFF1E8E5A),
    background = Color(0xFFF7F6F2),
    onBackground = Color(0xFF1A1D24),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1D24),
    surfaceVariant = Color(0xFFEDEBE4),
    onSurfaceVariant = Color(0xFF525866),
    outline = Color(0xFFD2D0C8),
    error = Color(0xFFC53030)
)

@Composable
fun CollieTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        content = content
    )
}
