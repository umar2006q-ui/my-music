package uz.mymusic.app.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import uz.mymusic.app.MainActivity
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.History
import uz.mymusic.app.data.MusicDao
import uz.mymusic.app.data.Prefs
import uz.mymusic.app.data.SavedQueue
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.TrackState
import java.io.File
import javax.inject.Inject

/** A media id is the file's name in private storage, so the service can open it without a lookup. */
val MediaItem.sha256 get() = mediaId.substringBefore('.')

fun Track.toMediaItem(files: Files): MediaItem {
    val cover = files.cover(sha256)
    return MediaItem.Builder().setMediaId(fileName).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist.ifEmpty { "Noma'lum ijrochi" }).setAlbumTitle(album)
            .setArtworkUri(if (cover.exists()) Uri.fromFile(cover) else null).build(),
    ).build()
}

@OptIn(UnstableApi::class)
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {
    @Inject lateinit var dao: MusicDao
    @Inject lateinit var files: Files
    @Inject lateinit var prefs: Prefs

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal var session: MediaSession? = null
        private set

    override fun onCreate() {
        super.onCreate()
        // Raw AAC and some MP3 files have no seek table; estimate positions from the bit rate.
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        val player = ExoPlayer.Builder(this, DefaultMediaSourceFactory(this, extractors))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(Recorder(player))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(Callback()).build()
        scope.launch {
            val saved = restore()
            if (saved != null && player.mediaItemCount == 0) {
                player.setMediaItems(saved.mediaItems.map(::resolve), saved.startIndex, saved.startPositionMs)
                player.prepare()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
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
        if (items.size != saved.items.size || items.isEmpty()) return null
        return MediaSession.MediaItemsWithStartPosition(items, saved.index, saved.position)
    }

    private inner class Callback : MediaSession.Callback {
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
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                val saved = restore()
                if (saved == null) result.setException(UnsupportedOperationException("nothing to resume"))
                else result.set(MediaSession.MediaItemsWithStartPosition(saved.mediaItems.map(::resolve), saved.startIndex, saved.startPositionMs))
            }
            return result
        }
    }

    private inner class Recorder(private val player: Player) : Player.Listener {
        private var counted: MediaItem? = null

        override fun onEvents(player: Player, events: Player.Events) {
            val item = player.currentMediaItem
            if (player.isPlaying && item != null && item !== counted) {
                counted = item
                scope.launch { dao.addHistory(History(sha256 = item.sha256, playedAt = System.currentTimeMillis())) }
            }
            if (events.containsAny(
                    Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_TIMELINE_CHANGED,
                )
            ) saveQueue()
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
            scope.launch { prefs.saveQueue(queue) }
        }
    }

    private companion object {
        val FILE_NAME = Regex("[0-9a-f]{64}\\.[a-z0-9]{2,5}")
    }
}
