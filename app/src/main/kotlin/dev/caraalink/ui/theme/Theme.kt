package dev.caraalink.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

/** O21 "dashboard" palette: always dark, blue when things are fine, amber when something needs you. */
object Dash {
    val Background = Color(0xFF0A0D14)
    val Tile = Color(0xFF111722)
    val TileBorder = Color(0xFF1E293B)
    val Track = Color(0xFF172033)
    val Blue = Color(0xFF60A5FA)
    val Cyan = Color(0xFF38BDF8)
    val Amber = Color(0xFFFBBF24)
    val Orange = Color(0xFFF97316)
    val Text = Color(0xFFE8EEF6)
    val Muted = Color(0xFF94A3B8)
    val GlowBlue = Color(0xFF0F1E3A)
    val GlowAmber = Color(0xFF2A1D0A)
    val GlowIdle = Color(0xFF0E1626)
}

private val Scheme = darkColorScheme(
    primary = Dash.Blue, onPrimary = Color(0xFF04122E),
    primaryContainer = Dash.GlowBlue, onPrimaryContainer = Color(0xFFBFDBFE),
    secondary = Dash.Cyan, onSecondary = Color(0xFF082F49),
    tertiary = Dash.Amber, onTertiary = Color(0xFF1A0F02),
    tertiaryContainer = Dash.GlowAmber, onTertiaryContainer = Color(0xFFFDE68A),
    error = Dash.Amber, onError = Color(0xFF1A0F02),
    background = Dash.Background, onBackground = Dash.Text,
    surface = Dash.Background, onSurface = Dash.Text,
    surfaceVariant = Dash.Track, onSurfaceVariant = Dash.Muted,
    surfaceContainerLowest = Color(0xFF0B0F17), surfaceContainerLow = Color(0xFF0F1520),
    surfaceContainer = Dash.Tile, surfaceContainerHigh = Color(0xFF162033), surfaceContainerHighest = Color(0xFF1A2538),
    outline = Dash.TileBorder, outlineVariant = Dash.Track,
)

private val Base = Typography()
private val Type = Base.copy(
    headlineMedium = Base.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.Bold),
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.Bold),
)

@Composable
fun AaBridgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Type, content = content)
}
