package dev.caraalink.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Charcoal and blue: always dark, blue when things are fine, amber when something needs you. */
object Dash {
    val Background = Color(0xFF0E1013)
    val Tile = Color(0xFF1A1D22)
    val TileBorder = Color(0xFF2A2E35)
    val Track = Color(0xFF22262C)
    val Blue = Color(0xFF4C7DFF)
    val Cyan = Color(0xFF8AA9FF)
    // A soft amber dot of attention; no orange gradients any more.
    val Amber = Color(0xFFF2B544)
    val Orange = Amber
    val Text = Color(0xFFEDEEF0)
    val Muted = Color(0xFFA3A8B0)
    val Off = Color(0xFF4B5058)
    val GlowBlue = Color(0xFF151D33)
    val GlowAmber = Color(0xFF1B1915)
    val GlowIdle = Color(0xFF15181C)
}

private val Scheme = darkColorScheme(
    primary = Dash.Blue, onPrimary = Color.White,
    primaryContainer = Dash.GlowBlue, onPrimaryContainer = Color(0xFFD3DEFF),
    secondary = Dash.Cyan, onSecondary = Color(0xFF0E1013),
    tertiary = Dash.Amber, onTertiary = Color(0xFF1A0F02),
    tertiaryContainer = Dash.GlowAmber, onTertiaryContainer = Color(0xFFFDE68A),
    error = Dash.Amber, onError = Color(0xFF1A0F02),
    background = Dash.Background, onBackground = Dash.Text,
    surface = Dash.Background, onSurface = Dash.Text,
    surfaceVariant = Dash.Track, onSurfaceVariant = Dash.Muted,
    surfaceContainerLowest = Color(0xFF0B0D10), surfaceContainerLow = Color(0xFF14171B),
    surfaceContainer = Dash.Tile, surfaceContainerHigh = Color(0xFF22262C), surfaceContainerHighest = Color(0xFF2A2E35),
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

// Rounder corners everywhere, to match the pill buttons and the tiles.
private val Shapes = androidx.compose.material3.Shapes(
    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

@Composable
fun AaBridgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Type, shapes = Shapes, content = content)
}
