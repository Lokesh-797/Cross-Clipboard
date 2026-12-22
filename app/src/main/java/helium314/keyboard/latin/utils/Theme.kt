// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

private val CrossDarkColorScheme = darkColorScheme(
    primary = Color(0xFF5EB8FF),
    onPrimary = Color(0xFF061024),
    primaryContainer = Color(0xFF1E3A6E),
    onPrimaryContainer = Color(0xFFDCEBFF),
    secondary = Color(0xFF8FB4E8),
    onSecondary = Color(0xFF07132A),
    secondaryContainer = Color(0xFF142447),
    onSecondaryContainer = Color(0xFFDCEBFF),
    tertiary = Color(0xFF2ED6F5),
    background = Color(0xFF050812),
    onBackground = Color(0xFFF2F6FF),
    surface = Color(0xFF070C1F),
    onSurface = Color(0xFFF2F6FF),
    surfaceVariant = Color(0xFF111D40),
    onSurfaceVariant = Color(0xFF9CB2D6),
    surfaceContainerLowest = Color(0xFF04060D),
    surfaceContainerLow = Color(0xFF0A1026),
    surfaceContainer = Color(0xFF0B1330),
    surfaceContainerHigh = Color(0xFF111D40),
    surfaceContainerHighest = Color(0xFF172752),
    outline = Color(0xFF2A4372),
    outlineVariant = Color(0xFF1E3257),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A060A),
)

@Composable
fun Theme(dark: Boolean = true, content: @Composable () -> Unit) {
    val material3 = Typography()
    MaterialTheme(
        colorScheme = CrossDarkColorScheme,
        typography = Typography(
            titleLarge = material3.titleLarge.copy(fontWeight = FontWeight.Bold),
            titleMedium = material3.titleMedium.copy(fontWeight = FontWeight.Bold),
            titleSmall = material3.titleSmall.copy(fontWeight = FontWeight.Bold)
        ),
        content = content
    )
}

const val previewDark = true
