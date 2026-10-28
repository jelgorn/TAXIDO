package eu.taxido.customer.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF006B5D), onPrimary = Color.White,
    primaryContainer = Color(0xFF9CF2DC), onPrimaryContainer = Color(0xFF00201A),
    secondary = Color(0xFF914A2A), surface = Color(0xFFF7FAF7), onSurface = Color(0xFF17201D),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7ED5BF), onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF005144), onPrimaryContainer = Color(0xFF9CF2DC),
    secondary = Color(0xFFFFB595), surface = Color(0xFF101512), onSurface = Color(0xFFDFE5DF),
)

@Composable
fun CustomerTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
