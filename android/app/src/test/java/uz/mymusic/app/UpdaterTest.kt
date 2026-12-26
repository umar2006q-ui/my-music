package uz.mymusic.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uz.mymusic.app.update.UpdateState
import uz.mymusic.app.update.Updater
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class UpdaterTest {
    private val f = Fixture()
    private val web = MockWebServer().apply { start() }
    private val updater = Updater(f.context, f.http, f.prefs).apply { latestUrl = web.url("/latest").toString() }
    private val apk = Song(1, ByteArray(100_000) { it.toByte() })

    private fun release(tag: String, sha: String = apk.sha) = web.enqueue(
        MockResponse(
            body = """{"tag_name":"$tag","body":"Yangiliklar","assets":[{"name":"my-music.apk","size":100000,
                "browser_download_url":"${web.url("/apk")}","digest":"sha256:$sha"}]}""",
        ),
    )

    private fun serveApk() = web.enqueue(MockResponse.Builder().body(Buffer().write(apk.data)).build())

    @Test
    fun findsAndDownloadsANewerRelease() = runBlocking {
        release("v1.0.${BuildConfig.VERSION_CODE + 1}")
        updater.check()
        val found = (updater.state.value as UpdateState.Available).release
        serveApk()
        assertArrayEquals(apk.data, updater.download(found).readBytes())
    }

    @Test
    fun sameVersionOrNoReleaseIsUpToDate() = runBlocking {
        release("v1.0.${BuildConfig.VERSION_CODE}")
        updater.check()
        assertEquals(UpdateState.UpToDate, updater.state.value)
        web.enqueue(MockResponse(code = 404))
        updater.check()
        assertEquals(UpdateState.UpToDate, updater.state.value)
        web.enqueue(MockResponse(body = "<html>"))
        updater.check()
        assertTrue(updater.state.value is UpdateState.Failed)
    }

    @Test
    fun damagedApkIsRefused() = runBlocking {
        release("v1.0.999", sha = "0".repeat(64))
        updater.check()
        serveApk()
        val error = runCatching { updater.download((updater.state.value as UpdateState.Available).release) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(f.context.cacheDir.resolve("updates").listFiles()!!.isEmpty())
    }

    @Test
    fun backgroundCheckRunsOnceADay() = runBlocking {
        release("v1.0.999")
        assertEquals("1.0.999", updater.checkDaily())
        assertNull(updater.checkDaily())
        assertEquals(1, web.requestCount)
    }
}
