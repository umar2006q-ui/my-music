package uz.mymusic.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uz.mymusic.app.data.History
import uz.mymusic.app.data.Look
import uz.mymusic.app.data.Lyrics
import uz.mymusic.app.data.Options
import uz.mymusic.app.data.Sort
import uz.mymusic.app.data.TrackMeta
import uz.mymusic.app.data.TrackState
import uz.mymusic.app.player.Exporter
import uz.mymusic.app.player.PlayerController
import uz.mymusic.app.player.PlayerState
import uz.mymusic.app.player.QueueItem
import uz.mymusic.app.player.Tuner
import uz.mymusic.app.sync.Scheduler
import uz.mymusic.app.ui.AppViewModel
import uz.mymusic.app.ui.MyMusicTheme
import uz.mymusic.app.update.Updater
import java.io.File

/** Walks through the screens like a user and saves a picture of each to build/screens. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h860dp-xhdpi")
class ScreensTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val f = Fixture()

    private val songs = listOf(
        "Bahor keldi" to "Yulduz", "Yomg'irli kecha" to "Sardor", "Дождь в Ташкенте" to "Дилноза", "Sog'inch" to "Yulduz",
        "Tungi shahar" to "Bobur va do'stlari", "Juda uzun nomli qo'shiq, bitta qatorga sig'maydi" to "Nilufar", "Samarqand" to "Sardor",
    )

    private fun until(condition: () -> Boolean) {
        repeat(500) {
            if (condition()) return
            shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
            Thread.sleep(10)
        }
        error("timed out")
    }

    private fun shot(name: String) {
        ui.waitForIdle()
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { ui.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun art(id: String, from: Int, to: Int) {
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, 400f, 400f, from, to, Shader.TileMode.CLAMP) }
        Canvas(bitmap).apply { drawPaint(paint); drawCircle(260f, 150f, 90f, Paint().apply { color = 0x55FFFFFF }) }
        f.files.cover(id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Test
    fun walkThrough() {
        WorkManagerTestInitHelper.initializeTestWorkManager(f.context)
        val ids = songs.indices.map { "%064x".format(it * 0x1357L + 1).reversed() }
        runBlocking {
            f.dao.upsert(songs.mapIndexed { i, (title, artist) ->
                TrackMeta(ids[i], i + 1L, title, artist, "Albom", 187.0 + i * 13, "mp3", 7_340_032, i.toLong(), false, "$title $artist".lowercase())
            })
            ids.take(6).forEach { f.dao.setState(it, TrackState.DONE) }
        }
        art(ids[5], Color.rgb(230, 120, 80), Color.rgb(60, 20, 90))
        art(ids[3], Color.rgb(40, 160, 170), Color.rgb(20, 30, 90))
        val controller = PlayerController(f.context, f.files)
        val vm = AppViewModel(
            f.context,             f.dao, f.api, f.prefs, Scheduler(f.context, f.prefs), Updater(f.context, f.http, f.prefs), f.engine(), controller, f.files,
            Tuner(), Exporter(f.context, f.files),
        )
        ui.setContent { MyMusicTheme(vm.options.collectAsState().value) { AppUi(vm) } }
        until { vm.library.value?.size == 6 }
        shot("1-home")

        controller.state.value = PlayerState(ids.take(6).mapIndexed { i, id -> QueueItem(id, songs[i].first, songs[i].second) }, 5, duration = 252_000)
        shot("2-home-mini-player")

        ui.onNodeWithContentDescription("${songs[4].first}: amallar").performClick()
        shot("3-track-menu")
        ui.onNodeWithText("Sevimlilarga qo'shish").performClick()
        until { vm.library.value!!.any { it.favorite } }

        ui.onNodeWithContentDescription("Kutubxona").performClick()
        ui.onNodeWithText("Ijrochilar").performClick()
        shot("4-artists")
        ui.onNodeWithText("Playlistlar").performClick()
        ui.runOnUiThread { vm.createPlaylist("Yo'lda") }
        until { vm.playlists.value.size == 1 }
        shot("5-playlists")

        ui.onNodeWithContentDescription("Qidiruv").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("ДОЖДЬ")
        ui.onNodeWithText("Дождь в Ташкенте").assertExists()
        shot("6-search")

        ui.onNodeWithContentDescription("Yuklashlar").performClick()
        ui.onNodeWithText("Samarqand").assertExists()
        shot("7-downloads")

        ui.onNodeWithContentDescription("Sozlamalar").performClick()
        shot("8-settings")
        ui.onNodeWithText("Faqat Wi-Fi orqali").performClick()
        until { vm.options.value.wifiOnly }
        assertEquals(Options(1024, true), runBlocking { f.prefs.options.first() })

        ui.onAllNodesWithText(songs[5].first).onFirst().performClick()
        shot("9-now-playing")
        runBlocking {
            f.dao.saveLyrics(Lyrics(ids[5], 1, songs.mapIndexed { i, s -> "[00:0$i.00]${s.first}" }.joinToString("\n"), "groq"))
        }
        ui.onNodeWithText("Matn").performClick()
        until { ui.onAllNodesWithText("Samarqand").fetchSemanticsNodes().isNotEmpty() }
        shot("10-lyrics")
        ui.onNodeWithText("Ovoz").performClick()
        shot("11-sound")
        ui.onNodeWithText("Rok").performClick()
        until { vm.options.value.eq == 3 }
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    @Test
    fun newTools() {
        WorkManagerTestInitHelper.initializeTestWorkManager(f.context)
        val names = (songs.map { it.first } + ('A'..'P').map { "$it qo'shig'i" } + listOf("Bahor keldi (Official Video) @kanal"))
        val ids = names.indices.map { "%064x".format(it * 0x1357L + 1).reversed() }
        runBlocking {
            f.dao.upsert(names.mapIndexed { i, title -> TrackMeta(ids[i], i + 1L, title, "Yulduz", "", 187.0, "mp3", 7_340_032, System.currentTimeMillis(), false, title.lowercase()) })
            ids.forEach { f.dao.setState(it, TrackState.DONE) }
            repeat(9) { f.dao.addHistory(History(sha256 = ids[it % 4], playedAt = System.currentTimeMillis())) }
            f.prefs.setOptions(Options(look = Look.LIGHT, accent = 1, sort = Sort.TITLE))
        }
        val controller = PlayerController(f.context, f.files)
        val vm = AppViewModel(
            f.context, f.dao, f.api, f.prefs, Scheduler(f.context, f.prefs), Updater(f.context, f.http, f.prefs), f.engine(), controller, f.files,
            Tuner(), Exporter(f.context, f.files),
        )
        ui.setContent { MyMusicTheme(vm.options.collectAsState().value) { AppUi(vm) } }
        until { vm.library.value?.size == names.size && vm.options.value.look == Look.LIGHT }
        shot("20-light-home")
        ui.onNodeWithContentDescription("Kutubxona").performClick()
        ui.waitForIdle()
        shot("21-light-library")
        ui.onNodeWithText("A qo'shig'i").performTouchInput { longClick() }
        ui.onNodeWithText("Anor").assertDoesNotExist()
        ui.onNodeWithText("B qo'shig'i").performClick()
        ui.onNodeWithText("2 ta tanlandi").assertExists()
        shot("22-selection")
        f.files.track(vm.library.value!!.first { it.title == "A qo'shig'i" }).writeBytes(ByteArray(3))
        ui.onNodeWithContentDescription("Telefondan o'chirish").performClick()
        shot("23-delete")
        ui.onNodeWithText("O'chirish").performClick()
        until { vm.library.value!!.size == names.size - 2 && f.files.music.listFiles()!!.isEmpty() }

        ui.onNodeWithContentDescription("Statistika").performClick()
        until { ui.onAllNodesWithText("9 marta").fetchSemanticsNodes().isNotEmpty() }
        shot("24-stats")
        ui.onNodeWithContentDescription("Sozlamalar").performClick()
        shot("25-light-settings")
        ui.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp() }
        shot("26-light-settings-end")
        ui.onNodeWithText("O'xshash nusxalarni topish").performClick()
        ui.onNodeWithText("Bahor keldi (Official Video) @kanal").assertExists()
        shot("27-duplicates")
        ui.onNodeWithContentDescription("Orqaga").performClick()
        ui.onNodeWithText("Nomlarni tozalash").performClick()
        ui.onNodeWithText("1 tasini tozalash").assertExists()
        shot("28-names")
        ui.onNodeWithContentDescription("Yuklashlar").performClick()
        until { vm.available.value.size == 2 }
        shot("29-available")
        controller.state.value = PlayerState(listOf(QueueItem(ids[0], names[0], "Yulduz")), 0, duration = 187_000)
        ui.runOnUiThread { vm.setOptions(vm.options.value.copy(look = Look.LIGHT)) }
        ui.onAllNodesWithText(names[0]).onFirst().performClick()
        shot("30-light-player")
    }
}
