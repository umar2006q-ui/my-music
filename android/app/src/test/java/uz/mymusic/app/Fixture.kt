package uz.mymusic.app

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import uz.mymusic.app.data.Api
import uz.mymusic.app.data.AppJson
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.MusicDb
import uz.mymusic.app.data.Prefs
import uz.mymusic.app.data.TokenCipher
import uz.mymusic.app.sync.SyncEngine
import java.io.File
import java.security.MessageDigest

/** Robolectric has no Android Keystore. */
class PlainCipher : TokenCipher() {
    override fun encrypt(text: String) = "x$text"
    override fun decrypt(text: String) = text.drop(1)
}

class Song(val id: Long, val data: ByteArray, var title: String = "Song $id", var deleted: Boolean = false, var revision: Long = id, var lyrics: Int = 0) {
    val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}

/** Speaks the backend's protocol, with switches for everything that can go wrong. */
class FakeServer : Dispatcher() {
    val web = MockWebServer().also { it.dispatcher = this; it.start() }
    val songs = mutableListOf<Song>()
    val acknowledged = mutableSetOf<String>()
    val requests = mutableListOf<String>()
    var epoch = "one"
    var token = "secret"
    var cutFirstDownload = false
    var corrupt = false
    var evicted = false
    var down = false
    var lastDeviceReport = ""
    var backup: String? = null

    fun add(id: Long, size: Int = 1000) = Song(id, ByteArray(size) { (it * id + id).toByte() }).also { songs += it }

    private fun json(body: String, code: Int = 200) = MockResponse(code = code, body = body)

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath.removePrefix("/api/v1/")
        val range = request.headers["Range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        requests += path + if (range > 0) "@$range" else ""
        if (down) return json("{}", 502)
        if (request.headers["Authorization"] != "Bearer $token") return json("{}", 401)
        return when {
            path == "sync/updates" -> {
                val cursor = request.url.queryParameter("cursor")!!.toLong()
                val page = songs.filter { it.revision > cursor }.sortedBy { it.revision }
                json(updates(page.take(2), cursor, page.size > 2))
            }
            path == "device/sync" -> { lastDeviceReport = request.body!!.utf8(); json("{}") }
            path == "device/backup" && request.method == "PUT" -> { backup = request.body!!.utf8(); json("", 204) }
            path == "device/backup" && backup != null -> json(backup!!)
            path.endsWith("/lyrics") && songs.any { "music/${it.id}/lyrics" == path && it.lyrics > 0 } ->
                json("""{"source":"lrclib","language":"","text":"[00:01.00]${songs.first { "music/${it.id}/lyrics" == path }.lyrics}"}""")
            path == "device/acknowledge" -> {
                val items = AppJson.parseToJsonElement(request.body!!.utf8()).jsonObject["items"]!!.jsonArray
                items.forEach { item ->
                    val id = item.jsonObject["music_id"]!!.jsonPrimitive.long
                    val sha = item.jsonObject["sha256"]!!.jsonPrimitive.content
                    check(songs.any { it.id == id && it.sha == sha })
                    acknowledged += sha
                }
                json("""{"acknowledged":[],"rejected":[]}""")
            }
            path.endsWith("/download") -> download(songs.first { "music/${it.id}/download" == path }, range)
            else -> json("{}", 404)
        }
    }

    private fun updates(page: List<Song>, cursor: Long, more: Boolean) = buildJsonObject {
        put("epoch", epoch); put("cursor", page.lastOrNull()?.revision ?: cursor); put("has_more", more)
        putJsonArray("items") {
            page.forEach { song ->
                addJsonObject {
                    put("id", song.id); put("title", song.title); put("artist", "Artist"); put("album", ""); put("duration", 1.5)
                    put("format", "mp3"); put("mime_type", "audio/mpeg"); put("file_size", song.data.size); put("sha256", song.sha)
                    put("filename", "a.mp3"); put("published_at", "2024-01-01T00:0${song.id}:00Z"); put("revision", song.revision)
                    put("deleted", song.deleted); put("lyrics_version", song.lyrics)
                }
            }
        }
    }.toString()

    private fun download(song: Song, from: Int): MockResponse {
        if (evicted) return json("{}", 503)
        val data = if (corrupt) ByteArray(song.data.size) else song.data
        val response = MockResponse.Builder().code(if (from > 0) 206 else 200).body(Buffer().write(data, from, data.size - from))
        if (cutFirstDownload) {
            cutFirstDownload = false
            response.onResponseBody(SocketEffect.CloseSocket())
        }
        return response.build()
    }
}

class Fixture {
    val context: Context = ApplicationProvider.getApplicationContext()
    val root = File(context.cacheDir, "t${System.nanoTime()}").apply { mkdirs() }
    val db = Room.inMemoryDatabaseBuilder(context, MusicDb::class.java).allowMainThreadQueries().build()
    val dao = db.dao()
    val prefs = Prefs(PreferenceDataStoreFactory.create { File(root, "p.preferences_pb") }, PlainCipher())
    val http = OkHttpClient()
    val api = Api(http, prefs)
    var free = Long.MAX_VALUE / 2
    val files = Files(root, { free }, { 1000 })
    fun engine() = SyncEngine(dao, api, prefs, files)
}
