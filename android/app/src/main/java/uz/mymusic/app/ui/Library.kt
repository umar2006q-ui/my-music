package uz.mymusic.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uz.mymusic.app.data.Listened
import uz.mymusic.app.data.Options
import uz.mymusic.app.data.Sort
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.cleanName
import uz.mymusic.app.data.duplicates

/** Playlists that fill themselves. */
enum class Smart(val key: String, val title: String, val hint: String, val icon: ImageVector) {
    MIX("mix", "Kun aralashmasi", "Har kuni yangi tanlov", Icons.Rounded.Today),
    TOP("top", "Eng ko'p tinglangan", "Ko'p qaytgan qo'shiqlaringiz", Icons.AutoMirrored.Rounded.TrendingUp),
    FORGOTTEN("forgotten", "Ko'pdan beri eshitilmagan", "Bir oydan beri chalinmagan", Icons.Rounded.History),
    MONTH("month", "Shu oyda qo'shilgan", "Kanalga shu oyda chiqqan", Icons.Rounded.CalendarMonth),
}

private val SortNames = listOf("Yangi", "Nomi", "Ijrochi", "Davomiyligi")

@Composable
fun SortRow(options: Options, onChange: (Options) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(horizontal = 8.dp)) {
        TextButton({ open = true }) { Text("Saralash: ${SortNames[options.sort.ordinal]} ${if (options.reversed) "↑" else "↓"}") }
        DropdownMenu(open, { open = false }) {
            Sort.entries.forEach { sort ->
                val same = sort == options.sort
                DropdownMenuItem({ Text(SortNames[sort.ordinal] + if (same) "  (teskarisi)" else "") }, {
                    open = false
                    onChange(options.copy(sort = sort, reversed = same && !options.reversed))
                })
            }
        }
    }
}

/** The first song of every letter. Only a list sorted by words has them. */
fun letters(songs: List<Track>, sort: Sort): List<Pair<String, Int>> {
    if (sort != Sort.TITLE && sort != Sort.ARTIST) return emptyList()
    return songs.mapIndexed { i, track ->
        val first = (if (sort == Sort.TITLE) track.title else track.artist).firstOrNull()
        (if (first?.isLetter() == true) first.uppercase() else "#") to i
    }.distinctBy { it.first }.sortedBy { it.second }
}

/** For fingers only: a screen reader gets the same place through the list itself. */
@Composable
fun LetterStrip(letters: List<Pair<String, Int>>, list: LazyListState, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val step = letters.size / 24 + 1
    Column(
        modifier.fillMaxHeight().width(28.dp).padding(vertical = 8.dp).clearAndSetSemantics {}.pointerInput(letters) {
            awaitEachGesture {
                var change = awaitFirstDown()
                while (change.pressed) {
                    val at = (change.position.y / size.height * letters.size).toInt().coerceIn(letters.indices)
                    scope.launch { list.scrollToItem(letters[at].second) }
                    change.consume()
                    change = awaitPointerEvent().changes.first()
                }
            }
        },
        Arrangement.SpaceBetween, Alignment.CenterHorizontally,
    ) {
        letters.forEachIndexed { i, (letter, _) -> if (i % step == 0) Text(letter, style = MaterialTheme.typography.labelSmall, color = Muted) }
    }
}

@Composable
fun ConfirmDelete(tracks: List<Track>, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val gone = tracks.count { it.removedOnServer || it.serverId == 0L }
    AlertDialog(
        onDismiss, title = { Text("Telefondan o'chirilsinmi?") },
        text = {
            Text(
                (if (tracks.size == 1) "«${tracks[0].title}»" else "${tracks.size} ta qo'shiq") + " telefondan o'chadi va o'zi qayta yuklanmaydi. " +
                    if (gone > 0) "Diqqat: $gone tasi kanalda ham yo'q, uni qaytarib bo'lmaydi." else "Keyin «Yuklashlar» bo'limidan qayta yuklab olsa bo'ladi.",
            )
        },
        confirmButton = { TextButton(onDelete) { Text("O'chirish", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onDismiss) { Text("Bekor qilish") } },
    )
}

@Composable
fun SelectionBar(vm: AppViewModel, selected: Set<String>, onDone: () -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val tracks = library.orEmpty().filter { it.sha256 in selected }
    var dialog by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    BackHandler(onBack = onDone)
    Row(
        Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Lifted).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onDone) { Icon(Icons.Rounded.Close, "Tanlashni bekor qilish") }
        Text("${selected.size} ta tanlandi", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton({ vm.player.enqueue(tracks); vm.message.value = "Navbatga qo'shildi"; onDone() }) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Navbatga qo'shish") }
        Box {
            IconButton({ menu = true }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Playlistga qo'shish") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Yangi playlist") }, { menu = false; dialog = "playlist" })
                playlists.forEach { p -> DropdownMenuItem({ Text(p.name) }, { menu = false; vm.addToPlaylist(p.id, tracks.map { it.sha256 }); onDone() }) }
            }
        }
        IconButton({ vm.favorite(selected); onDone() }) { Icon(Icons.Rounded.Favorite, "Sevimlilarga qo'shish") }
        IconButton({ dialog = "delete" }) { Icon(Icons.Rounded.Delete, "Telefondan o'chirish") }
    }
    when (dialog) {
        "playlist" -> InputDialog("Yangi playlist", listOf("Nomi" to ""), { dialog = "" }) { vm.createPlaylist(it[0], tracks.map { t -> t.sha256 }); onDone() }
        "delete" -> ConfirmDelete(tracks, { dialog = "" }) { vm.deleteFromPhone(tracks); onDone() }
    }
}

