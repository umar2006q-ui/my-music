package uz.mymusic.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import uz.mymusic.app.BuildConfig
import uz.mymusic.app.data.Group
import uz.mymusic.app.data.Look
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.TrackState
import uz.mymusic.app.data.sorted
import uz.mymusic.app.update.UpdateState
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** What every screen needs besides its own data. `bottom` leaves room for the player and navigation bars. */
class Shell(
    val vm: AppViewModel, val bottom: PaddingValues, val menu: (Track) -> Unit, val open: (String) -> Unit,
    val selected: Set<String>, val select: (Set<String>) -> Unit,
)

fun LazyListScope.tracks(shell: Shell, tracks: List<Track>, current: String?) =
    itemsIndexed(tracks, key = { _, t -> t.sha256 }) { i, track ->
        TrackRow(
            track, shell.vm.files.cover(track.sha256), track.sha256 == current,
            { shell.vm.player.play(tracks, i) }, { shell.menu(track) },
            if (shell.selected.isEmpty()) null else track.sha256 in shell.selected,
        ) { shell.select(if (track.sha256 in shell.selected) shell.selected - track.sha256 else shell.selected + track.sha256) }
    }

@Composable
fun currentId(shell: Shell) = shell.vm.player.state.collectAsStateWithLifecycle().value.current?.sha256

@Composable
fun HomeScreen(shell: Shell) {
    val vm = shell.vm
    val library by vm.library.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val server by vm.server.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val current = currentId(shell)
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val all = library.orEmpty()
    val favorites = remember(all) { all.filter { it.favorite } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
        item {
            Row(Modifier.fillMaxWidth().padding(Edge).padding(top = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Text(greeting(), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                RoundButton(Icons.Rounded.Search, "Qidirish", { shell.open("search") })
            }
        }
        (update as? UpdateState.Available)?.let { state ->
            item { Banner("Yangi versiya: ${state.release.version}", "Yangilash", { vm.installUpdate(state.release) }) }
        }
        (update as? UpdateState.Downloading)?.let { item { UpdateProgress(it) } }
        if (library != null && server == null) {
            item { Banner("Telefon serverga ulanmagan", "Ulash", { shell.open("settings") }) }
        }
        item { Chips(listOf("Hammasi", "Sevimlilar", "Yaqinda tinglangan"), filter) { filter = it } }
        if (all.isEmpty()) {
            if (library != null) item { Empty("Hozircha musiqa yo'q", "Kanaldagi musiqalar yuklab olingach, shu yerda internetsiz ham ochiladi.") }
            return@LazyColumn
        }
        if (filter == 0) item {
            LazyRow(contentPadding = Edge, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                item { Feature("Yangi qo'shilganlar", "Kanalga oxirgi chiqqan ${minOf(all.size, 50)} ta qo'shiq", Soft, Icons.Rounded.AutoAwesome) { vm.player.play(all.take(50)) } }
                item { Feature("Kun aralashmasi", "Didingizga qarab, har kuni yangi", Amber, Icons.Rounded.Today) { vm.playSmart("mix") } }
                item { Feature("Aralash", "Butun kutubxona tasodifiy tartibda", Lime, Icons.Rounded.Shuffle) { vm.player.play(all, all.indices.random(), shuffle = true) } }
                if (favorites.isNotEmpty()) {
                    item { Feature("Sevimlilar", "${favorites.size} ta qo'shiq", Color(0xFFF59CA9), Icons.Rounded.Favorite) { vm.player.play(favorites) } }
                }
            }
        }
        val shown = when (filter) { 0 -> all.take(50); 1 -> favorites; else -> history }
        if (shown.isEmpty()) {
            item { Empty(if (filter == 1) "Sevimlilar bo'sh" else "Hali hech narsa tinglanmagan", if (filter == 1) "Qo'shiq yonidagi uch nuqtani bosib, sevimlilarga qo'shing." else "Tinglagan qo'shiqlaringiz shu yerda turadi.") }
        } else {
            item { Heading(listOf("Yangi musiqalar", "Sevimlilar", "Yaqinda tinglangan")[filter]) }
            tracks(shell, shown, current)
        }
    }
}

private fun greeting() = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
    in 5..10 -> "Xayrli tong"
    in 11..17 -> "Xayrli kun"
    else -> "Xayrli kech"
}

@Composable
private fun Feature(title: String, text: String, color: Color, icon: ImageVector, onPlay: () -> Unit) {
    Box(Modifier.width(300.dp).height(172.dp).clip(RoundedCornerShape(26.dp)).background(color)) {
        Icon(icon, null, Modifier.align(Alignment.BottomEnd).size(150.dp).offset(24.dp, 24.dp), Ink.copy(alpha = 0.14f))
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Ink)
            Text(text, Modifier.width(190.dp).padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = Ink.copy(alpha = 0.8f))
            Spacer(Modifier.weight(1f))
            RoundButton(Icons.Rounded.PlayArrow, "$title: ijro etish", onPlay, size = 56.dp, background = Deep, tint = Color.White)
        }
    }
}

