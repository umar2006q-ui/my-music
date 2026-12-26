package uz.mymusic.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.mymusic.app.data.Line
import uz.mymusic.app.data.Sort
import uz.mymusic.app.data.Track
import uz.mymusic.app.data.cleanName
import uz.mymusic.app.data.dayMix
import uz.mymusic.app.data.duplicates
import uz.mymusic.app.data.parseLrc
import uz.mymusic.app.data.sorted
import uz.mymusic.app.player.Leveler
import uz.mymusic.app.player.eqGain
import uz.mymusic.app.player.volumeAt
import uz.mymusic.app.ui.letters
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PicksTest {
    private fun track(n: Int, title: String = "Song $n", artist: String = "A", duration: Double = 200.0, favorite: Boolean = false) =
        Track("%064x".format(n), n.toLong(), title, artist, "", duration, "mp3", 1, n.toLong(), false, "", favorite = favorite)

    @Test
    fun namesLoseOnlyTheJunk() {
        assertEquals("Bahor keldi", cleanName("Bahor keldi (Official Video) @kanalim"))
        assertEquals("Дождь", cleanName("Дождь [Премьера клипа] | t.me/xyz").replace(" [Премьера клипа]", ""))
        assertEquals("Yellow (Remix) (feat. X)", cleanName("Yellow (Remix) (feat. X) [HD]"))
        assertEquals("@kanal", cleanName("@kanal")) // never an empty name
        assertEquals("Oddiy nom", cleanName("Oddiy nom"))
    }

    @Test
    fun duplicatesNeedTheSameNameAndLength() {
        val same = listOf(track(1, "Yor-yor"), track(2, "Yor yor (Official Audio)", duration = 202.0))
        val others = listOf(track(3, "Yor-yor", duration = 260.0), track(4, "Yor-yor (Remix)"), track(5, "Yor-yor", "B"))
        assertEquals(listOf(same.map { it.sha256 }), duplicates(others + same).map { group -> group.map { it.sha256 } })
    }

    @Test
    fun mixIsStableForADayAndPrefersFavourites() {
        val library = (1..200).map { track(it, artist = "A$it", favorite = it <= 20) }
        val today = dayMix(library, emptyMap(), 100)
        assertEquals(today, dayMix(library.shuffled(), emptyMap(), 100))
        assertNotEquals(today, dayMix(library, emptyMap(), 101))
        assertEquals(30, today.toSet().size)
        val favorites = (1L..50).sumOf { day -> dayMix(library, emptyMap(), day).count { it.favorite } } / 50.0
        assertTrue("$favorites", favorites > 5) // 3 if everything were equal
    }

    @Test
    fun lyricsLines() {
        assertEquals(
            listOf(Line(1500, "Bahor"), Line(61_020, "Yana"), Line(90_000, "Yana"), Line(100_000, "")),
            parseLrc("[ti:Nom]\n[00:01.50]Bahor\n[01:01.02][01:30.00] Yana\n[01:40]\nvaqtsiz"),
        )
    }

    @Test
    fun sortingAndLetters() {
        val songs = listOf(track(1, "Ветер"), track(2, "bahor"), track(3, "Anor"), track(4, "7 qiz"))
        val sorted = songs.sorted(Sort.TITLE, false)
        assertEquals(listOf("7 qiz", "Anor", "bahor", "Ветер"), sorted.map { it.title })
        assertEquals(listOf("#" to 0, "A" to 1, "B" to 2, "В" to 3), letters(sorted, Sort.TITLE))
        assertEquals(songs.reversed(), songs.sorted(Sort.NEW, true))
    }

    @Test
    fun volumeFadesOnlyWhereItShould() {
        assertEquals(1f, volumeAt(0, 200_000, fade = false, sleepIn = null))
        assertEquals(1f, volumeAt(100_000, 200_000, fade = true, sleepIn = null))
        assertEquals(0.5f, volumeAt(198_500, 200_000, fade = true, sleepIn = null))
        assertTrue(volumeAt(0, 200_000, fade = true, sleepIn = null) > 0)
        assertEquals(1f, volumeAt(0, C.TIME_UNSET, fade = true, sleepIn = null))
        assertEquals(0.2f, volumeAt(100_000, 200_000, fade = true, sleepIn = 2000))
    }

    @Test
    fun equalizerCurve() {
        assertEquals(listOf(600, 600, 0, 100), listOf(20, 60, 910, 20000).map { eqGain(1, it) })
        assertTrue(eqGain(1, 120) in 401..599)
        assertEquals(0, eqGain(99, 1000))
    }

    /** Loudness of the last second after five seconds of a tone. */
    private fun levelled(amplitude: Float, on: Boolean): Float {
        val leveler = Leveler().apply { enabled = on }
        leveler.configure(AudioProcessor.AudioFormat(8000, 1, C.ENCODING_PCM_16BIT))
        leveler.flush(AudioProcessor.StreamMetadata.DEFAULT)
        var peak = 0
        for (block in 0 until 50) {
            val input = ByteBuffer.allocateDirect(1600).order(ByteOrder.nativeOrder())
            for (i in 0 until 800) input.putShort((sin(2 * PI * 440 * (block * 800 + i) / 8000) * amplitude * 32767).toInt().toShort())
            input.flip()
            leveler.queueInput(input)
            val output = leveler.output
            assertEquals(1600, output.remaining())
            while (output.hasRemaining()) output.getShort().let { if (block >= 40) peak = maxOf(peak, abs(it.toInt())) }
        }
        return peak / 32767f
    }

    @Test
    fun levellerBringsSongsTogether() {
        val quiet = levelled(0.12f, true)
        val loud = levelled(0.9f, true)
        assertTrue("$quiet $loud", abs(quiet - loud) < 0.03)
        assertEquals(0.9f, levelled(0.9f, false), 0.001f)
        assertTrue(levelled(0.01f, true) in 0.02f..0.03f) // near silence is not blown up without limit
    }
}
