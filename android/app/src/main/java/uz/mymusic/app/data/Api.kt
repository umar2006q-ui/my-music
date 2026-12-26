package uz.mymusic.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.OffsetDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class MusicDto(
    val id: Long, val title: String, val artist: String, val album: String, val duration: Double,
    val format: String, @SerialName("file_size") val size: Long, val sha256: String,
    @SerialName("published_at") val publishedAt: String, val deleted: Boolean = false,
    @SerialName("lyrics_version") val lyricsVersion: Int = 0,
) {
    fun toMeta(): TrackMeta {
        // Both become part of a file name.
        if (!SHA.matches(sha256) || !FORMAT.matches(format)) throw IOException("Server noto'g'ri ma'lumot yubordi")
        return TrackMeta(
            sha256, id, title, artist, album, duration, format, size, OffsetDateTime.parse(publishedAt).toInstant().toEpochMilli(),
            deleted, "$title $artist $album".lowercase(), lyricsVersion,
        )
    }

    private companion object {
        val SHA = Regex("[0-9a-f]{64}")
        val FORMAT = Regex("[a-z0-9]{2,5}")
    }
}

@Serializable
data class UpdatesDto(
    val epoch: String, val cursor: Long, @SerialName("has_more") val hasMore: Boolean, val items: List<MusicDto>,
)

@Serializable
data class RegisterDto(val code: String, val name: String)

@Serializable
data class RegisteredDto(val token: String)

@Serializable
data class DeviceSyncDto(
    val cursor: Long, @SerialName("free_bytes") val free: Long, @SerialName("total_bytes") val total: Long,
    @SerialName("paused_low_storage") val lowStorage: Boolean,
)

@Serializable
data class AckDto(@SerialName("music_id") val id: Long, val sha256: String)

@Serializable
data class AckListDto(val items: List<AckDto>)

@Serializable
data class MetadataDto(val title: String, val artist: String, val album: String)

@Serializable
data class LyricsDto(val source: String, val language: String, val text: String)

@Serializable
data class PlaylistDto(val name: String, val tracks: List<String>)

@Serializable
data class BackupDto(val favorites: List<String>, val playlists: List<PlaylistDto>)

class HttpException(val code: Int) : IOException("Server javobi: $code")

val AppJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

@Singleton
class Api @Inject constructor(private val http: OkHttpClient, private val prefs: Prefs) {

    suspend fun register(url: String, code: String, name: String): Server {
        val request = Request.Builder().url("$url/api/v1/device/register").post(body(RegisterDto(code, name))).build()
        return Server(url, send(request) { AppJson.decodeFromString<RegisteredDto>(it).token })
    }

    suspend fun updates(cursor: Long): UpdatesDto =
        send(request("sync/updates?cursor=$cursor&limit=200").build()) { AppJson.decodeFromString(it) }

    suspend fun reportDevice(state: DeviceSyncDto) = send(request("device/sync").post(body(state)).build()) {}

    suspend fun acknowledge(items: List<AckDto>) =
        send(request("device/acknowledge").post(body(AckListDto(items))).build()) {}

    suspend fun editMetadata(id: Long, metadata: MetadataDto) =
        send(request("music/$id/metadata").patch(body(metadata)).build()) {}

    suspend fun lyrics(id: Long): LyricsDto = send(request("music/$id/lyrics").build()) { AppJson.decodeFromString(it) }

    suspend fun redoLyrics(id: Long) = send(request("music/$id/lyrics").post("".toRequestBody()).build()) {}

    suspend fun backup(): BackupDto = send(request("device/backup").build()) { AppJson.decodeFromString(it) }

    suspend fun saveBackup(backup: BackupDto) = send(request("device/backup").put(body(backup)).build()) {}

    /** The caller closes the response. `from` > 0 asks to resume, valid only for the same content. */
    suspend fun download(track: Track, from: Long): Response {
        val request = request("music/${track.serverId}/download")
        if (from > 0) request.header("Range", "bytes=$from-").header("If-Range", "\"${track.sha256}\"")
        return http.newCall(request.build()).execute()
    }

    private suspend fun request(path: String): Request.Builder {
        val server = prefs.server.first() ?: throw HttpException(401)
        return Request.Builder().url("${server.url}/api/v1/$path").header("Authorization", "Bearer ${server.token}")
    }

    private inline fun <reified T> body(value: T) = AppJson.encodeToString(value).toRequestBody(JSON)

    private suspend fun <T> send(request: Request, parse: (String) -> T): T = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use {
            if (!it.isSuccessful) throw HttpException(it.code)
            try {
                parse(it.body.string())
            } catch (e: IllegalArgumentException) { // SerializationException is one
                throw IOException("Server javobi tushunarsiz", e)
            }
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}