@Composable
fun Banner(text: String, action: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).clip(RoundedCornerShape(18.dp)).background(Raised)
        .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
    TextButton(onClick) { Text(action, color = Glow) }
}

@Composable
private fun UpdateProgress(state: UpdateState.Downloading) = Column(Modifier.fillMaxWidth().padding(Edge).padding(vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
    Text("${state.release.version} yuklanmoqda, ${(state.fraction * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator({ state.fraction }, Modifier.fillMaxWidth())
}

@Composable
fun LibraryScreen(shell: Shell, newPlaylist: () -> Unit) {
    val vm = shell.vm
    val library by vm.library.collectAsStateWithLifecycle()
    val artists by vm.artists.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val options by vm.options.collectAsStateWithLifecycle()
    val current = currentId(shell)
    val songs = remember(library, options.sort, options.reversed) { library.orEmpty().sorted(options.sort, options.reversed) }
    val list = rememberLazyListState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column {
        Row(Modifier.fillMaxWidth().padding(Edge).padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Kutubxona", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            RoundButton(Icons.Rounded.BarChart, "Statistika", { shell.open("stats") })
        }
        Chips(listOf("Qo'shiqlar", "Ijrochilar", "Albomlar", "Playlistlar"), tab) { tab = it }
        if (tab == 0) SortRow(options) { vm.setOptions(it) }
        val letters = remember(songs, options.sort) { letters(songs, options.sort) }
        val strip = tab == 0 && letters.size > 3 && songs.size > 20
        Box { LazyColumn(Modifier.fillMaxSize().padding(end = if (strip) 24.dp else 0.dp), if (tab == 0) list else rememberLazyListState(), contentPadding = shell.bottom) {
            when (tab) {
                0 -> tracks(shell, songs, current)
                1 -> groups(shell, artists, "artist", CircleShape)
                2 -> groups(shell, albums, "album", RoundedCornerShape(14.dp))
                else -> {
                    item {
                        ListRow({ RoundButton(Icons.Rounded.Add, "Yangi playlist", newPlaylist, size = 56.dp) }, "Yangi playlist", null, newPlaylist)
                    }
                    items(Smart.entries, key = { it.key }) {
                        ListRow({ PlaylistIcon(it.icon) }, it.title, it.hint) { shell.open("list/smart/${it.key}") }
                    }
                    items(playlists, key = { it.id }) {
                        ListRow({ PlaylistIcon(Icons.AutoMirrored.Rounded.PlaylistPlay) }, it.name, "${it.count} ta qo'shiq") { shell.open("list/playlist/${it.id}") }
                    }
                }
            }
            val empty = when (tab) { 0 -> library?.isEmpty() == true; 1 -> artists.isEmpty(); 2 -> albums.isEmpty(); else -> false }
            if (empty) item { Empty("Bu yer hozircha bo'sh", "Musiqa yuklab olingach paydo bo'ladi.") }
        }
            if (strip) LetterStrip(letters, list, Modifier.align(Alignment.CenterEnd).padding(shell.bottom))
        }
    }
}

@Composable
private fun PlaylistIcon(icon: ImageVector) = Box(Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Lilac), Alignment.Center) {
    Icon(icon, null, tint = Plum)
}

private fun LazyListScope.groups(shell: Shell, groups: List<Group>, kind: String, shape: RoundedCornerShape) =
    items(groups, key = { it.name }) {
        ListRow(
            { Cover(shell.vm.files.cover(it.cover), it.cover, 56.dp, Modifier.clip(shape)) }, it.name, "${it.count} ta qo'shiq",
        ) { shell.open("list/$kind/${android.net.Uri.encode(it.name)}") }
    }

@Composable
fun ListRow(leading: @Composable () -> Unit, title: String, subtitle: String?, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    leading()
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
    }
}

