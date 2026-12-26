package uz.mymusic.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uz.mymusic.app.data.Options
import uz.mymusic.app.data.Playlist
import uz.mymusic.app.data.Server
import uz.mymusic.app.data.TrackState
import uz.mymusic.app.sync.Outcome
import uz.mymusic.app.sync.SyncEngine

@RunWith(AndroidJUnit4::class)
class SyncEngineTest {
    private val f = Fixture()
    private val server = FakeServer()

    @Before
    fun pair() = runBlocking { f.prefs.setServer(Server(server.web.url("/").toString().trimEnd('/'), "secret")) }

    private fun sync() = runBlocking { f.engine().sync() }
    private fun library() = runBlocking { f.dao.library().first() }

    @Test
    fun downloadsVerifiesAndConfirmsEverything() {
        val songs = (1L..5).map { server.add(it) }
        assertEquals(Outcome.COMPLETE, sync())
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), library().map { it.serverId })
        songs.forEach { song -> assertArrayEquals(song.data, f.files.track(library().first { it.serverId == song.id }).readBytes()) }
        assertEquals(songs.map { it.sha }.toSet(), server.acknowledged)
        assertTrue(f.files.music.listFiles()!!.none { it.name.endsWith(".part") })
        assertTrue("\"cursor\":5" in server.lastDeviceReport)
    }

    @Test
    fun secondSyncTransfersOnlyWhatChanged() {
        server.add(1); server.add(2)
        sync()
        server.requests.clear()
        server.songs[0].apply { title = "Yangi nom"; revision = 3 }
        sync()
        assertFalse(server.requests.any { it.endsWith("/download") })
        assertEquals("Yangi nom", library().first { it.serverId == 1L }.title)
    }

    @Test
    fun interruptedDownloadContinuesInANewProcess() {
        val song = server.add(1, size = 2_000_000)
        server.cutFirstDownload = true
        assertEquals(Outcome.RETRY, sync())
        assertTrue(library().isEmpty()) // nothing half-downloaded is ever shown
        val have = f.files.music.listFiles()!!.single().length()
        assertTrue("$have", have in 1 until 2_000_000)
        assertEquals(Outcome.COMPLETE, sync())
        assertTrue("music/1/download@$have" in server.requests)
        assertArrayEquals(song.data, f.files.track(library().single()).readBytes())
    }

    @Test
    fun corruptFileIsNeverAccepted() {
        server.add(1)
        server.corrupt = true
        repeat(SyncEngine.MAX_ATTEMPTS + 1) { sync() }
        assertTrue(library().isEmpty() && server.acknowledged.isEmpty() && f.files.music.listFiles()!!.isEmpty())
        assertEquals(TrackState.FAILED, runBlocking { f.dao.queue().first() }.single().state)
        assertEquals(SyncEngine.MAX_ATTEMPTS, server.requests.count { it.endsWith("/download") })
        server.corrupt = false
        runBlocking { f.dao.retryFailed() }
        sync()
        assertEquals(1, library().size)
    }

    @Test
    fun lowStoragePausesAndResumesWithoutDeleting() {
        server.add(1)
        sync()
        server.add(2)
        runBlocking { f.prefs.setOptions(Options(minFreeMb = 100)) }
        f.free = 100L * 1024 * 1024
        assertEquals(Outcome.LOW_STORAGE, sync())
        assertEquals(1, library().size)
        assertTrue(f.files.track(library().single()).exists())
        assertTrue("\"paused_low_storage\":true" in server.lastDeviceReport)
        f.free *= 2
        assertEquals(Outcome.COMPLETE, sync())
        assertEquals(2, library().size)
        assertFalse(runBlocking { f.dao.syncState()!!.lowStorage })
    }

    @Test
    fun removalOnTheServerKeepsThePhonesCopy() {
        server.add(1); server.add(2)
        sync()
        server.songs[0].apply { deleted = true; revision = 3 }
        sync()
        val kept = library().first { it.serverId == 1L }
        assertTrue(kept.removedOnServer && f.files.track(kept).exists())
    }

    @Test
    fun restoredServerDoesNotLoseFilesFavoritesOrPlaylists() = runBlocking {
        val song = server.add(1); server.add(2)
        sync()
        f.dao.toggleFavorite(song.sha)
        f.dao.addToPlaylist(f.dao.createPlaylist(Playlist(name = "P")), song.sha)
        server.requests.clear()
        server.acknowledged.clear()
        // The same file now has another id and the revision counter went back.
        server.epoch = "two"
        server.songs.clear()
        server.songs += Song(7, song.data, revision = 1)
        sync()
        assertFalse(server.requests.any { it.endsWith("/download") })
        assertEquals(2, library().size)
        assertEquals(7L to true, library().first { it.sha256 == song.sha }.let { it.serverId to it.favorite })
        assertEquals(1, f.dao.playlist(1).first().size)
        assertEquals(setOf(song.sha), server.acknowledged)
    }

    @Test
    fun serverProblemsAreRetriedAndDoNotCountAgainstFiles() {
        server.add(1)
        server.evicted = true
        assertEquals(Outcome.RETRY, sync())
        server.evicted = false
        server.down = true
        repeat(6) { assertEquals(Outcome.RETRY, sync()) }
        assertEquals(0, runBlocking { f.dao.pendingNow() }.single().attempts)
        server.down = false
        assertEquals(Outcome.COMPLETE, sync())
    }

    @Test
    fun revokedDeviceStopsAndKeepsMusic() {
        server.add(1)
        sync()
        server.token = "changed"
        assertEquals(Outcome.NOT_PAIRED, sync())
        assertEquals(1, library().size)
        runBlocking { f.prefs.setServer(null) }
        assertEquals(Outcome.NOT_PAIRED, sync())
    }

    @Test
    fun missingFileIsDownloadedAgain() {
        server.add(1)
        sync()
        f.files.track(library().single()).delete()
        sync()
        assertTrue(f.files.track(library().single()).exists())
    }
}
