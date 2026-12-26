package uz.mymusic.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import uz.mymusic.app.data.Track
import uz.mymusic.app.player.PlayerController

@Composable
private fun position(player: PlayerController, id: String?, playing: Boolean) =
    produceState(player.position, id, playing) {
        while (true) {
            value = player.position
            if (!playing) break
            delay(500)
        }
    }

@Composable
fun MiniPlayer(vm: AppViewModel, onOpen: () -> Unit) {
    val state by vm.player.state.collectAsStateWithLifecycle()
    val item = state.current ?: return
    val position by position(vm.player, item.sha256, state.isPlaying)
    Column(
        Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFF2A2A3A))
            .clickable(onClickLabel = "Pleyerni ochish", onClick = onOpen),
    ) {
        Row(Modifier.padding(10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Cover(vm.files.cover(item.sha256), item.sha256, 44.dp, corner = 12.dp)
            Column(Modifier.weight(1f)) {
                Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(item.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            PlayButton(vm.player, state.isPlaying, 48)
        }
        LinearProgressIndicator(
            { if (state.duration > 0) position.toFloat() / state.duration else 0f }, Modifier.fillMaxWidth(),
            color = Lilac, trackColor = Color.Transparent, drawStopIndicator = {},
        )
    }
}

@Composable
private fun PlayButton(player: PlayerController, playing: Boolean, size: Int) = RoundButton(
    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pauza" else "Ijro etish",
    player::toggle, size = size.dp, background = Lilac, tint = Plum,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlaying(vm: AppViewModel, onClose: () -> Unit) {
    val state by vm.player.state.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val item = state.current ?: return
    val favorite = library.orEmpty().firstOrNull { it.sha256 == item.sha256 }?.favorite == true
    var showQueue by remember { mutableStateOf(false) }
    val player = vm.player
    Column(
        Modifier.fillMaxSize().background(Ink).background(Brush.verticalGradient(0f to Color(0xFF6C4B80), 0.55f to Ink))
            .clickable(enabled = false) {}.safeDrawingPadding().padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.Rounded.KeyboardArrowDown, "Yopish") }
            Text("Hozir ijroda", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
            IconButton({ vm.toggleFavorite(item.sha256) }) {
                Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (favorite) "Sevimlilardan olish" else "Sevimlilarga qo'shish", tint = if (favorite) Lime else Color.White)
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            Cover(vm.files.cover(item.sha256), item.sha256, minOf(maxWidth, maxHeight) * 0.86f, Modifier.clip(CircleShape))
        }
        Text(item.title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.artist, Modifier.padding(top = 4.dp, bottom = 20.dp), color = Color(0xFFC4C4D2), maxLines = 1, overflow = TextOverflow.Ellipsis)
        SeekBar(player, item.sha256, state.isPlaying, state.duration)
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButton(player::toggleShuffle) { Icon(Icons.Rounded.Shuffle, if (state.shuffle) "Aralash: yoqilgan" else "Aralash: o'chirilgan", tint = if (state.shuffle) Lime else Color.White) }
            RoundButton(Icons.Rounded.SkipPrevious, "Oldingisi", player::previous, size = 56.dp)
            PlayButton(player, state.isPlaying, 76)
            RoundButton(Icons.Rounded.SkipNext, "Keyingisi", player::next, size = 56.dp)
            IconButton(player::cycleRepeat) {
                Icon(
                    if (state.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    when (state.repeat) { Player.REPEAT_MODE_ONE -> "Takror: bitta"; Player.REPEAT_MODE_ALL -> "Takror: hammasi"; else -> "Takror: o'chirilgan" },
                    tint = if (state.repeat == Player.REPEAT_MODE_OFF) Color.White else Lime,
                )
            }
        }
        TextButton({ showQueue = true }) {
            Icon(Icons.AutoMirrored.Rounded.QueueMusic, null)
            Text("Navbat: ${state.index + 1} / ${state.queue.size}", Modifier.padding(start = 8.dp))
        }
    }
    if (showQueue) ModalBottomSheet({ showQueue = false }) {
        Text("Navbat", Modifier.padding(Edge), style = MaterialTheme.typography.titleLarge)
        LazyColumn(state = rememberLazyListState(state.index)) {
            itemsIndexed(state.queue) { i, entry ->
                Row(
                    Modifier.fillMaxWidth().clickable { player.jumpTo(i) }.padding(start = 20.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (i == state.index) Lime else Color.White, style = MaterialTheme.typography.titleSmall)
                        Text(entry.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton({ player.move(i, i - 1) }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "${entry.title}: yuqoriga") }
                    IconButton({ player.move(i, i + 1) }, enabled = i < state.queue.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, "${entry.title}: pastga") }
                    IconButton({ player.remove(i) }) { Icon(Icons.Rounded.Close, "${entry.title}: navbatdan olish") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(player: PlayerController, id: String, playing: Boolean, duration: Long) {
    val position by position(player, id, playing)
    var dragged by remember(id) { mutableFloatStateOf(-1f) }
    // The position is only polled while playing, so remember where a paused track was moved to.
    var moved by remember(id, playing) { mutableLongStateOf(-1) }
    val end = duration.coerceAtLeast(1).toFloat()
    val shown = (if (dragged >= 0) dragged else if (moved >= 0 && !playing) moved.toFloat() else position.toFloat()).coerceIn(0f, end)
    val colors = SliderDefaults.colors(thumbColor = Lilac, activeTrackColor = Lilac, inactiveTrackColor = Color(0xFF3A3A4A))
    Slider(
        shown, { dragged = it }, Modifier.semantics { contentDescription = "Qo'shiq joyi" }, valueRange = 0f..end, colors = colors,
        onValueChangeFinished = { moved = dragged.toLong(); player.seekTo(moved); dragged = -1f },
    )
    Row(Modifier.fillMaxWidth()) {
        Text(clock(shown.toLong()), style = MaterialTheme.typography.labelMedium, color = Muted)
        Spacer(Modifier.weight(1f))
        Text(clock(duration), style = MaterialTheme.typography.labelMedium, color = Muted)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenu(vm: AppViewModel, track: Track, onDismiss: () -> Unit) {
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf("") }
    ModalBottomSheet(onDismiss) {
        LazyColumn {
            item {
                Text(track.title, Modifier.padding(Edge), style = MaterialTheme.typography.titleLarge, maxLines = 2)
                val act: (() -> Unit) -> () -> Unit = { action -> { action(); onDismiss() } }
                MenuItem(if (track.favorite) "Sevimlilardan olish" else "Sevimlilarga qo'shish", act { vm.toggleFavorite(track.sha256) })
                MenuItem("Keyingi qilib qo'yish", act { vm.player.playNext(track) })
                MenuItem("Navbat oxiriga qo'shish", act { vm.player.enqueue(track) })
                if (track.serverId > 0 && !track.removedOnServer) MenuItem("Ma'lumotini tahrirlash") { dialog = "edit" }
                MenuItem("Yangi playlistga qo'shish") { dialog = "playlist" }
            }
            itemsIndexed(playlists) { _, p -> MenuItem("Playlistga: ${p.name}") { vm.addToPlaylist(p.id, track); onDismiss() } }
        }
    }
    when (dialog) {
        "playlist" -> InputDialog("Yangi playlist", listOf("Nomi" to ""), { dialog = "" }) { vm.createPlaylist(it[0], track); onDismiss() }
        "edit" -> InputDialog("Tahrirlash", listOf("Nomi" to track.title, "Ijrochi" to track.artist, "Albom" to track.album), { dialog = "" }) {
            vm.editMetadata(track, it[0], it[1], it[2])
            onDismiss()
        }
    }
}

@Composable
private fun MenuItem(text: String, onClick: () -> Unit) = Text(
    text, Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 20.dp, vertical = 13.dp),
    style = MaterialTheme.typography.bodyLarge,
)

/** The first field is required. */
@Composable
fun InputDialog(title: String, fields: List<Pair<String, String>>, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    var values by remember { mutableStateOf(fields.map { it.second }) }
    AlertDialog(
        onDismiss, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                fields.forEachIndexed { i, (label, _) ->
                    OutlinedTextField(values[i], { new -> values = values.toMutableList().also { it[i] = new.take(500) } }, label = { Text(label) }, singleLine = true)
                }
            }
        },
        confirmButton = { TextButton({ onSave(values.map { it.trim() }) }, enabled = values[0].isNotBlank()) { Text("Saqlash") } },
        dismissButton = { TextButton(onDismiss) { Text("Bekor qilish") } },
    )
}
