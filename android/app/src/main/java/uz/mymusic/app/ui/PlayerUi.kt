package uz.mymusic.app.ui

import android.animation.ValueAnimator
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOn
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.mymusic.app.data.Options
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.parseLrc
import uz.mymusic.app.player.EqNames
import uz.mymusic.app.player.Exporter
import uz.mymusic.app.player.Loop
import uz.mymusic.app.player.PlayerController
import uz.mymusic.app.player.PlayerState
import uz.mymusic.app.player.QueueItem
import uz.mymusic.app.player.Sleep
import java.io.File
import kotlin.math.roundToInt

@Composable
fun position(player: PlayerController, id: String?, playing: Boolean, every: Long = 500) =
    produceState(player.position, id, playing) {
        while (true) {
            value = player.position
            if (!playing) break
            delay(every)
        }
    }

@Composable
fun MiniPlayer(vm: AppViewModel, onOpen: () -> Unit) {
    val state by vm.player.state.collectAsStateWithLifecycle()
    val item = state.current ?: return
    val position by position(vm.player, item.sha256, state.isPlaying)
    Column(
        Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Lifted)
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

/** The cover's main colour, dark or light enough for the text above it. */
@Composable
private fun coverColor(file: File, id: String): Color {
    val epoch = LocalCoverEpoch.current
    val color by produceState(coverColors(id).first, id, epoch) { value = withContext(Dispatchers.IO) { dominant(file) } ?: coverColors(id).first }
    return animateColorAsState(lerp(color, Base, if (IsLight) 0.55f else 0.4f), label = "background").value
}

/** The average of the picture, where strong colours count more than grey ones. */
private fun dominant(file: File): Color? {
    val small = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 16 }) ?: return null
    val pixels = IntArray(small.width * small.height)
    small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
    var red = 0f; var green = 0f; var blue = 0f; var total = 0f
    for (pixel in pixels) {
        val color = Color(pixel)
        val weight = 0.05f + maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)
        red += color.red * weight; green += color.green * weight; blue += color.blue * weight; total += weight
    }
    return Color(red / total, green / total, blue / total)
}

/** The cover as a record: it turns while the song plays, and a swipe changes the song. */
@Composable
private fun Disc(vm: AppViewModel, item: QueueItem, playing: Boolean, size: Dp) {
    var angle by remember(item.sha256) { mutableFloatStateOf(0f) }
    val shift = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(item.sha256, playing) {
        // By hand, not with animateTo: with animations switched off on the phone that would end at once and spin forever.
        if (!playing || !ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        var last = withFrameMillis { it }
        while (true) withFrameMillis { now -> angle = (angle + (now - last) * 0.015f) % 360f; last = now }
    }
    Box(
        Modifier.offset { IntOffset(shift.value.roundToInt(), 0) }.pointerInput(Unit) {
            val far = 72.dp.toPx()
            detectHorizontalDragGestures(
                onDragEnd = {
                    if (shift.value < -far) vm.player.next() else if (shift.value > far) vm.player.previous()
                    scope.launch { shift.animateTo(0f) }
                },
                onDragCancel = { scope.launch { shift.animateTo(0f) } },
            ) { change, amount -> change.consume(); scope.launch { shift.snapTo(shift.value + amount) } }
        }.size(size),
        Alignment.Center,
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(Color(0xFF0E0E14)))
        Cover(vm.files.cover(item.sha256), item.sha256, size * 0.92f, Modifier.graphicsLayer { rotationZ = angle }, corner = size)
        Box(Modifier.size(size * 0.13f).clip(CircleShape).background(Color(0xFF0E0E14)), Alignment.Center) {
            Box(Modifier.size(size * 0.035f).clip(CircleShape).background(Color(0xFFB9B9C6)))
        }
    }
}