@Composable
private fun Title(text: String, back: () -> Unit) = Column {
    IconButton(back, Modifier.padding(8.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Orqaga") }
    Text(text, Modifier.padding(Edge).padding(bottom = 8.dp), style = MaterialTheme.typography.headlineLarge)
}

@Composable
fun StatsScreen(shell: Shell, back: () -> Unit) {
    val vm = shell.vm
    var period by rememberSaveable { mutableIntStateOf(0) }
    val since = remember(period) { if (period == 2) 0 else System.currentTimeMillis() - (if (period == 0) 7 else 30) * DAY }
    val total by remember(since) { vm.listened(since) }.collectAsStateWithLifecycle(Listened(0, 0.0))
    val artists by remember(since) { vm.topArtists(since) }.collectAsStateWithLifecycle(emptyList())
    val songs by remember(since) { vm.topTracks(since) }.collectAsStateWithLifecycle(emptyList())
    val current = currentId(shell)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
        item {
            Title("Statistika", back)
            Chips(listOf("Hafta", "Oy", "Hammasi"), period) { period = it }
            Column(Modifier.padding(20.dp).clip(RoundedCornerShape(26.dp)).background(Raised).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                val minutes = (total.seconds / 60).toInt()
                Stat("Tinglangan", "${total.count} marta")
                Stat("Taxminiy vaqt", if (minutes < 60) "$minutes daqiqa" else "${minutes / 60} soat ${minutes % 60} daqiqa")
            }
        }
        if (songs.isEmpty()) item { Empty("Hozircha ma'lumot yo'q", "Musiqa tinglang, natija shu yerda chiqadi.") }
        if (artists.isNotEmpty()) item { Heading("Sevimli ijrochilar") }
        items(artists, key = { "artist-" + it.name }) {
            ListRow({ Cover(vm.files.cover(it.cover), it.cover, 56.dp) }, it.name, "${it.count} marta") { shell.open("list/artist/${android.net.Uri.encode(it.name)}") }
        }
        if (songs.isNotEmpty()) item { Heading("Ko'p tinglanganlar") }
        val top = songs.take(20)
        itemsIndexed(top, key = { _, it -> it.track.sha256 }) { i, song ->
            val track = song.track
            ListRow({ Cover(vm.files.cover(track.sha256), track.sha256, 56.dp) }, track.title, "${track.artist.ifEmpty { "Noma'lum ijrochi" }}  •  ${song.plays} marta") {
                if (track.sha256 != current) vm.player.play(top.map { it.track }, i)
            }
        }
    }
}

@Composable
fun DuplicatesScreen(shell: Shell, back: () -> Unit) {
    val vm = shell.vm
    val library by vm.library.collectAsStateWithLifecycle()
    val groups = remember(library) { duplicates(library.orEmpty()) }
    var deleting by remember { mutableStateOf<Track?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
        item {
            Title("O'xshash nusxalar", back)
            Text("Nomi va davomiyligi bir xil qo'shiqlar. Keraksizini o'zingiz tanlab o'chirasiz.", Modifier.padding(Edge), color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        if (groups.isEmpty() && library != null) item { Empty("Nusxa topilmadi", "Kutubxonangizda takrorlangan qo'shiq yo'q.") }
        groups.forEach { group ->
            item(key = "group-" + group[0].sha256) { Heading(cleanName(group[0].title)) }
            items(group, key = { it.sha256 }) { track ->
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text("${clock((track.duration * 1000).toLong())}  •  ${track.format.uppercase()}  •  ${size(track.size)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton({ deleting = track }) { Icon(Icons.Rounded.Delete, "${track.title}: telefondan o'chirish", tint = Muted) }
                }
            }
        }
    }
    deleting?.let { track -> ConfirmDelete(listOf(track), { deleting = null }) { vm.deleteFromPhone(listOf(track)); deleting = null } }
}

@Composable
fun NamesScreen(shell: Shell, back: () -> Unit) {
    val vm = shell.vm
    val library by vm.library.collectAsStateWithLifecycle()
    val cleaning by vm.cleaning.collectAsStateWithLifecycle()
    val dirty = remember(library) {
        library.orEmpty().filter { it.serverId > 0 && !it.removedOnServer && (cleanName(it.title) != it.title || cleanName(it.artist) != it.artist) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
        item {
            Title("Nomlarni tozalash", back)
            Text("Kanal nomi, havola va «(Official Video)» kabi ortiqcha yozuvlar olib tashlanadi. Fayllarga tegilmaydi.", Modifier.padding(Edge), color = Muted, style = MaterialTheme.typography.bodyMedium)
            if (dirty.isNotEmpty()) Button({ vm.cleanNames(dirty) }, Modifier.padding(20.dp).fillMaxWidth(), enabled = !cleaning) {
                Text(if (cleaning) "Tozalanmoqda…" else "${dirty.size} tasini tozalash")
            }
        }
        if (dirty.isEmpty() && library != null) item { Empty("Hammasi toza", "Ortiqcha yozuvli nom topilmadi.") }
        items(dirty, key = { it.sha256 }) { track ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(listOf(track.artist, track.title).filter { it.isNotEmpty() }.joinToString(" - "), color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(listOf(cleanName(track.artist), cleanName(track.title)).filter { it.isNotEmpty() }.joinToString(" - "), style = MaterialTheme.typography.titleSmall)
            }
        }
        item { Spacer(Modifier.padding(8.dp)) }
    }
}
