package uz.mymusic.app.player

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.Track
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Takes songs out of the app: to other apps and to the phone's ringtones. */
@Singleton
class Exporter @Inject constructor(@ApplicationContext private val context: Context, private val files: Files) {
    private val shared = File(context.cacheDir, "share")

    private fun name(track: Track) = listOf(track.artist, track.title).filter { it.isNotBlank() }.joinToString(" - ")
        .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").trim('.', ' ').take(80).ifEmpty { "Musiqa" }

    /** Other apps get a copy under a readable name; the private file itself is never opened to them. */
    suspend fun share(track: Track) {
        val uri = withContext(Dispatchers.IO) {
            shared.deleteRecursively()
            shared.mkdirs()
            val copy = files.track(track).copyTo(File(shared, "${name(track)}.${track.format}"))
            FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
        }
        val send = Intent(Intent.ACTION_SEND).setType("audio/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Android lets an app change the ringtone only after the user allows it in the settings. */
    fun mayChangeRingtone(): Boolean = Settings.System.canWrite(context)

    fun askToChangeRingtone() = context.startActivity(
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    @RequiresApi(Build.VERSION_CODES.Q)
    suspend fun ringtone(track: Track, start: Long) {
        val cut = File(context.cacheDir, "ringtone.m4a")
        try {
            cut(track, start, cut)
            val uri = withContext(Dispatchers.IO) { publish(cut, name(track)) }
            RingtoneManager.setActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE, uri)
        } finally {
            cut.delete()
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun cut(track: Track, start: Long, to: File) = withContext(Dispatchers.Main) {
        val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).setEndPositionMs(start + RINGTONE_MS).build()
        val item = MediaItem.Builder().setUri(Uri.fromFile(files.track(track))).setClippingConfiguration(clip).build()
        suspendCancellableCoroutine { done ->
            val transformer = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = done.resume(Unit)
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                    done.resumeWithException(IOException(exportException))
            }).build()
            transformer.start(EditedMediaItem.Builder(item).setRemoveVideo(true).build(), to.path)
            done.invokeOnCancellation { transformer.cancel() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publish(file: File, name: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.m4a")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Ringtones/")
            put(MediaStore.Audio.Media.TITLE, name)
            put(MediaStore.Audio.Media.IS_RINGTONE, 1)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("no ringtone folder")
        (resolver.openOutputStream(uri) ?: throw IOException("no ringtone file")).use { out -> file.inputStream().use { it.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    companion object {
        const val RINGTONE_MS = 30_000L
    }
}
