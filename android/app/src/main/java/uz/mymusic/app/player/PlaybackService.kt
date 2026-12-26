package uz.mymusic.app.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import uz.mymusic.app.MainActivity
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.History
import uz.mymusic.app.data.MusicDao
import uz.mymusic.app.data.Options
import uz.mymusic.app.data.Prefs
import uz.mymusic.app.data.SavedQueue
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.TrackState
import uz.mymusic.app.data.dayMix
import java.io.File
import javax.inject.Inject

/** A media id is the file's name in private storage, so the service can open it without a lookup. */
val MediaItem.sha256 get() = mediaId.substringBefore('.')

fun Track.toMediaItem(files: Files): MediaItem {
    val cover = files.cover(sha256)
    return MediaItem.Builder().setMediaId(fileName).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist.ifEmpty { "Noma'lum ijrochi" }).setAlbumTitle(album)
            .setIsPlayable(true).setIsBrowsable(false)
            .setArtworkUri(if (cover.exists()) Uri.fromFile(cover) else null).build(),
    ).build()
}

@OptIn(UnstableApi::class)
private class Renderers(context: Context, private val leveler: Leveler) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
        DefaultAudioSink.Builder(context).setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioProcessors(arrayOf(leveler)).build()
}

@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {
    @Inject lateinit var dao: MusicDao
    @Inject lateinit var files: Files
    @Inject lateinit var prefs: Prefs
    @Inject lateinit var tuner: Tuner

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal var session: MediaLibrarySession? = null
        private set
    private val leveler = Leveler()
    private val current = MutableStateFlow<String?>(null)
    private var options = Options()
    private var equalizer: Equalizer? = null
    private var ticking: Job? = null
    // What a car last showed: choosing one song there plays the whole list.
    private var browsed = emptyList<MediaItem>()

    override fun onCreate() {
        super.onCreate()
        // Raw AAC and some MP3 files have no seek table; estimate positions from the bit rate.
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        val player = ExoPlayer.Builder(this, Renderers(this, leveler), DefaultMediaSourceFactory(this, extractors))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(Recorder(player))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaLibrarySession.Builder(this, player, Callback()).setSessionActivity(open).build()
        scope.launch {
            val saved = restore()
            if (saved != null && player.mediaItemCount == 0) {
                player.setMediaItems(saved.mediaItems.map(::resolve), saved.startIndex, saved.startPositionMs)
                player.prepare()
            }
        }
        scope.launch {
            prefs.options.collect {
                options = it
                leveler.enabled = it.level
                equalize(player.audioSessionId)
            }
        }
        scope.launch { tuner.sleep.collect { player.pauseAtEndOfMediaItems = it != null && it.at == null } }
        scope.launch {
            current.flatMapLatest { id -> if (id == null) flowOf(false) else dao.isFavorite(id) }.distinctUntilChanged()
                .collect { session?.setMediaButtonPreferences(listOf(heart(it == true))) }
        }
    }

    private fun heart(on: Boolean) = CommandButton.Builder(if (on) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
        .setDisplayName(if (on) "Sevimlilardan olish" else "Sevimlilarga qo'shish").setSessionCommand(FAVORITE).build()

    private fun equalize(audioSession: Int) {
        equalizer?.release()
        equalizer = null
        if (options.eq == 0 || audioSession == C.AUDIO_SESSION_ID_UNSET) return
        try {
            equalizer = Equalizer(0, audioSession).apply {
                val (low, high) = bandLevelRange
                for (band in 0 until numberOfBands) {
                    val hz = getCenterFreq(band.toShort()) / 1000
                    setBandLevel(band.toShort(), eqGain(options.eq, hz).coerceIn(low.toInt(), high.toInt()).toShort())
                }
                enabled = true
            }
        } catch (e: RuntimeException) {
            Log.w("PlaybackService", "this phone has no equalizer", e)
        }
    }

    /** Runs only while something plays. */
    private suspend fun tick(player: ExoPlayer) {
        while (true) {
            val position = player.currentPosition
            tuner.loop.value?.let { if (it.to != null && position >= it.to) player.seekTo(it.from) }
            val sleepIn = tuner.sleep.value?.at?.minus(SystemClock.elapsedRealtime())
            if (sleepIn != null && sleepIn <= 0) {
                tuner.sleep.value = null
                player.pause()
                player.volume = 1f
                return
            }
            val volume = volumeAt(position, player.duration, options.fade, sleepIn)
            if (volume != player.volume) player.volume = volume
            delay(if (options.fade || sleepIn != null || tuner.loop.value != null) 100 else 500)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        equalizer?.release()
        session?.run { player.release(); release() }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    /** Controllers send ids only; anything that is not one of our file names is refused. */
    private fun resolve(item: MediaItem): MediaItem {
        require(FILE_NAME.matches(item.mediaId)) { "unknown media id" }
        return item.buildUpon().setUri(Uri.fromFile(File(files.music, item.mediaId))).build()
    }

    private suspend fun restore(): MediaSession.MediaItemsWithStartPosition? {
        val saved = prefs.queue() ?: return null
        val tracks = saved.items.chunked(500).flatMap { dao.tracks(it) }
            .filter { it.state == TrackState.DONE }.associateBy { it.sha256 }
        val items = saved.items.mapNotNull { tracks[it]?.toMediaItem(files) }
        if (items.isEmpty()) return null
        if (items.size == saved.items.size) return MediaSession.MediaItemsWithStartPosition(items, saved.index, saved.position)
        // Some songs were deleted meanwhile: the rest of the queue stays.
        return MediaSession.MediaItemsWithStartPosition(items, saved.items.take(saved.index).count { it in tracks }.coerceAtMost(items.lastIndex), 0)
    }

    private fun <T> future(block: suspend () -> T): ListenableFuture<T> = SettableFuture.create<T>().also { result ->
        scope.launch {
            try {
                result.set(block())
            } catch (e: CancellationException) {
                result.cancel(false)
                throw e
            } catch (e: Exception) {
                result.setException(e)
            }
        }
    }

    private fun folder(id: String, title: String, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).setMediaType(type).build()).build()

    /** The tree a car shows; null for an unknown folder. */
    private suspend fun children(parent: String): List<MediaItem>? {
        val songs = when {
            parent == "root" -> return listOf(
                folder("new", "Yangi"), folder("favorites", "Sevimlilar"), folder("mix", "Kun aralashmasi"),
                folder("playlists", "Playlistlar", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                folder("artists", "Ijrochilar", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
            )
            parent == "playlists" -> return dao.playlists().first().map { folder("playlist/${it.id}", it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST) }
            parent == "artists" -> return dao.artists().first().map { folder("artist/${it.name}", it.name, MediaMetadata.MEDIA_TYPE_ARTIST) }
            parent == "new" -> dao.library().first()
            parent == "favorites" -> dao.library().first().filter { it.favorite }
            parent == "mix" -> dao.dayMix()
            parent.startsWith("playlist/") -> dao.playlist(parent.substringAfter('/').toLongOrNull() ?: 0).first()
            parent.startsWith("artist/") -> dao.library().first().filter { it.artist == parent.substringAfter('/') }
            else -> return null
        }
        return songs.map { it.toMediaItem(files) }
    }

    private suspend fun search(query: String): List<MediaItem> {
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        return dao.library().first().filter { track -> words.all { it in track.searchText } }.map { it.toMediaItem(files) }
    }

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            if (controller.isTrusted) result.setAvailableSessionCommands(
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(FAVORITE).build(),
            )
            return result.build()
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> = future {
            if (customCommand != FAVORITE) return@future SessionResult(SessionError.ERROR_NOT_SUPPORTED)
            current.value?.let { dao.toggleFavorite(it) }
            SessionResult(SessionResult.RESULT_SUCCESS)
        }

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?) =
            Futures.immediateFuture(LibraryResult.ofItem(folder("root", "MY MUSIC"), params))

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String) = future {
            dao.tracks(listOf(mediaId.substringBefore('.'))).firstOrNull { it.fileName == mediaId && it.state == TrackState.DONE }
                ?.let { LibraryResult.ofItem(it.toMediaItem(files), null) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?,
        ) = future {
            val items = children(parentId) ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            if (items.firstOrNull()?.mediaMetadata?.isPlayable == true) browsed = items
            LibraryResult.ofItemList(items.page(page, pageSize), params)
        }

        override fun onSearch(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
        ) = future {
            session.notifySearchResultChanged(browser, query, search(query).size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?,
        ) = future {
            browsed = search(query)
            LibraryResult.ofItemList(browsed.page(page, pageSize), params)
        }

        private fun List<MediaItem>.page(page: Int, size: Int) = drop((page.toLong() * size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).take(size)

        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val asked = mediaItems.singleOrNull()
            if (asked != null && controller.packageName != packageName) {
                val index = browsed.indexOfFirst { it.mediaId == asked.mediaId }
                if (index >= 0) return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(browsed.map(::resolve), index, 0))
                val query = asked.requestMetadata.searchQuery // "play … on MY MUSIC"
                if (asked.mediaId.isEmpty() && query != null) return future {
                    MediaSession.MediaItemsWithStartPosition(search(query).map(::resolve), 0, 0)
                }
            }
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = try {
            Futures.immediateFuture(mediaItems.map(::resolve))
        } catch (e: IllegalArgumentException) {
            Futures.immediateFailedFuture(e)
        }

        /** A headset or the system asks to continue after the app was closed or the phone rebooted. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = future {
            val saved = restore() ?: throw UnsupportedOperationException("nothing to resume")
            MediaSession.MediaItemsWithStartPosition(saved.mediaItems.map(::resolve), saved.startIndex, saved.startPositionMs)
        }
    }

    private inner class Recorder(private val player: ExoPlayer) : Player.Listener {
        private var counted: MediaItem? = null

        override fun onEvents(player: Player, events: Player.Events) {
            val item = player.currentMediaItem
            current.value = item?.sha256
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                ticking?.cancel()
                ticking = if (player.isPlaying) scope.launch { tick(this@Recorder.player) } else null
            }
            if (player.isPlaying && item != null && item !== counted) {
                counted = item
                scope.launch { dao.addHistory(History(sha256 = item.sha256, playedAt = System.currentTimeMillis())) }
            }
            if (events.containsAny(
                    Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                )
            ) saveQueue()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            leveler.newTrack()
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) tuner.loop.value = null
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) = equalize(audioSessionId)

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) tuner.sleep.value = null
            // Only a timer that ran out during a pause is dropped here; one that ran out while loading still stops the music.
            tuner.sleep.value?.at?.let { if (playWhenReady && SystemClock.elapsedRealtime() >= it) tuner.sleep.value = null }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && tuner.sleep.value?.at == null) tuner.sleep.value = null
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!player.hasNextMediaItem()) return
            player.seekToNextMediaItem()
            player.prepare()
        }

        private fun saveQueue() {
            if (player.mediaItemCount == 0) return
            val queue = SavedQueue(
                List(player.mediaItemCount) { player.getMediaItemAt(it).sha256 },
                player.currentMediaItemIndex, player.currentPosition,
            )
            val playing = player.isPlaying
            scope.launch {
                prefs.saveQueue(queue)
                PlayerWidget.refresh(this@PlaybackService, prefs, dao, files, playing)
            }
        }
    }

    private companion object {
        val FAVORITE = SessionCommand("uz.mymusic.app.FAVORITE", Bundle.EMPTY)
        val FILE_NAME = Regex("[0-9a-f]{64}\\.[a-z0-9]{2,5}")
    }
}
