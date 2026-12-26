package uz.mymusic.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import uz.mymusic.app.data.AppJson
import uz.mymusic.app.data.MusicDb
import java.io.File

/** An update must keep everything the user has on the phone. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @Test
    fun firstVersionOpensWithAllItsData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = context.getDatabasePath("old.db").apply { parentFile!!.mkdirs() }
        val schema = AppJson.parseToJsonElement(File("schemas/uz.mymusic.app.data.MusicDb/1.json").readText()).jsonObject["database"]!!.jsonObject
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            for (entity in schema["entities"]!!.jsonArray.map { it.jsonObject }) {
                val name = entity["tableName"]!!.jsonPrimitive.content
                val sql = listOf(entity) + entity["indices"]?.jsonArray.orEmpty().map { it.jsonObject }
                sql.forEach { old.execSQL(it["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", name)) }
            }
            schema["setupQueries"]!!.jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
            old.execSQL("INSERT INTO track VALUES ('aa', 5, 'Nom', 'Ijrochi', '', 3.0, 'mp3', 10, 1, 0, 'nom', 'DONE', 1, 1, 0, NULL)")
            old.execSQL("INSERT INTO playlist VALUES (1, 'P')")
            old.execSQL("INSERT INTO playlist_track VALUES (1, 'aa', 1)")
            old.execSQL("INSERT INTO sync_state VALUES (0, 'one', 50, 0, 0, NULL)")
            old.version = 1
        }
        val db = Room.databaseBuilder(context, MusicDb::class.java, "old.db").build()
        val track = db.dao().library().first().single()
        assertEquals(listOf("Nom", true, true, 0), listOf(track.title, track.favorite, track.acknowledged, track.lyricsVersion))
        assertEquals("aa", db.dao().playlist(1).first().single().sha256)
        assertEquals("one" to 0L, db.dao().syncState()!!.let { it.epoch to it.cursor }) // lyrics made before the update are not missed
        db.close()
    }
}
