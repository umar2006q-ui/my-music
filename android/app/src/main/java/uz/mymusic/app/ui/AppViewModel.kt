package uz.mymusic.app.ui

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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
import uz.mymusic.app.player.PlayerController
import uz.mymusic.app.sync.Scheduler
import uz.mymusic.app.sync.SyncEngine
import uz.mymusic.app.update.Release
import uz.mymusic.app.update.Updater
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor(
    private val dao: MusicDao, private val api: Api, private val prefs: Prefs, private val scheduler: Scheduler,
    private val updater: Updater, engine: SyncEngine, val player: PlayerController, val files: Files,
) : ViewModel() {
    val library = dao.library().state(null) // null until loaded, so an empty library is not flashed at start
    val queue = dao.queue().state(emptyList())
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
    private var updateJob: Job? = null

    fun playlist(id: Long) = dao.playlist(id)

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
        prefs.setOptions(options)
        scheduler.schedulePeriodic()
        scheduler.syncNow()
    }

    fun toggleFavorite(id: String) = task { dao.toggleFavorite(id) }
    fun deletePlaylist(id: Long) = task { dao.deletePlaylist(id) }
    fun removeFromPlaylist(id: Long, track: Track) = task { dao.removeFromPlaylist(id, track.sha256) }

    fun addToPlaylist(id: Long, track: Track) = task {
        dao.addToPlaylist(id, track.sha256)
        message.value = "Playlistga qo'shildi"
    }

    fun createPlaylist(name: String, track: Track? = null) = task {
        val id = dao.createPlaylist(Playlist(name = name))
        track?.let { dao.addToPlaylist(id, it.sha256) }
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
