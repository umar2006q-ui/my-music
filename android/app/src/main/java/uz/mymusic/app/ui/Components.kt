package uz.mymusic.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import uz.mymusic.app.data.Track
import java.io.File
import java.util.Locale

val Edge = PaddingValues(horizontal = 20.dp)

fun size(bytes: Long): String {
    var n = bytes.toDouble()
    for (unit in listOf("B", "KB", "MB")) {
        if (n < 1024) return String.format(Locale.ROOT, if (unit == "MB") "%.1f %s" else "%.0f %s", n, unit)
        n /= 1024
    }
    return String.format(Locale.ROOT, "%.1f GB", n)
}

fun clock(ms: Long): String = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

val LocalCoverEpoch = compositionLocalOf { 0 }

@Composable
fun Cover(file: File, id: String, size: Dp, modifier: Modifier = Modifier, corner: Dp = 14.dp) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(coverBrush(id)), contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.MusicNote, null, Modifier.size(size * 0.42f), Color.White.copy(alpha = 0.55f))
        // A picture the user has just replaced keeps its file name, so the memory cache needs another key.
        val epoch = LocalCoverEpoch.current
        val context = LocalContext.current
        val picture = remember(file, epoch) { ImageRequest.Builder(context).data(file).memoryCacheKey("${file.path}#$epoch").build() }
        AsyncImage(picture, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun TrackRow(
    track: Track, cover: File, playing: Boolean, onClick: () -> Unit, onMenu: () -> Unit, selected: Boolean? = null, onSelect: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().background(if (selected == true) Lilac.copy(alpha = 0.2f) else Color.Transparent)
            .combinedClickable(
                onLongClickLabel = "Tanlash", onLongClick = onSelect, onClickLabel = if (selected == null) "Ijro etish" else "Tanlash",
                onClick = if (selected == null) onClick else onSelect,
            )
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Cover(cover, track.sha256, 56.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Text(
                track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (playing) Glow else Bright,
            )
            Text(
                listOf(track.artist.ifEmpty { "Noma'lum ijrochi" }, clock((track.duration * 1000).toLong())).joinToString("  •  "),
                style = MaterialTheme.typography.bodyMedium, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected != null) IconButton(onSelect) {
            Icon(
                if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                "${track.title}: ${if (selected) "tanlangan" else "tanlanmagan"}", tint = if (selected) Lilac else Muted,
            )
        } else IconButton(onMenu) { Icon(Icons.Rounded.MoreVert, "${track.title}: amallar", tint = Muted) }
    }
}

@Composable
fun Chips(items: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(Edge).padding(vertical = 8.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        items.forEachIndexed { i, text ->
            val on = i == selected
            Box(
                Modifier.clip(CircleShape).background(if (on) Lime else Raised)
                    .selectable(on, role = Role.Tab) { onSelect(i) }
                    .heightIn(min = 48.dp).padding(horizontal = 20.dp),
                Alignment.Center,
            ) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) Ink else Bright) }
        }
    }
}

@Composable
fun RoundButton(
    icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 48.dp,
    background: Color = Raised, tint: Color = Bright,
) = Box(
    modifier.size(size).clip(CircleShape).background(background).clickable(onClickLabel = label, role = Role.Button, onClick = onClick),
    Alignment.Center,
) { Icon(icon, label, Modifier.size(size * 0.46f), tint) }

@Composable
fun Toggle(text: String, hint: String?, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 20.dp, vertical = 12.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
    }
    Switch(on, null)
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(Edge).padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmall)

@Composable
fun Empty(title: String, hint: String) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 56.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
) {
    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text(hint, style = MaterialTheme.typography.bodyMedium, color = Muted, textAlign = TextAlign.Center)
}
