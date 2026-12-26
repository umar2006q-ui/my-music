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

    /** Best effort: many files have no embedded picture. A picture that is already there may be the user's own. */
    fun extractCover(track: Track) {
        if (cover(track.sha256).exists()) return
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(track(track).path)
            saveCover(track.sha256, retriever.embeddedPicture ?: return)
        } catch (e: RuntimeException) {
            android.util.Log.w("Files", "no cover for ${track.sha256}", e)
        } finally {
            retriever.release()
        }
    }

    /** False when the bytes are not a picture. */
    fun saveCover(sha256: String, bytes: ByteArray): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 600) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return false
        // Never half a picture: the player may be reading the old one.
        val part = File(covers, "$sha256.part")
        part.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return part.renameTo(cover(sha256))
    }
}