/** One artist, album or playlist. */
@Composable
fun TrackListScreen(shell: Shell, kind: String, key: String, back: () -> Unit) {
    val vm = shell.vm
    val library by vm.library.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val inPlaylist by remember(key) { vm.playlist(key.toLongOrNull() ?: 0) }.collectAsStateWithLifecycle(emptyList())
    val smart by remember(kind, key) { if (kind == "smart") vm.smart(key) else flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val shown = when (kind) {
        "artist" -> library.orEmpty().filter { it.artist == key }
        "album" -> library.orEmpty().filter { it.album == key }
        "smart" -> smart
        else -> inPlaylist
    }
    val title = when (kind) {
        "playlist" -> playlists.firstOrNull { it.id.toString() == key }?.name.orEmpty()
        "smart" -> Smart.entries.firstOrNull { it.key == key }?.title.orEmpty()
        else -> key
    }
    val current = currentId(shell)
    var removing by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    if (renaming) InputDialog("Playlist nomi", listOf("Nomi" to title), { renaming = false }) { vm.renamePlaylist(key.toLong(), it[0]); renaming = false }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
        item {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Orqaga") }
                Spacer(Modifier.weight(1f))
                if (kind == "playlist") {
                    TextButton({ removing = !removing }) { Text(if (removing) "Tayyor" else "Tahrirlash") }
                    IconButton({ renaming = true }) { Icon(Icons.Rounded.Edit, "Nomini o'zgartirish", tint = Muted) }
                    IconButton({ vm.deletePlaylist(key.toLong()); back() }) { Icon(Icons.Rounded.Delete, "Playlistni o'chirish", tint = Muted) }
                }
            }
            Text(title, Modifier.padding(Edge), style = MaterialTheme.typography.headlineLarge)
            Text("${shown.size} ta qo'shiq", Modifier.padding(Edge).padding(top = 4.dp), color = Muted, style = MaterialTheme.typography.bodyMedium)
            if (shown.isNotEmpty()) Row(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                RoundButton(Icons.Rounded.PlayArrow, "Ijro etish", { vm.player.play(shown) }, size = 56.dp, background = Lilac, tint = Plum)
                RoundButton(Icons.Rounded.Shuffle, "Aralash ijro", { vm.player.play(shown, shown.indices.random(), shuffle = true) }, size = 56.dp)
            }
        }
        if (removing) itemsIndexed(shown, key = { _, t -> t.sha256 }) { i, track ->
            fun move(to: Int) = vm.reorder(key.toLong(), shown.map { it.sha256 }.toMutableList().apply { add(to, removeAt(i)) })
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(track.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton({ move(i - 1) }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "${track.title}: yuqoriga") }
                IconButton({ move(i + 1) }, enabled = i < shown.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, "${track.title}: pastga") }
                IconButton({ vm.removeFromPlaylist(key.toLong(), track) }) { Icon(Icons.Rounded.Close, "${track.title}: playlistdan olib tashlash") }
            }
        } else tracks(shell, shown, current)
        if (shown.isEmpty()) item { Empty("Bo'sh", if (kind == "smart") "Musiqa tinglagan sari o'zi to'lib boradi." else "Qo'shiq yonidagi uch nuqta orqali playlistga qo'shing.") }
    }
}

@Composable
fun SearchScreen(shell: Shell) {
    val library by shell.vm.library.collectAsStateWithLifecycle()
    val current = currentId(shell)
    var query by rememberSaveable { mutableStateOf("") }
    val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
    val found = remember(library, words) {
        if (words.isEmpty()) emptyList() else library.orEmpty().filter { t -> words.all { it in t.searchText } }
    }
    Column {
        Text("Qidiruv", Modifier.padding(Edge).padding(top = 16.dp), style = MaterialTheme.typography.headlineLarge)
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(20.dp), singleLine = true, shape = CircleShape,
            placeholder = { Text("Qo'shiq, ijrochi yoki albom") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Tozalash") } },
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
            tracks(shell, found, current)
            if (found.isEmpty() && words.isNotEmpty()) item { Empty("Topilmadi", "Boshqa so'z bilan urinib ko'ring.") }
        }
    }
}

