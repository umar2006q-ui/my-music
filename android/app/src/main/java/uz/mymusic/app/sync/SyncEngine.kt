package uz.mymusic.app.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import uz.mymusic.app.data.AckDto
import uz.mymusic.app.data.Api
import uz.mymusic.app.data.DeviceSyncDto
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.HttpException
import uz.mymusic.app.data.Lyrics
import uz.mymusic.app.data.LyricsDto
import uz.mymusic.app.data.MusicDao
import uz.mymusic.app.data.Prefs
import uz.mymusic.app.data.SyncState
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.TrackState
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class Progress(val sha256: String, val title: String, val done: Long, val size: Long, val left: Int)

enum class Outcome { COMPLETE, LOW_STORAGE, RETRY, NOT_PAIRED, BUSY }

/** One synchronisation round: pull changes, download, verify, confirm. Safe to interrupt at any point. */
@Singleton
class SyncEngine @Inject constructor(
    private val dao: MusicDao, private val api: Api, private val prefs: Prefs, private val files: Files,
) {
    val progress = MutableStateFlow<Progress?>(null)
    val running = MutableStateFlow(false)
    private val mutex = Mutex()

    suspend fun sync(onDownload: suspend (Progress) -> Unit = {}): Outcome {
        if (prefs.server.first() == null) return Outcome.NOT_PAIRED
        if (!mutex.tryLock()) return Outcome.BUSY
        running.value = true
        try {
            pull()
            exchangeBackup()
            fetchLyrics()
            val outcome = download(onDownload)
            save { it.copy(lowStorage = outcome == Outcome.LOW_STORAGE, lastSyncAt = System.currentTimeMillis(), error = null) }
            confirm()
            fetchLyrics()
            return outcome
        } catch (e: HttpException) {
            val lostAccess = e.code == 401
            save { it.copy(error = if (lostAccess) "Qurilma uzilgan. Bot orqali qayta ulang." else e.message) }
            return if (lostAccess) Outcome.NOT_PAIRED else Outcome.RETRY
        } catch (e: IOException) {
            save { it.copy(error = "Serverga ulanib bo'lmadi") }
            return Outcome.RETRY
        } finally {
            progress.value = null
            running.value = false
            mutex.unlock()
        }
    }

    private suspend fun save(change: (SyncState) -> SyncState) = dao.saveSyncState(change(dao.syncState() ?: SyncState()))

    private suspend fun pull() {
        while (true) {
            val state = dao.syncState() ?: SyncState()
            var page = api.updates(state.cursor)
            val newEpoch = page.epoch != state.epoch
            if (newEpoch && state.cursor > 0) page = api.updates(0)
            dao.applyPage(state.copy(epoch = page.epoch, cursor = page.cursor), page.items.map { it.toMeta() }, newEpoch, prefs.options.first().manual)
            if (!page.hasMore) break
        }
        // Files on the phone are never touched here, only records that have none.
        dao.dropUnavailable()
        dao.doneNow().filterNot { files.track(it).exists() }.forEach { dao.setState(it.sha256, TrackState.PENDING) }
    }

    private suspend fun download(onDownload: suspend (Progress) -> Unit): Outcome {
        val minFree = prefs.options.first().minFreeMb * 1024L * 1024
        val queue = dao.pendingNow()
        var outcome = Outcome.COMPLETE
        queue.forEachIndexed { index, track ->
            val have = files.part(track).length()
            if (files.free() - (track.size - have).coerceAtLeast(0) < minFree) return Outcome.LOW_STORAGE
            val step = Progress(track.sha256, track.title, have, track.size, queue.size - index)
            onDownload(step)
            try {
                if (!fetch(track, step)) outcome = Outcome.RETRY
            } catch (e: HttpException) {
                // Only an answer about this very file counts against it; an overloaded server does not.
                if (e.code == 401 || e.code == 429 || e.code >= 500) throw e
                fail(track, e)
                return@forEachIndexed
            } catch (e: IOException) {
                // A full disk also surfaces as an IOException.
                if (files.free() < minFree) return Outcome.LOW_STORAGE
                throw e
            }
            confirm()
        }
        return outcome
    }

    /** Lyrics are kept next to the song, so they show without a connection. */
    private suspend fun fetchLyrics() {
        for (track in dao.lyricsWanted()) {
            val text = try {
                api.lyrics(track.serverId)
            } catch (e: HttpException) {
                if (e.code != 404) throw e
                LyricsDto("", "", "") // remembered, or it would be asked for on every round
            }
            dao.saveLyrics(Lyrics(track.sha256, track.lyricsVersion, text.text, text.source))
        }
    }

    /** Favourites and playlists exist only on the phone; the server keeps a copy for the next phone. */
    private suspend fun exchangeBackup() {
        try {
            if (!prefs.restored()) {
                try {
                    dao.restore(api.backup())
                } catch (e: HttpException) {
                    if (e.code != 404) throw e
                }
                prefs.setRestored()
            }
            val backup = dao.backup()
            if (backup.hashCode() == prefs.backupHash()) return
            api.saveBackup(backup)
            prefs.setBackupHash(backup.hashCode())
        } catch (e: HttpException) {
            if (e.code == 401) throw e
            android.util.Log.w("SyncEngine", "backup was not saved", e) // music must not wait for it
        }
    }

    /** False when the server has to fetch the file from Telegram first. */
    private suspend fun fetch(track: Track, step: Progress): Boolean = withContext(Dispatchers.IO) {
        val part = files.part(track)
        if (part.length() > track.size) part.delete()
        if (part.length() < track.size) {
            api.download(track, part.length()).use { response ->
                if (response.code == 503) return@withContext false
                if (!response.isSuccessful) throw HttpException(response.code)
                FileOutputStream(part, response.code == 206).use { out ->
                    val input = response.body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var done = part.length()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        progress.value = step.copy(done = done)
                    }
                    out.fd.sync()
                }
            }
        }
        if (part.length() != track.size || sha256(part) != track.sha256) {
            part.delete()
            fail(track, IOException("Fayl buzilib keldi"))
            return@withContext true
        }
        if (!part.renameTo(files.track(track))) throw IOException("Faylni saqlab bo'lmadi")
        files.extractCover(track)
        dao.setState(track.sha256, TrackState.DONE)
        true
    }

    private suspend fun fail(track: Track, error: IOException) {
        val attempts = track.attempts + 1
        dao.setState(
            track.sha256, if (attempts >= MAX_ATTEMPTS) TrackState.FAILED else TrackState.PENDING, attempts, error.message,
        )
    }

    /** Reports storage and every verified file the server does not know about yet. */
    private suspend fun confirm() {
        while (true) {
            val batch = dao.unacknowledged()
            if (batch.isEmpty()) break
            api.acknowledge(batch.map { AckDto(it.serverId, it.sha256) })
            dao.markAcknowledged(batch.map { it.sha256 })
        }
        val state = dao.syncState() ?: SyncState()
        api.reportDevice(DeviceSyncDto(state.cursor, files.free(), files.total(), state.lowStorage))
    }

    companion object {
        const val MAX_ATTEMPTS = 5

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
