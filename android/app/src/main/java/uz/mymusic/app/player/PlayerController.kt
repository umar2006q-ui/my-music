package uz.mymusic.app.player

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.Track
import javax.inject.Inject
import javax.inject.Singleton

data class QueueItem(val sha256: String, val title: String, val artist: String)

data class PlayerState(
    val queue: List<QueueItem> = emptyList(), val index: Int = 0, val isPlaying: Boolean = false,
    val shuffle: Boolean = false, val repeat: Int = Player.REPEAT_MODE_OFF, val duration: Long = 0,
    val speed: Float = 1f,
) {
    val current get() = queue.getOrNull(index)
}

/** The UI's side of the media session. Call from the main thread. */
@Singleton
class PlayerController @Inject constructor(@ApplicationContext private val context: Context, private val files: Files) {
    val state = MutableStateFlow(PlayerState())
    private var controller: MediaController? = null
    private var connecting = false
    private val waiting = mutableListOf<(MediaController?) -> Unit>()

    fun connect() {
        if (connecting || controller?.isConnected == true) return
        connecting = true
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).setListener(object : MediaController.Listener {
            override fun onDisconnected(controller: MediaController) {
                this@PlayerController.controller = null
            }
        }).buildAsync()
        future.addListener({
            connecting = false
            controller = runCatching { future.get() }.getOrNull()?.also { player ->
                player.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        // Fading changes the volume many times a second.
                        if (events.size() > 1 || !events.contains(Player.EVENT_VOLUME_CHANGED)) publish(player)
                    }
                })
                publish(player)
            }
            val actions = waiting.toList()
            waiting.clear()
            actions.forEach { it(controller) }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun publish(player: Player) {
        state.value = PlayerState(
            List(player.mediaItemCount) {
                val item = player.getMediaItemAt(it)
                QueueItem(item.sha256, item.mediaMetadata.title.toString(), item.mediaMetadata.artist.toString())
            },
            player.currentMediaItemIndex, player.isPlaying, player.shuffleModeEnabled, player.repeatMode,
            player.duration.takeIf { it != C.TIME_UNSET } ?: 0, player.playbackParameters.speed,
        )
    }

    val position get() = controller?.currentPosition ?: 0

    fun play(tracks: List<Track>, index: Int = 0, shuffle: Boolean = false) = with {
        setMediaItems(tracks.map { it.toMediaItem(files) }, index, 0)
        shuffleModeEnabled = shuffle
        prepare()
        play()
    }

    fun toggle() = with {
        if (isPlaying) return@with pause()
        if (playbackState == Player.STATE_IDLE) prepare()
        if (playbackState == Player.STATE_ENDED) seekTo(0, 0)
        play()
    }

    fun next() = with { seekToNext() }
    fun previous() = with { seekToPrevious() }
    fun seekTo(position: Long) = with { seekTo(position) }
    fun setSpeed(speed: Float) = with { setPlaybackSpeed(speed) }
    fun toggleShuffle() = with { shuffleModeEnabled = !shuffleModeEnabled }
    fun cycleRepeat() = with {
        repeatMode = when (repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun playNext(track: Track) = with { addMediaItem(minOf(currentMediaItemIndex + 1, mediaItemCount), track.toMediaItem(files)) }
    fun enqueue(tracks: List<Track>) = with { addMediaItems(tracks.map { it.toMediaItem(files) }) }

    /** Songs that were deleted from the phone leave the queue too. */
    fun forget(ids: Set<String>) {
        val player = controller ?: return
        for (i in player.mediaItemCount - 1 downTo 0) if (player.getMediaItemAt(i).sha256 in ids) player.removeMediaItem(i)
    }
    fun jumpTo(index: Int) = with { seekTo(index, 0); play() }
    fun remove(index: Int) = with { removeMediaItem(index) }
    fun move(from: Int, to: Int) = with { if (to in 0 until mediaItemCount) moveMediaItem(from, to) }

    private fun with(action: MediaController.() -> Unit) = whenConnected { it?.action() }

    /** Runs at once or as soon as the service answers; null when it does not. */
    fun whenConnected(action: (MediaController?) -> Unit) {
        val ready = controller?.takeIf { it.isConnected }
        if (ready != null) return action(ready)
        waiting += action
        connect()
    }
}
