package uz.mymusic.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import uz.mymusic.app.R

val Ink = Color(0xFF0A0A12)
val Raised = Color(0xFF1B1B27)
val Muted = Color(0xFFA3A3B5)
val Lilac = Color(0xFFCF9CF0)
val Lime = Color(0xFFC9DC5C)
val Amber = Color(0xFFF5BC4B)
val Plum = Color(0xFF3D1152)

/** Fallback covers, chosen by the track's hash so a track always looks the same. */
private val CoverPairs = listOf(
    Color(0xFFB04BD8) to Color(0xFF3A1560), Color(0xFFE0567F) to Color(0xFF4A1238),
    Color(0xFF4F7BE8) to Color(0xFF141E5A), Color(0xFF33A58B) to Color(0xFF0B3440),
    Color(0xFFE08A3C) to Color(0xFF5A1D22), Color(0xFF8E9B2F) to Color(0xFF263212),
)

fun coverBrush(sha256: String): Brush {
    val (from, to) = CoverPairs[(sha256.take(4).toIntOrNull(16) ?: 0) % CoverPairs.size]
    return Brush.linearGradient(listOf(from, to))
}

@OptIn(ExperimentalTextApi::class)
private val Jakarta = FontFamily(
    listOf(400, 500, 600, 700).map {
        Font(R.font.jakarta, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
    },
)

private fun style(size: Int, line: Int, weight: Int) =
    TextStyle(fontFamily = Jakarta, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight))

@Composable
fun MyMusicTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Lilac, onPrimary = Plum, secondary = Lime, onSecondary = Ink, background = Ink, onBackground = Color.White,
        surface = Ink, onSurface = Color.White, onSurfaceVariant = Muted, surfaceContainer = Raised,
        surfaceContainerLow = Raised, surfaceContainerHigh = Raised, surfaceContainerHighest = Color(0xFF2A2A3A),
        error = Color(0xFFFF8A80), outline = Color(0xFF55556A),
    ),
    typography = Typography(
        headlineLarge = style(32, 40, 600), headlineMedium = style(24, 32, 600), headlineSmall = style(22, 28, 600),
        titleLarge = style(20, 26, 600), titleMedium = style(16, 22, 600), titleSmall = style(14, 20, 600),
        bodyLarge = style(16, 24, 400), bodyMedium = style(14, 20, 400), bodySmall = style(12, 16, 400),
        labelLarge = style(14, 20, 600), labelMedium = style(12, 16, 500), labelSmall = style(11, 16, 500),
    ),
    content = content,
)