@Composable
fun NowPlaying(vm: AppViewModel, onClose: () -> Unit) {
    val state by vm.player.state.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val sleep by vm.tuner.sleep.collectAsStateWithLifecycle()
    val loop by vm.tuner.loop.collectAsStateWithLifecycle()
    val options by vm.options.collectAsStateWithLifecycle()
    val item = state.current ?: return
    val favorite = library.orEmpty().firstOrNull { it.sha256 == item.sha256 }?.favorite == true
    var sheet by remember { mutableStateOf("") }
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    val player = vm.player
    val top = coverColor(vm.files.cover(item.sha256), item.sha256)
    Column(
        Modifier.fillMaxSize().background(Base).background(Brush.verticalGradient(0f to top, 0.6f to Base))
            .clickable(enabled = false) {}.safeDrawingPadding().padding(horizontal = 24.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClose) { Icon(Icons.Rounded.KeyboardArrowDown, "Yopish") }
            Text("Hozir ijroda", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
            IconButton({ vm.toggleFavorite(item.sha256) }) {
                Icon(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (favorite) "Sevimlilardan olish" else "Sevimlilarga qo'shish", tint = if (favorite) Glow else Bright)
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            if (showLyrics) LyricsView(vm, item.sha256, state.isPlaying) else Disc(vm, item, state.isPlaying, minOf(maxWidth, maxHeight) * 0.9f)
        }
        Text(item.title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.artist, Modifier.padding(top = 4.dp, bottom = 16.dp), color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        SeekBar(player, item.sha256, state.isPlaying, state.duration)
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButton(player::toggleShuffle) { Icon(Icons.Rounded.Shuffle, if (state.shuffle) "Aralash: yoqilgan" else "Aralash: o'chirilgan", tint = if (state.shuffle) Glow else Bright) }
            RoundButton(Icons.Rounded.SkipPrevious, "Oldingisi", player::previous, size = 56.dp)
            PlayButton(player, state.isPlaying, 76)
            RoundButton(Icons.Rounded.SkipNext, "Keyingisi", player::next, size = 56.dp)
            IconButton(player::cycleRepeat) {
                Icon(
                    if (state.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    when (state.repeat) { Player.REPEAT_MODE_ONE -> "Takror: bitta"; Player.REPEAT_MODE_ALL -> "Takror: hammasi"; else -> "Takror: o'chirilgan" },
                    tint = if (state.repeat == Player.REPEAT_MODE_OFF) Bright else Glow,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Extra("Matn", Icons.Rounded.Lyrics, showLyrics) { showLyrics = !showLyrics }
            Extra("Taymer", Icons.Rounded.Bedtime, sleep != null) { sheet = "sleep" }
            Extra("Ovoz", Icons.Rounded.Tune, state.speed != 1f || options.eq != 0 || options.fade || options.level) { sheet = "sound" }
            val loopName = when { loop == null -> "A-B"; loop?.to == null -> "A…"; else -> "A-B ✓" }
            Extra(loopName, Icons.Rounded.RepeatOn, loop != null) {
                val now = player.position
                val from = loop?.from
                vm.tuner.loop.value = when {
                    from == null -> Loop(now)
                    loop?.to == null && now > from + 1000 -> Loop(from, now)
                    else -> null
                }
            }
            Extra("${state.index + 1} / ${state.queue.size}", Icons.AutoMirrored.Rounded.QueueMusic, false) { sheet = "queue" }
        }
    }
    when (sheet) {
        "queue" -> QueueSheet(player, state) { sheet = "" }
        "sleep" -> SleepSheet(vm, sleep) { sheet = "" }
        "sound" -> SoundSheet(vm, state.speed, options) { sheet = "" }
    }
}

@Composable
private fun Extra(text: String, icon: ImageVector, on: Boolean, onClick: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick).widthIn(min = 56.dp).padding(6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Icon(icon, null, tint = if (on) Glow else Bright)
    Text(text, style = MaterialTheme.typography.labelSmall, color = if (on) Glow else Muted, maxLines = 1)
}

@Composable
private fun LyricsView(vm: AppViewModel, id: String, playing: Boolean) {
    val lyrics by remember(id) { vm.lyrics(id) }.collectAsStateWithLifecycle(null)
    val lines = remember(lyrics) { parseLrc(lyrics?.text.orEmpty()) }
    if (lines.isEmpty()) return Empty(
        "Matn hali yo'q", if (lyrics != null) "Bu qo'shiqda so'z topilmadi." else "Server matnni topsa yoki yozib bo'lsa, shu yerda o'zi paydo bo'ladi.",
    )
    val list = rememberLazyListState()
    val position by position(vm.player, id, playing, every = 200)
    val active = lines.indexOfLast { it.at <= position + 200 }
    LaunchedEffect(active) { if (active >= 0) list.animateScrollToItem(active, -list.layoutInfo.viewportSize.height / 3) }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(vertical = 24.dp)) {
        itemsIndexed(lines) { i, line ->
            Text(
                line.text.ifEmpty { "♪" },
                Modifier.fillMaxWidth().clickable(onClickLabel = "Shu joydan ijro etish") { vm.player.seekTo(line.at) }.padding(vertical = 9.dp),
                style = MaterialTheme.typography.titleLarge, color = if (i == active) Bright else Bright.copy(alpha = 0.45f),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepSheet(vm: AppViewModel, sleep: Sleep?, onDismiss: () -> Unit) = ModalBottomSheet(onDismiss) {
    fun set(value: Sleep?) { vm.tuner.sleep.value = value; onDismiss() }
    Text("Uyqu taymeri", Modifier.padding(Edge), style = MaterialTheme.typography.titleLarge)
    val left = sleep?.at?.let { ((it - SystemClock.elapsedRealtime()) / 60_000 + 1).coerceAtLeast(1) }
    if (sleep != null) Text(
        if (left != null) "Musiqa taxminan $left daqiqadan keyin to'xtaydi" else "Shu qo'shiq tugagach to'xtaydi",
        Modifier.padding(Edge).padding(vertical = 8.dp), color = Glow, style = MaterialTheme.typography.bodyMedium,
    )
    for (minutes in listOf(15, 30, 60)) MenuItem("$minutes daqiqa") { set(Sleep(SystemClock.elapsedRealtime() + minutes * 60_000L)) }
    MenuItem("Shu qo'shiq tugaguncha") { set(Sleep(null)) }
    if (sleep != null) MenuItem("Taymerni o'chirish") { set(null) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoundSheet(vm: AppViewModel, speed: Float, options: Options, onDismiss: () -> Unit) = ModalBottomSheet(onDismiss) {
    val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    Text("Ijro tezligi", Modifier.padding(Edge), style = MaterialTheme.typography.titleMedium)
    Chips(speeds.map { if (it % 1 == 0f) "${it.toInt()}x" else "${it}x" }, speeds.indexOf(speed)) { vm.player.setSpeed(speeds[it]) }
    Text("Ekvalayzer", Modifier.padding(Edge).padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
    Chips(EqNames, options.eq) { vm.setOptions(options.copy(eq = it)) }
    Toggle("Ovozni tenglashtirish", "Past va baland qo'shiqlar bir xil eshitiladi", options.level) { vm.setOptions(options.copy(level = it)) }
    Toggle("Silliq o'tish", "Qo'shiq oxiri pasayib, keyingisi asta ko'tariladi", options.fade) { vm.setOptions(options.copy(fade = it)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(player: PlayerController, state: PlayerState, onDismiss: () -> Unit) = ModalBottomSheet(onDismiss) {
    Text("Navbat", Modifier.padding(Edge), style = MaterialTheme.typography.titleLarge)
    LazyColumn(state = rememberLazyListState(state.index)) {
        itemsIndexed(state.queue) { i, entry ->
            Row(
                Modifier.fillMaxWidth().clickable { player.jumpTo(i) }.padding(start = 20.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (i == state.index) Glow else Bright, style = MaterialTheme.typography.titleSmall)
                    Text(entry.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                IconButton({ player.move(i, i - 1) }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "${entry.title}: yuqoriga") }
                IconButton({ player.move(i, i + 1) }, enabled = i < state.queue.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, "${entry.title}: pastga") }
                IconButton({ player.remove(i) }) { Icon(Icons.Rounded.Close, "${entry.title}: navbatdan olish") }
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
    val colors = SliderDefaults.colors(thumbColor = Lilac, activeTrackColor = Lilac, inactiveTrackColor = Bright.copy(alpha = 0.18f))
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
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picture ->
        picture?.let { vm.setCover(track, it) }
        onDismiss()
    }
    ModalBottomSheet(onDismiss) {
        LazyColumn {
            item {
                Text(track.title, Modifier.padding(Edge), style = MaterialTheme.typography.titleLarge, maxLines = 2)
                val act: (() -> Unit) -> () -> Unit = { action -> { action(); onDismiss() } }
                MenuItem(if (track.favorite) "Sevimlilardan olish" else "Sevimlilarga qo'shish", act { vm.toggleFavorite(track.sha256) })
                MenuItem("Keyingi qilib qo'yish", act { vm.player.playNext(track) })
                MenuItem("Navbat oxiriga qo'shish", act { vm.player.enqueue(listOf(track)) })
                if (track.serverId > 0 && !track.removedOnServer) MenuItem("Ma'lumotini tahrirlash") { dialog = "edit" }
                MenuItem("Yangi playlistga qo'shish") { dialog = "playlist" }
                MenuItem("Muqovani almashtirish") { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                MenuItem("Faylni ulashish", act { vm.share(track) })
                if (Build.VERSION.SDK_INT >= 29) MenuItem("Rington qilish") { dialog = "ringtone" }
                if (track.serverId > 0 && !track.removedOnServer) MenuItem("Matnini qayta yozdirish", act { vm.redoLyrics(track) })
                MenuItem("Telefondan o'chirish") { dialog = "delete" }
            }
            itemsIndexed(playlists) { _, p -> MenuItem("Playlistga: ${p.name}") { vm.addToPlaylist(p.id, listOf(track.sha256)); onDismiss() } }
        }
    }
    when (dialog) {
        "playlist" -> InputDialog("Yangi playlist", listOf("Nomi" to ""), { dialog = "" }) { vm.createPlaylist(it[0], listOf(track.sha256)); onDismiss() }
        "edit" -> InputDialog("Tahrirlash", listOf("Nomi" to track.title, "Ijrochi" to track.artist, "Albom" to track.album), { dialog = "" }) {
            vm.editMetadata(track, it[0], it[1], it[2])
            onDismiss()
        }
        "ringtone" -> RingtoneDialog(vm, track, onDismiss)
        "delete" -> ConfirmDelete(listOf(track), { dialog = "" }) { vm.deleteFromPhone(listOf(track)); onDismiss() }
    }
}

@Composable
private fun RingtoneDialog(vm: AppViewModel, track: Track, onDismiss: () -> Unit) {
    var start by remember { mutableFloatStateOf(0f) }
    val last = (track.duration.toFloat() * 1000 - Exporter.RINGTONE_MS).coerceAtLeast(0f)
    AlertDialog(
        onDismiss, title = { Text("Rington qilish") },
        text = {
            Column {
                Text("Qo'shiqning 30 soniyasi olinadi: ${clock(start.toLong())} dan ${clock(start.toLong() + Exporter.RINGTONE_MS)} gacha")
                if (last > 0) Slider(start, { start = it }, Modifier.semantics { contentDescription = "Boshlanish joyi" }, valueRange = 0f..last)
                TextButton({ vm.player.play(listOf(track)); vm.player.seekTo(start.toLong()) }) { Text("Shu joydan eshitib ko'rish") }
            }
        },
        confirmButton = { TextButton({ vm.ringtone(track, start.toLong()); onDismiss() }) { Text("Rington qilish") } },
        dismissButton = { TextButton(onDismiss) { Text("Bekor qilish") } },
    )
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