@Composable
fun DownloadsScreen(shell: Shell) {
    val vm = shell.vm
    val queue by vm.queue.collectAsStateWithLifecycle()
    val available by vm.available.collectAsStateWithLifecycle()
    val done by vm.downloaded.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val state by vm.syncState.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
        item {
            Row(Modifier.fillMaxWidth().padding(Edge).padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Yuklashlar", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                if (syncing) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                else RoundButton(Icons.Rounded.Refresh, "Hozir sinxronlash", vm::sync)
            }
            val error = state?.error
            Text(
                when {
                    syncing -> "Sinxronlanmoqda…"
                    error != null -> error
                    (state?.lastSyncAt ?: 0) == 0L -> "Hali sinxronlanmagan"
                    else -> "Oxirgi marta: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state!!.lastSyncAt))}"
                },
                Modifier.padding(Edge).padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (error != null && !syncing) MaterialTheme.colorScheme.error else Muted,
            )
            if (state?.lowStorage == true) Text(
                "Telefonda joy kam, yuklash to'xtatildi. Joy ochilsa, o'zi davom etadi. Mavjud musiqalar o'chirilmaydi.",
                Modifier.padding(20.dp).clip(RoundedCornerShape(18.dp)).background(Amber).padding(16.dp),
                color = Ink, style = MaterialTheme.typography.titleSmall,
            )
            Column(Modifier.padding(20.dp).clip(RoundedCornerShape(26.dp)).background(Raised).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                Stat("Yuklab olingan", "${done.count} ta, ${size(done.bytes)}")
                Stat("Kutmoqda", "${pending.count} ta, ${size(pending.bytes)}")
                Stat("Butun kutubxona", "${done.count + pending.count} ta, ${size(done.bytes + pending.bytes)}")
                Stat("Telefonda bo'sh joy", remember(done) { size(vm.files.free()) })
            }
        }
        if (queue.any { it.state == TrackState.FAILED }) item {
            Banner("Ba'zi fayllar yuklanmadi", "Qayta urinish", vm::retryFailed)
        }
        if (queue.isNotEmpty()) item { Heading("Navbat") }
        items(queue, key = { it.sha256 }) { track ->
            val active = progress?.takeIf { it.sha256 == track.sha256 }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), Arrangement.spacedBy(5.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(
                    when {
                        active != null -> "${size(active.done)} / ${size(active.size)}"
                        track.state == TrackState.FAILED -> track.error ?: "Xato"
                        else -> size(track.size)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (track.state == TrackState.FAILED) MaterialTheme.colorScheme.error else Muted,
                )
                if (active != null) LinearProgressIndicator({ active.done.toFloat() / active.size.coerceAtLeast(1) }, Modifier.fillMaxWidth())
            }
        }
        if (available.isNotEmpty()) {
            item {
                Heading("Telefonda yo'q qo'shiqlar")
                Text("Keraklisini tanlab yuklab oling.", Modifier.padding(Edge), color = Muted, style = MaterialTheme.typography.bodyMedium)
                TextButton({ vm.download(available) }, Modifier.padding(horizontal = 8.dp)) { Text("Hammasini yuklash (${size(available.sumOf { it.size })})") }
            }
            items(available, key = { it.sha256 }) { track ->
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text("${track.artist.ifEmpty { "Noma'lum ijrochi" }}  •  ${size(track.size)}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    IconButton({ vm.download(listOf(track)) }) { Icon(Icons.Rounded.Download, "${track.title}: yuklash", tint = Lilac) }
                }
            }
        }
        if (queue.isEmpty() && available.isEmpty()) item { Empty("Navbat bo'sh", "Kanalga yangi musiqa chiqsa, o'zi yuklab olinadi.") }
    }
}

