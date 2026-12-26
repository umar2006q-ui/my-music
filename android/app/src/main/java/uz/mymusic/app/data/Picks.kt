package uz.mymusic.app.data

import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random

enum class Sort { NEW, TITLE, ARTIST, LENGTH }

fun List<Track>.sorted(sort: Sort, reversed: Boolean): List<Track> {
    val result = when (sort) {
        Sort.NEW -> this // the library comes newest first
        Sort.TITLE -> sortedBy { it.title.lowercase() }
        Sort.ARTIST -> sortedWith(compareBy({ it.artist.isEmpty() }, { it.artist.lowercase() }, { it.title.lowercase() }))
        Sort.LENGTH -> sortedBy { it.duration }
    }
    return if (reversed) result.asReversed() else result
}

private val Junk = listOf(
    Regex("""(https?://|www\.|t\.me/)\S+""", RegexOption.IGNORE_CASE), Regex("""@\w+"""),
    Regex("""[(\[][^()\[\]]*\b(official|video|audio|lyrics?|clip|klip|mp3|hd|hq|4k|клип|премьера)\b[^()\[\]]*[)\]]""", RegexOption.IGNORE_CASE),
)

/** Removes channel names, links and "(Official Video)", but keeps "(Remix)" and "(feat. …)". */
fun cleanName(text: String): String {
    val clean = Junk.fold(text) { rest, junk -> rest.replace(junk, " ") }
        .replace(Regex("""\(\s*\)|\[\s*]"""), " ").replace(Regex("""\s+"""), " ").trim(' ', '-', '|', '_', '•', '~', ',')
    return clean.ifEmpty { text }
}

private fun key(track: Track) = "${cleanName(track.artist)}|${cleanName(track.title)}".lowercase().filter { it.isLetterOrDigit() || it == '|' }

/** The same name and nearly the same length: most likely one song published twice. */
fun duplicates(tracks: List<Track>): List<List<Track>> = tracks.groupBy(::key).values.flatMap { same ->
    val groups = mutableListOf<MutableList<Track>>()
    for (track in same.sortedBy { it.duration }) {
        val last = groups.lastOrNull()
        if (last != null && abs(last.last().duration - track.duration) <= 3) last += track else groups += mutableListOf(track)
    }
    groups.filter { it.size > 1 }
}

/** The same all day long: favourites and often played songs and artists come up more, but everything has a chance. */
fun dayMix(library: List<Track>, plays: Map<String, Int>, day: Long, size: Int = 30): List<Track> {
    val byArtist = library.groupBy { it.artist }.mapValues { (_, songs) -> songs.sumOf { plays[it.sha256] ?: 0 } }
    return library.map { track ->
        val weight = 1.0 + minOf(plays[track.sha256] ?: 0, 5) + minOf(byArtist.getValue(track.artist), 5) + if (track.favorite) 3 else 0
        track to Random(track.sha256.hashCode() * 31L + day).nextDouble().pow(1 / weight)
    }.sortedByDescending { it.second }.take(size).map { it.first }
}

suspend fun MusicDao.dayMix(): List<Track> {
    val today = LocalDate.now()
    val plays = playsBefore(today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()).associate { it.sha256 to it.plays }
    return dayMix(library().first(), plays, today.toEpochDay())
}

data class Line(val at: Long, val text: String)

private val Tag = Regex("""\[(\d{1,3}):(\d{1,2}(?:\.\d{1,3})?)]""")

/** LRC text; one line may carry several times. */
fun parseLrc(text: String): List<Line> = text.lines().flatMap { line ->
    val words = line.replace(Tag, "").trim()
    Tag.findAll(line).map { Line(it.groupValues[1].toLong() * 60_000 + (it.groupValues[2].toDouble() * 1000).toLong(), words) }
}.sortedBy { it.at }
