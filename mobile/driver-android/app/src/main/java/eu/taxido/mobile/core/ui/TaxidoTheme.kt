package eu.taxido.mobile.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Existing approved Brand Kit v3 colors: docs/branding/INTEGRATION.md.
@Composable
fun TaxidoTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val petrol = Color(0xFF15262D)
    val ivory = Color(0xFFF7F6F2)
    val coral = Color(0xFFF97848)
    val colors = if (dark) darkColorScheme(
        primary = coral, onPrimary = petrol, secondary = coral, onSecondary = petrol,
        background = petrol, onBackground = ivory, surface = Color(0xFF20343B), onSurface = ivory,
        surfaceVariant = Color(0xFF1B2E35), onSurfaceVariant = Color(0xFFBDC8C2), outline = Color(0xFF879B94),
    ) else lightColorScheme(
        primary = petrol, onPrimary = ivory, secondary = coral, onSecondary = petrol,
        background = ivory, onBackground = petrol, surface = Color.White, onSurface = petrol,
        surfaceVariant = Color(0xFFEEEFE9), onSurfaceVariant = Color(0xFF52605F), outline = Color(0xFF77847F),
    )
    MaterialTheme(colorScheme = colors, content = content)
}
