package uz.mymusic.app.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import uz.mymusic.app.BuildConfig
import uz.mymusic.app.data.AppJson
import uz.mymusic.app.data.HttpException
import uz.mymusic.app.data.Prefs
import uz.mymusic.app.sync.SyncEngine
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class Release(@SerialName("tag_name") val tag: String, val body: String? = null, val assets: List<Asset>) {
    val version get() = tag.removePrefix("v")
    val build get() = tag.substringAfterLast('.').toIntOrNull() ?: 0
    val apk get() = assets.firstOrNull { it.name.endsWith(".apk") }
}

@Serializable
data class Asset(
    val name: String, val size: Long, @SerialName("browser_download_url") val url: String, val digest: String? = null,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val fraction: Float) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** Updates the app from GitHub Releases. Android itself refuses an APK signed with another key. */
@Singleton
class Updater @Inject constructor(
    @ApplicationContext private val context: Context, private val http: OkHttpClient, private val prefs: Prefs,
) {
    val state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    internal var latestUrl = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"

    /** Returns the new version's name once a day at most, for a notification. */
    suspend fun checkDaily(): String? {
        val now = System.currentTimeMillis()
        if (now - prefs.updateCheckedAt() < DAY || state.value is UpdateState.Downloading) return null
        check()
        if (state.value !is UpdateState.Failed) prefs.setUpdateCheckedAt(now)
        return (state.value as? UpdateState.Available)?.release?.version
    }

    suspend fun check() {
        state.value = UpdateState.Checking
        state.value = try {
            val release = withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url(latestUrl).header("Accept", "application/vnd.github+json").build())
                    .execute().use {
                        if (it.code == 404) return@use null // nothing published yet
                        if (!it.isSuccessful) throw HttpException(it.code)
                        AppJson.decodeFromString<Release>(it.body.string())
                    }
            }
            if (release?.apk != null && release.build > BuildConfig.VERSION_CODE) UpdateState.Available(release)
            else UpdateState.UpToDate
        } catch (e: IOException) {
            UpdateState.Failed("GitHub'ga ulanib bo'lmadi")
        } catch (e: IllegalArgumentException) {
            UpdateState.Failed("GitHub javobi tushunarsiz")
        }
    }

    suspend fun downloadAndInstall(release: Release) {
        try {
            val apk = download(release)
            state.value = UpdateState.Available(release) // still there if the owner cancels the installer
            install(apk)
        } catch (e: IOException) {
            state.value = UpdateState.Failed(e.message ?: "Yuklab bo'lmadi")
        }
    }

    internal suspend fun download(release: Release): File = withContext(Dispatchers.IO) {
        val asset = release.apk ?: throw IOException("Relizda APK yo'q")
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "my-music-${release.build}.apk")
        state.value = UpdateState.Downloading(release, 0f)
        http.newCall(Request.Builder().url(asset.url).build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpException(response.code)
            file.outputStream().use { out ->
                val input = response.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    state.value = UpdateState.Downloading(release, done.toFloat() / asset.size)
                }
            }
        }
        val digest = asset.digest?.removePrefix("sha256:")
        if (file.length() != asset.size || (digest != null && digest != SyncEngine.sha256(file))) {
            file.delete()
            throw IOException("Yuklangan fayl buzilgan, qayta urinib ko'ring")
        }
        file
    }

    private fun install(apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
