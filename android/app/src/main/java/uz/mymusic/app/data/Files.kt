package uz.mymusic.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File

/** Private app storage; `free` is replaceable so tests can simulate a full phone. */
class Files(root: File, val free: () -> Long = { root.usableSpace }, val total: () -> Long = { root.totalSpace }) {
    val music = File(root, "music").apply { mkdirs() }
    private val covers = File(root, "covers").apply { mkdirs() }

    fun track(track: Track) = File(music, track.fileName)
    fun part(track: Track) = File(music, "${track.sha256}.part")
    fun cover(sha256: String) = File(covers, "$sha256.jpg")

    /** Best effort: many files have no embedded picture. */
    fun extractCover(track: Track) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(track(track).path)
            val bytes = retriever.embeddedPicture ?: return
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 600) sample *= 2
            val bitmap = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return
            cover(track.sha256).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        } catch (e: RuntimeException) {
            android.util.Log.w("Files", "no cover for ${track.sha256}", e)
        } finally {
            retriever.release()
        }
    }
}
