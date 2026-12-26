package uz.mymusic.app

import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.TrackMeta
import uz.mymusic.app.data.TrackState
import uz.mymusic.app.player.Loop
import uz.mymusic.app.player.PlaybackService
import uz.mymusic.app.player.Sleep
import uz.mymusic.app.player.sha256
import uz.mymusic.app.player.toMediaItem
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** The real service with the real Hilt graph, playing files from private storage. There is no server anywhere. */
@RunWith(AndroidJUnit4::class)
@Config(application = MyMusicApp::class)
class PlaybackTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var service: PlaybackService
    private lateinit var controller: MediaController
    private lateinit var tracks: List<Track>

    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out: $what" }
            // Same pace as real time: loading happens on real threads, and a faster clock would outrun it.
            shadowOf(context.mainLooper).idleFor(5, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
    }

    private fun wav(seconds: Int): ByteArray {
        val size = 8000 * 2 * seconds
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(size).array()
    }

    @Before
    fun start() {
        service = Robolectric.buildService(PlaybackService::class.java).create().get()
        runBlocking {
            service.dao.upsert((1..3).map { TrackMeta("$it".repeat(64), it.toLong(), "Song $it", "A", "", 2.0, "wav", 1, it.toLong(), false, "") })
            tracks = service.dao.tracks((1..3).map { "$it".repeat(64) }).sortedBy { it.serverId }
            tracks.forEach {
                service.files.track(it).writeBytes(wav(60))
                service.dao.setState(it.sha256, TrackState.DONE)
            }
        }
        val future = MediaController.Builder(context, service.session!!.token).buildAsync()
        until("controller") { future.isDone }
        controller = future.get()
    }

    @After
    fun stop() {
        if (service.session != null) service.onDestroy()
    }

    private fun play(index: Int = 0) {
        controller.setMediaItems(tracks.map { it.toMediaItem(service.files) }, index, 0)
        controller.prepare()
        controller.play()
        until("playing") { controller.isPlaying }
    }

    @Test
    fun playsTheWholeQueueOfflineAndRecordsHistory() {
        tracks.forEach { service.files.track(it).writeBytes(wav(1)) }
        // Robolectric's audio output swallows sound at once, so the order is taken from the player's own events.
        val events = mutableListOf<String>()
        service.session!!.player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                events += "${mediaItem?.mediaId?.first()}:$reason"
            }

            override fun onPlayerErrorChanged(error: PlaybackException?) {
                error?.let { events += "error ${it.errorCodeName} ${it.cause}" }
            }
        })
        play()
        until("end of queue") { controller.playbackState == Player.STATE_ENDED }
        val auto = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        assertEquals(listOf("1:${Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED}", "2:$auto", "3:$auto"), events)
        until("history") { runBlocking { service.dao.history().first() }.map { it.serverId } == listOf(3L, 2L, 1L) }
    }

    @Test
    fun transportControls() {
        play()
        controller.pause()
        until("paused") { !controller.isPlaying }
        controller.seekTo(1500)
        until("seek") { controller.currentPosition == 1500L }
        // The session tells the controller which commands are allowed a moment after the queue changes.
        until("next allowed") { controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT) }
        controller.seekToNext()
        until("next") { controller.currentMediaItemIndex == 1 && controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) }
        controller.seekToPreviousMediaItem()
        until("previous") { controller.currentMediaItemIndex == 0 }
        controller.repeatMode = Player.REPEAT_MODE_ONE
        controller.shuffleModeEnabled = true
        controller.moveMediaItem(0, 2)
        controller.removeMediaItem(0)
        until("queue") {
            val player = service.session!!.player
            player.repeatMode == Player.REPEAT_MODE_ONE && player.shuffleModeEnabled && player.mediaItemCount == 2
        }
    }

    @Test
    fun brokenFileIsSkipped() {
        service.files.track(tracks[0]).delete()
        controller.setMediaItems(tracks.map { it.toMediaItem(service.files) })
        controller.prepare()
        controller.play()
        until("second track") { controller.isPlaying && controller.currentMediaItemIndex == 1 }
    }

    @Test
    fun queueComesBackAfterARestart() {
        play(index = 1)
        controller.pause()
        until("saved") { runBlocking { service.prefs.queue() }?.index == 1 }
        controller.release()
        service.onDestroy()
        val again = Robolectric.buildService(PlaybackService::class.java).create().get()
        until("restored") { again.session!!.player.mediaItemCount == 3 }
        assertEquals(1, again.session!!.player.currentMediaItemIndex)
        assertTrue(!again.session!!.player.playWhenReady)
        again.onDestroy()
    }

    @Test
    fun foreignMediaIdsAreRefused() {
        controller.setMediaItem(MediaItem.Builder().setMediaId("../../databases/music.db").setUri("file:///etc/hosts").build())
        controller.prepare()
        repeat(20) { shadowOf(context.mainLooper).idleFor(20, TimeUnit.MILLISECONDS); Thread.sleep(5) }
        assertEquals(0, service.session!!.player.mediaItemCount)
    }

    @Test
    fun repeatsBetweenTwoPoints() {
        play()
        service.tuner.loop.value = Loop(1000, 2000)
        controller.seekTo(1900)
        until("back at A") { controller.currentPosition in 1000L..1500L }
        controller.seekToNextMediaItem()
        until("forgotten for the next song") { service.tuner.loop.value == null }
    }

    @Test
    fun sleepTimerStopsTheMusic() {
        play()
        service.tuner.sleep.value = Sleep(SystemClock.elapsedRealtime() + 300)
        until("asleep") { !controller.isPlaying && service.tuner.sleep.value == null }
        assertEquals(1f, service.session!!.player.volume)
        controller.play()
        until("playing again") { controller.isPlaying }
    }

    /** The time may come while a song is still loading; the music must not go on all night because of that. */
    @Test
    fun sleepTimerThatEndsWhileLoadingStopsTheMusic() {
        controller.setMediaItems(tracks.map { it.toMediaItem(service.files) })
        controller.play()
        until("wants to play") { service.session!!.player.playWhenReady }
        service.tuner.sleep.value = Sleep(SystemClock.elapsedRealtime() - 1)
        controller.prepare()
        until("asleep") { !controller.playWhenReady && service.tuner.sleep.value == null }
        controller.play()
        until("playing again") { controller.isPlaying }
    }

    @Test
    fun sleepAtTheEndOfTheSong() {
        tracks.forEach { service.files.track(it).writeBytes(wav(1)) }
        service.tuner.sleep.value = Sleep(null)
        play()
        until("stopped after one") { !controller.isPlaying && service.tuner.sleep.value == null }
        assertEquals(0, controller.currentMediaItemIndex)
    }

    @Test
    fun heartInTheNotificationIsAFavourite() {
        play()
        until("button") { controller.mediaButtonPreferences.size == 1 }
        controller.sendCustomCommand(controller.mediaButtonPreferences[0].sessionCommand!!, Bundle.EMPTY)
        until("saved") { runBlocking { service.dao.favorites() } == listOf(tracks[0].sha256) }
        until("filled") { controller.mediaButtonPreferences[0].icon == CommandButton.ICON_HEART_FILLED }
    }

    @Test
    fun aCarCanBrowseTheMusic() {
        val future = MediaBrowser.Builder(context, service.session!!.token).buildAsync()
        until("browser") { future.isDone }
        val browser = future.get()
        fun children(id: String): List<MediaItem> {
            val result = browser.getChildren(id, 0, 100, null)
            until(id) { result.isDone }
            return result.get().value!!
        }
        assertEquals(listOf("new", "favorites", "mix", "playlists", "artists"), children("root").map { it.mediaId })
        assertEquals(listOf("artist/A"), children("artists").map { it.mediaId })
        assertEquals(tracks.map { it.fileName }.toSet(), children("artist/A").map { it.mediaId }.toSet())
        assertEquals(3, children("mix").size)
        browser.release()
    }
}
