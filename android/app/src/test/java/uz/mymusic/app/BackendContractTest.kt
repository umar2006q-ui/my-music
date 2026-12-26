package uz.mymusic.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import uz.mymusic.app.data.MetadataDto
import uz.mymusic.app.sync.Outcome
import uz.mymusic.app.ui.parsePairing
import java.io.File

/** The app's sync code against the real backend. Started by scripts/e2e.sh, skipped otherwise. */
@RunWith(AndroidJUnit4::class)
class BackendContractTest {
    @Test
    fun pairsDownloadsAcknowledgesAndEdits() = runBlocking {
        val linkFile = System.getenv("E2E_LINK_FILE")
        assumeTrue(linkFile != null)
        val (url, code) = parsePairing(File(linkFile!!).readText())!!
        val f = Fixture()
        f.prefs.setServer(f.api.register(url, code, "Test phone"))

        assertEquals(Outcome.COMPLETE, f.engine().sync())
        val library = f.dao.library().first()
        assertEquals(250, library.size) // more than one page of changes
        assertTrue(library.all { f.files.track(it).length() == it.size })
        assertTrue(f.dao.unacknowledged().isEmpty())

        val track = library.first()
        f.api.editMetadata(track.serverId, MetadataDto("Yangi nom", "Ijrochi", "Albom"))
        assertEquals(Outcome.COMPLETE, f.engine().sync())
        assertEquals("Yangi nom", f.dao.tracks(listOf(track.sha256)).single().title)
    }
}
