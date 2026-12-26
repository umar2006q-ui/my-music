package uz.mymusic.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import uz.mymusic.app.data.Look
import uz.mymusic.app.data.Options

/** Text on bright surfaces, the same in every theme. */
val Ink = Color(0xFF0A0A12)
val Lime = Color(0xFFC9DC5C)
val Amber = Color(0xFFF5BC4B)

/** A bright tone and the dark tone that reads on it. */
class Accent(val name: String, val soft: Color, val deep: Color)

val Accents = listOf(
    Accent("Binafsha", Color(0xFFCF9CF0), Color(0xFF3D1152)), Accent("Ko'k", Color(0xFF9CC7F5), Color(0xFF0F3460)),
    Accent("Yashil", Color(0xFF9BE0B5), Color(0xFF0D4527)), Accent("To'q sariq", Color(0xFFF7B78A), Color(0xFF5C2A0B)),
    Accent("Pushti", Color(0xFFF7A1C4), Color(0xFF611238)),
)

// Compose state, so everything drawn with the colours below follows the theme at once.
private var look by mutableStateOf(Look.DARK)
private var accent by mutableStateOf(Accents[0])
val IsLight get() = look == Look.LIGHT

private fun pick(dark: Color, light: Color, black: Color = dark) = when (look) { Look.DARK -> dark; Look.BLACK -> black; Look.LIGHT -> light }
val Base get() = pick(Ink, Color(0xFFF6F3FA), Color.Black)
val Raised get() = pick(Color(0xFF1B1B27), Color(0xFFE7E1EF), Color(0xFF141419))
val Lifted get() = pick(Color(0xFF2A2A3A), Color(0xFFD9D1E5), Color(0xFF212129))
val Bright get() = pick(Color.White, Color(0xFF17131F))
val Muted get() = pick(Color(0xFFA3A3B5), Color(0xFF5E586C))
/** Marks what is playing or switched on. */
val Glow get() = pick(Lime, Color(0xFF55650A))
val Soft get() = accent.soft
val Deep get() = accent.deep
val Lilac get() = if (IsLight) accent.deep else accent.soft
/** Reads on Lilac. */
val Plum get() = if (IsLight) Color.White else accent.deep

/** Fallback covers, chosen by the track's hash so a track always looks the same. */
private val CoverPairs = listOf(
    Color(0xFFB04BD8) to Color(0xFF3A1560), Color(0xFFE0567F) to Color(0xFF4A1238),
    Color(0xFF4F7BE8) to Color(0xFF141E5A), Color(0xFF33A58B) to Color(0xFF0B3440),
    Color(0xFFE08A3C) to Color(0xFF5A1D22), Color(0xFF8E9B2F) to Color(0xFF263212),
)

fun coverColors(sha256: String) = CoverPairs[(sha256.take(4).toIntOrNull(16) ?: 0) % CoverPairs.size]

fun coverBrush(sha256: String): Brush {
    val (from, to) = coverColors(sha256)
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
fun MyMusicTheme(options: Options = Options(), content: @Composable () -> Unit) {
    look = options.look
    accent = Accents.getOrElse(options.accent) { Accents[0] }
    Theme(content)
}

@Composable
private fun Theme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = (if (IsLight) lightColorScheme() else darkColorScheme()).copy(
        primary = Lilac, onPrimary = Plum, secondary = Lime, onSecondary = Ink, background = Base, onBackground = Bright,
        surface = Base, onSurface = Bright, onSurfaceVariant = Muted, surfaceContainer = Raised,
        surfaceContainerLow = Raised, surfaceContainerHigh = Raised, surfaceContainerHighest = Lifted,
        error = pick(Color(0xFFFF8A80), Color(0xFFB3261E)), outline = pick(Color(0xFF55556A), Color(0xFF8A8399)),
    ),
    typography = Typography(
        headlineLarge = style(32, 40, 600), headlineMedium = style(24, 32, 600), headlineSmall = style(22, 28, 600),
        titleLarge = style(20, 26, 600), titleMedium = style(16, 22, 600), titleSmall = style(14, 20, 600),
        bodyLarge = style(16, 24, 400), bodyMedium = style(14, 20, 400), bodySmall = style(12, 16, 400),
        labelLarge = style(14, 20, 600), labelMedium = style(12, 16, 500), labelSmall = style(11, 16, 500),
    ),
    content = content,
)