@Composable
fun Stat(label: String, value: String) = Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
    Text(label, color = Muted, style = MaterialTheme.typography.bodyMedium)
    Text(value, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun Tool(text: String, onClick: () -> Unit) = Text(
    text, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyLarge,
)

@Composable
fun SettingsScreen(shell: Shell) {
    val vm = shell.vm
    val server by vm.server.collectAsStateWithLifecycle()
    val options by vm.options.collectAsStateWithLifecycle()
    val pairing by vm.pairing.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    var link by rememberSaveable { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = shell.bottom) {
        item {
            Text("Sozlamalar", Modifier.padding(Edge).padding(top = 16.dp), style = MaterialTheme.typography.headlineLarge)
            Heading("Server")
            val connected = server
            if (connected != null) {
                Text(connected.url.removePrefix("https://"), Modifier.padding(Edge), style = MaterialTheme.typography.bodyLarge)
                TextButton(vm::unpair, Modifier.padding(horizontal = 8.dp)) { Text("Serverdan uzish") }
            } else Column(Modifier.padding(Edge), Arrangement.spacedBy(12.dp)) {
                Text("Botda «API va qurilmalar» → «Telefonni ulash» tugmasini bosing va kodni shu yerga qo'ying.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text("Ulanish kodi") }, placeholder = { Text("https://…#KOD") }, singleLine = true, shape = RoundedCornerShape(18.dp))
                Button({ vm.pair(link) }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = link.isNotBlank() && !pairing) {
                    Text(if (pairing) "Ulanmoqda…" else "Telefonni ulash")
                }
            }

            Heading("Yuklab olish")
            Toggle("Faqat Wi-Fi orqali", null, options.wifiOnly) { vm.setOptions(options.copy(wifiOnly = it)) }
            Toggle("Faqat tanlaganlarim yuklansin", "Yangi qo'shiqlar «Yuklashlar» bo'limida kutib turadi", options.manual) { vm.setOptions(options.copy(manual = it)) }
            Text("Telefonda doim bo'sh qoladigan joy", Modifier.padding(Edge).padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge)
            val limits = listOf(512, 1024, 2048, 5120)
            Chips(limits.map { if (it < 1024) "$it MB" else "${it / 1024} GB" }, limits.indexOf(options.minFreeMb)) { vm.setOptions(options.copy(minFreeMb = limits[it])) }

            Heading("Ko'rinish")
            Chips(listOf("Tungi", "To'liq qora", "Yorug'"), options.look.ordinal) { vm.setOptions(options.copy(look = Look.entries[it])) }
            Row(Modifier.padding(Edge).padding(top = 8.dp), Arrangement.spacedBy(12.dp)) {
                Accents.forEachIndexed { i, accent ->
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(accent.soft)
                            .selectable(i == options.accent, role = Role.RadioButton) { vm.setOptions(options.copy(accent = i)) },
                        Alignment.Center,
                    ) { Icon(Icons.Rounded.Check, accent.name, tint = if (i == options.accent) accent.deep else Color.Transparent) }
                }
            }

            Heading("Kutubxonani tartibga solish")
            Tool("O'xshash nusxalarni topish") { shell.open("duplicates") }
            Tool("Nomlarni tozalash") { shell.open("names") }
            Tool("Statistika") { shell.open("stats") }

            Heading("Ilova versiyasi")
            Text("MY MUSIC ${BuildConfig.VERSION_NAME}", Modifier.padding(Edge), style = MaterialTheme.typography.bodyLarge)
            when (val state = update) {
                is UpdateState.Available -> Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                    Text("${state.release.version} chiqdi (${size(state.release.apk!!.size)})", style = MaterialTheme.typography.titleMedium)
                    state.release.body?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodyMedium) }
                    Button({ vm.installUpdate(state.release) }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Yuklab olish va o'rnatish") }
                }
                is UpdateState.Downloading -> UpdateProgress(state)
                else -> {
                    val text = when (state) {
                        UpdateState.UpToDate -> "Sizda eng yangi versiya."
                        is UpdateState.Failed -> state.message
                        else -> null
                    }
                    text?.let { Text(it, Modifier.padding(Edge).padding(top = 4.dp), color = Muted, style = MaterialTheme.typography.bodyMedium) }
                    TextButton(vm::checkUpdate, Modifier.padding(horizontal = 8.dp), enabled = state != UpdateState.Checking) {
                        Text(if (state == UpdateState.Checking) "Tekshirilmoqda…" else "Yangilanishni tekshirish")
                    }
                }
            }
        }
    }
}
