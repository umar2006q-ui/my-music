package uz.mymusic.app.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.mymusic.app.data.Api
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.HttpException
import uz.mymusic.app.data.MetadataDto
import uz.mymusic.app.data.MusicDao
import uz.mymusic.app.data.Options
import uz.mymusic.app.data.Playlist
import uz.mymusic.app.data.Prefs
import uz.mymusic.app.data.SyncState
import uz.mymusic.app.data.Totals
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.TrackState
import uz.mymusic.app.data.cleanName
import uz.mymusic.app.data.dayMix
import uz.mymusic.app.player.Exporter
import uz.mymusic.app.player.PlayerController
import uz.mymusic.app.player.Tuner
import uz.mymusic.app.sync.Scheduler
import uz.mymusic.app.sync.SyncEngine
import uz.mymusic.app.update.Release
import uz.mymusic.app.update.Updater
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

const val DAY = 86_400_000L

@HiltViewModel
class AppViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dao: MusicDao, private val api: Api, private val prefs: Prefs, private val scheduler: Scheduler,
    private val updater: Updater, engine: SyncEngine, val player: PlayerController, val files: Files,
    val tuner: Tuner, private val exporter: Exporter,
) : ViewModel() {
    val library = dao.library().state(null) // null until loaded, so an empty library is not flashed at start
    val queue = dao.queue().state(emptyList())
    val available = dao.available().state(emptyList())
    val history = dao.history().state(emptyList())
    val artists = dao.artists().state(emptyList())
    val albums = dao.albums().state(emptyList())
    val playlists = dao.playlists().state(emptyList())
    val downloaded = dao.downloaded().state(Totals(0, 0))
    val pending = dao.pending().state(Totals(0, 0))
    val syncState = dao.syncStateFlow().state(SyncState())
    val server = prefs.server.state(null)
    val options = prefs.options.state(Options())
    val progress = engine.progress
    val syncing = engine.running
    val update = updater.state

    val message = MutableStateFlow<String?>(null)
    val pairing = MutableStateFlow(false)
    val cleaning = MutableStateFlow(false)
    val coverEpoch = MutableStateFlow(0)
    private var updateJob: Job? = null

    fun playlist(id: Long) = dao.playlist(id)
    fun lyrics(id: String) = dao.lyrics(id)
    fun topTracks(since: Long) = dao.topTracks(since)
    fun topArtists(since: Long) = dao.topArtists(since)
    fun listened(since: Long) = dao.listened(since)

    fun smart(kind: String): Flow<List<Track>> = when (kind) {
        "top" -> dao.topTracks(0).map { list -> list.map { it.track } }
        "forgotten" -> dao.forgotten(System.currentTimeMillis() - 30 * DAY)
        "month" -> dao.library().map { list -> list.filter { it.publishedAt >= monthStart() } }
        else -> flow { emit(dao.dayMix()) }
    }

    fun playSmart(kind: String) = task { smart(kind).first().let { if (it.isNotEmpty()) player.play(it) } }

    private fun monthStart() = LocalDate.now().withDayOfMonth(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** `link` is what the bot sends: https://server#CODE */
    fun pair(link: String) {
        val (url, code) = parsePairing(link) ?: run {
            message.value = "Ulanish kodi noto'g'ri. Botdagi kodni to'liq nusxalang."
            return
        }
        pairing.value = true
        task {
            try {
                prefs.setServer(api.register(url, code, "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(100).ifEmpty { "Android" }))
                scheduler.schedulePeriodic()
                scheduler.syncNow()
                message.value = "Telefon ulandi. Musiqalar yuklanmoqda."
            } catch (e: HttpException) {
                message.value = if (e.code == 403) "Kod eskirgan yoki ishlatilgan. Botdan yangisini oling." else e.message
            } catch (e: IOException) {
                message.value = "Serverga ulanib bo'lmadi"
            } finally {
                pairing.value = false
            }
        }
    }

    fun unpair() = task { prefs.setServer(null) }
    fun sync() = task { scheduler.syncNow() }
    fun retryFailed() = task { dao.retryFailed(); scheduler.syncNow() }

    fun setOptions(options: Options) = task {
        val old = prefs.options.first()
        prefs.setOptions(options)
        if (options.manual && !old.manual) dao.holdPending()
        if (!options.manual && old.manual) dao.releaseHeld()
        // The look and the sound have nothing to do with the server.
        if (options.manual != old.manual || options.wifiOnly != old.wifiOnly || options.minFreeMb != old.minFreeMb) {
            scheduler.schedulePeriodic()
            scheduler.syncNow()
        }
    }

    fun toggleFavorite(id: String) = task { dao.toggleFavorite(id) }
    fun deletePlaylist(id: Long) = task { dao.deletePlaylist(id) }
    fun removeFromPlaylist(id: Long, track: Track) = task { dao.removeFromPlaylist(id, track.sha256) }

    fun renamePlaylist(id: Long, name: String) = task { dao.renamePlaylist(id, name) }
    fun reorder(id: Long, tracks: List<String>) = task { dao.reorder(id, tracks) }

    fun addToPlaylist(id: Long, tracks: Collection<String>) = task {
        tracks.forEach { dao.addToPlaylist(id, it) }
        message.value = "Playlistga qo'shildi"
    }

    fun createPlaylist(name: String, tracks: Collection<String> = emptyList()) = task {
        val id = dao.createPlaylist(Playlist(name = name))
        tracks.forEach { dao.addToPlaylist(id, it) }
    }

    fun favorite(tracks: Collection<String>) = task {
        tracks.chunked(500).forEach { dao.setFavorites(it) }
        message.value = "Sevimlilarga qo'shildi"
    }

    /** Called only after the user has confirmed. The songs do not come back until they are chosen again. */
    fun deleteFromPhone(tracks: List<Track>) = task {
        player.forget(tracks.map { it.sha256 }.toSet())
        tracks.forEach { dao.setState(it.sha256, TrackState.REMOVED) }
        withContext(Dispatchers.IO) { tracks.forEach { files.track(it).delete() } }
        message.value = "${tracks.size} ta qo'shiq telefondan o'chirildi"
    }

    fun download(tracks: List<Track>) = task {
        tracks.forEach { dao.setState(it.sha256, TrackState.PENDING) }
        scheduler.syncNow()
    }

    fun setCover(track: Track, picture: Uri) = task {
        val saved = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(picture)?.use { files.saveCover(track.sha256, it.readBytes()) } == true
            } catch (e: IOException) {
                false
            }
        }
        if (saved) coverEpoch.value++
        message.value = if (saved) "Muqova almashtirildi" else "Bu rasmni ochib bo'lmadi"
    }

    fun share(track: Track) = task {
        try {
            exporter.share(track)
        } catch (e: IOException) {
            message.value = "Faylni ulashib bo'lmadi"
        }
    }

    fun ringtone(track: Track, start: Long) = task {
        if (Build.VERSION.SDK_INT < 29) return@task
        if (!exporter.mayChangeRingtone()) {
            message.value = "Ruxsat bering, keyin «Rington qilish»ni yana bosing"
            exporter.askToChangeRingtone()
            return@task
        }
        message.value = "Rington tayyorlanmoqda…"
        message.value = try {
            exporter.ringtone(track, start)
            "Tayyor: «${track.title}» endi rington"
        } catch (e: IOException) {
            "Rington qilib bo'lmadi"
        }
    }

    fun redoLyrics(track: Track) = task {
        message.value = try {
            api.redoLyrics(track.serverId)
            "Matn qayta yozilmoqda. Tayyor bo'lgach o'zi yangilanadi."
        } catch (e: HttpException) {
            if (e.code == 409) "Avval botda «📝 Subtitrlar» bo'limida kalit kiriting" else e.message
        } catch (e: IOException) {
            "Serverga ulanib bo'lmadi"
        }
    }

    /** Names live on the server, so that is where they are corrected. */
    fun cleanNames(tracks: List<Track>) = task {
        cleaning.value = true
        var done = 0
        try {
            for (track in tracks) {
                api.editMetadata(track.serverId, MetadataDto(cleanName(track.title), cleanName(track.artist), cleanName(track.album)))
                done++
            }
            message.value = "$done ta nom tozalandi"
        } catch (e: IOException) {
            message.value = "$done ta nom tozalandi, qolganiga server javob bermadi. Birozdan keyin qayta urining."
        } finally {
            cleaning.value = false
            scheduler.syncNow()
        }
    }

    /** From a long press on the app's icon. */
    fun shortcut(action: String?) = task {
        val library = dao.library().first()
        when (action) {
            "uz.mymusic.app.SHUFFLE" -> if (library.isNotEmpty()) player.play(library, library.indices.random(), shuffle = true)
            "uz.mymusic.app.FAVORITES" -> library.filter { it.favorite }.let {
                if (it.isEmpty()) message.value = "Sevimlilar bo'sh" else player.play(it)
            }
        }
    }

    fun editMetadata(track: Track, title: String, artist: String, album: String) = task {
        message.value = try {
            api.editMetadata(track.serverId, MetadataDto(title, artist, album))
            scheduler.syncNow()
            "Saqlandi"
        } catch (e: IOException) {
            "Saqlanmadi: tahrirlash uchun server bilan aloqa kerak"
        }
    }

    fun checkUpdate() = task { updater.check() }

    fun installUpdate(release: Release) {
        if (updateJob?.isActive != true) updateJob = task { updater.downloadAndInstall(release) }
    }

    private fun task(block: suspend () -> Unit) = viewModelScope.launch { block() }
    private fun <T> Flow<T>.state(initial: T) = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)
}

/** Only HTTPS servers, except on the local machine for development builds. */
fun parsePairing(link: String): Pair<String, String>? {
    val match = Regex("""(https://[\w.-]+(?::\d+)?|http://(?:localhost|127\.0\.0\.1|10\.0\.2\.2)(?::\d+)?)/?#([A-Za-z0-9]{6,32})""")
        .matchEntire(link.trim()) ?: return null
    return match.groupValues[1] to match.groupValues[2].uppercase()
}
