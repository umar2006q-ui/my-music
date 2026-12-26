package uz.mymusic.app.data

import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** HELD waits to be chosen by the user; REMOVED was deleted by the user and must not come back by itself. */
enum class TrackState { PENDING, DONE, FAILED, HELD, REMOVED }

/** Keyed by content, not by server id: files, favourites and playlists survive a server that was restored or replaced. */
@Entity(tableName = "track", indices = [Index("state", "publishedAt"), Index("serverId")])
data class Track(
    @PrimaryKey val sha256: String,
    val serverId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Double,
    val format: String,
    val size: Long,
    val publishedAt: Long,
    val removedOnServer: Boolean,
    // Lower-cased in Kotlin: SQLite only folds ASCII.
    val searchText: String,
    @ColumnInfo(defaultValue = "0") val lyricsVersion: Int = 0,
    @ColumnInfo(defaultValue = "PENDING") val state: TrackState = TrackState.PENDING,
    @ColumnInfo(defaultValue = "0") val favorite: Boolean = false,
    @ColumnInfo(defaultValue = "0") val acknowledged: Boolean = false,
    @ColumnInfo(defaultValue = "0") val attempts: Int = 0,
    @ColumnInfo(defaultValue = "NULL") val error: String? = null,
) {
    val fileName get() = "$sha256.$format"
}

/** The columns the server owns; an upsert of these leaves the local columns alone. */
data class TrackMeta(
    val sha256: String,
    val serverId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Double,
    val format: String,
    val size: Long,
    val publishedAt: Long,
    val removedOnServer: Boolean,
    val searchText: String,
    val lyricsVersion: Int = 0,
)

@Entity(tableName = "playlist")
data class Playlist(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

@Entity(
    tableName = "playlist_track", primaryKeys = ["playlistId", "sha256"], indices = [Index("sha256")],
    foreignKeys = [
        ForeignKey(Playlist::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(Track::class, ["sha256"], ["sha256"], onDelete = ForeignKey.CASCADE),
    ],
)
data class PlaylistTrack(val playlistId: Long, val sha256: String, val position: Long)

@Entity(
    tableName = "history", indices = [Index("sha256")],
    foreignKeys = [ForeignKey(Track::class, ["sha256"], ["sha256"], onDelete = ForeignKey.CASCADE)],
)
data class History(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sha256: String, val playedAt: Long)

/** `version` is the server's; an empty text means the server had nothing to give for it. */
@Entity(
    tableName = "lyrics",
    foreignKeys = [ForeignKey(Track::class, ["sha256"], ["sha256"], onDelete = ForeignKey.CASCADE)],
)
data class Lyrics(@PrimaryKey val sha256: String, val version: Int, val text: String, val source: String)

/** One row. The cursor lives next to the tracks so both move in one transaction. */
@Entity(tableName = "sync_state")
data class SyncState(
    @PrimaryKey val id: Int = 0,
    val epoch: String = "",
    val cursor: Long = 0,
    val lastSyncAt: Long = 0,
    val lowStorage: Boolean = false,
    val error: String? = null,
)

data class Group(val name: String, val count: Int, val cover: String)
data class PlaylistInfo(val id: Long, val name: String, val count: Int)
data class Totals(val count: Int, val bytes: Long)
data class Played(@Embedded val track: Track, val plays: Int)
data class PlayCount(val sha256: String, val plays: Int)
data class Listened(val count: Int, val seconds: Double)

@Dao
interface MusicDao {
    // --- library: only what can be played offline ---
    @Query("SELECT * FROM track WHERE state = 'DONE' ORDER BY publishedAt DESC, serverId DESC")
    fun library(): Flow<List<Track>>

    @Query("SELECT * FROM track WHERE state IN ('PENDING', 'FAILED') ORDER BY state = 'FAILED', publishedAt DESC, serverId DESC")
    fun queue(): Flow<List<Track>>

    /** What the channel has and the phone was told not to download. */
    @Query("SELECT * FROM track WHERE state IN ('HELD', 'REMOVED') AND serverId > 0 AND NOT removedOnServer ORDER BY publishedAt DESC, serverId DESC")
    fun available(): Flow<List<Track>>

    @Query("SELECT t.* FROM track t JOIN (SELECT sha256, MAX(id) AS latest FROM history GROUP BY sha256) h ON h.sha256 = t.sha256 WHERE t.state = 'DONE' ORDER BY h.latest DESC LIMIT 100")
    fun history(): Flow<List<Track>>

    @Query("SELECT artist AS name, COUNT(*) AS count, MAX(sha256) AS cover FROM track WHERE state = 'DONE' AND artist != '' GROUP BY artist ORDER BY artist COLLATE NOCASE")
    fun artists(): Flow<List<Group>>

    @Query("SELECT album AS name, COUNT(*) AS count, MAX(sha256) AS cover FROM track WHERE state = 'DONE' AND album != '' GROUP BY album ORDER BY album COLLATE NOCASE")
    fun albums(): Flow<List<Group>>

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(size), 0) AS bytes FROM track WHERE state = 'DONE'")
    fun downloaded(): Flow<Totals>

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(size), 0) AS bytes FROM track WHERE state IN ('PENDING', 'FAILED')")
    fun pending(): Flow<Totals>

    @Query("SELECT * FROM track WHERE sha256 IN (:ids)")
    suspend fun tracks(ids: List<String>): List<Track>

    @Query("UPDATE track SET favorite = NOT favorite WHERE sha256 = :id")
    suspend fun toggleFavorite(id: String)

    @Query("SELECT favorite FROM track WHERE sha256 = :id")
    fun isFavorite(id: String): Flow<Boolean?>

    @Query("UPDATE track SET favorite = 1 WHERE sha256 IN (:ids)")
    suspend fun setFavorites(ids: List<String>)

    @Insert
    suspend fun addHistory(entry: History)

    // --- listening habits ---
    @Query("SELECT t.*, COUNT(*) AS plays FROM track t JOIN history h ON h.sha256 = t.sha256 WHERE t.state = 'DONE' AND h.playedAt >= :since GROUP BY t.sha256 ORDER BY plays DESC, MAX(h.id) DESC LIMIT 100")
    fun topTracks(since: Long): Flow<List<Played>>

    @Query("SELECT t.artist AS name, COUNT(*) AS count, MAX(t.sha256) AS cover FROM track t JOIN history h ON h.sha256 = t.sha256 WHERE h.playedAt >= :since AND t.artist != '' GROUP BY t.artist ORDER BY count DESC LIMIT 10")
    fun topArtists(since: Long): Flow<List<Group>>

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(t.duration), 0) AS seconds FROM track t JOIN history h ON h.sha256 = t.sha256 WHERE h.playedAt >= :since")
    fun listened(since: Long): Flow<Listened>

    @Query("SELECT t.* FROM track t LEFT JOIN (SELECT sha256, MAX(playedAt) AS latest FROM history GROUP BY sha256) h ON h.sha256 = t.sha256 WHERE t.state = 'DONE' AND COALESCE(h.latest, t.publishedAt) < :before ORDER BY COALESCE(h.latest, 0), t.publishedAt LIMIT 100")
    fun forgotten(before: Long): Flow<List<Track>>

    @Query("SELECT sha256, COUNT(*) AS plays FROM history WHERE playedAt < :before GROUP BY sha256")
    suspend fun playsBefore(before: Long): List<PlayCount>

    // --- lyrics ---
    @Query("SELECT * FROM lyrics WHERE sha256 = :id")
    fun lyrics(id: String): Flow<Lyrics?>

    @Query("SELECT t.* FROM track t LEFT JOIN lyrics l ON l.sha256 = t.sha256 WHERE t.state = 'DONE' AND t.serverId > 0 AND t.lyricsVersion > 0 AND t.lyricsVersion != COALESCE(l.version, 0)")
    suspend fun lyricsWanted(): List<Track>

    @Upsert
    suspend fun saveLyrics(lyrics: Lyrics)

    // --- playlists ---
    @Query("SELECT p.id, p.name, COUNT(t.sha256) AS count FROM playlist p LEFT JOIN playlist_track t ON t.playlistId = p.id GROUP BY p.id ORDER BY p.name COLLATE NOCASE")
    fun playlists(): Flow<List<PlaylistInfo>>

    @Query("SELECT t.* FROM track t JOIN playlist_track p ON p.sha256 = t.sha256 WHERE p.playlistId = :id AND t.state = 'DONE' ORDER BY p.position")
    fun playlist(id: Long): Flow<List<Track>>

    @Insert
    suspend fun createPlaylist(playlist: Playlist): Long

    @Query("UPDATE playlist SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String)

    @Query("UPDATE playlist_track SET position = :position WHERE playlistId = :id AND sha256 = :track")
    suspend fun setPosition(id: Long, track: String, position: Long)

    /** Songs that are not on the phone right now keep their place after the visible ones. */
    @Transaction
    suspend fun reorder(id: Long, tracks: List<String>) {
        val hidden = playlistTracks().filter { it.playlistId == id }.map { it.sha256 } - tracks.toSet()
        (tracks + hidden).forEachIndexed { i, track -> setPosition(id, track, i + 1L) }
    }

    @Query("DELETE FROM playlist WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query("INSERT OR IGNORE INTO playlist_track SELECT :id, :track, COALESCE(MAX(position), 0) + 1 FROM playlist_track WHERE playlistId = :id")
    suspend fun addToPlaylist(id: Long, track: String)

    @Query("DELETE FROM playlist_track WHERE playlistId = :id AND sha256 = :track")
    suspend fun removeFromPlaylist(id: Long, track: String)

    // --- backup ---
    @Query("SELECT sha256 FROM track WHERE favorite ORDER BY sha256")
    suspend fun favorites(): List<String>

    @Query("SELECT * FROM playlist ORDER BY id")
    suspend fun playlistsNow(): List<Playlist>

    @Query("SELECT * FROM playlist_track ORDER BY playlistId, position")
    suspend fun playlistTracks(): List<PlaylistTrack>

    @Transaction
    suspend fun backup(): BackupDto {
        val tracks = playlistTracks().groupBy({ it.playlistId }, { it.sha256 })
        return BackupDto(favorites(), playlistsNow().map { PlaylistDto(it.name.take(200), tracks[it.id].orEmpty()) })
    }

    /** Adds to what is here, never takes away. */
    @Transaction
    suspend fun restore(backup: BackupDto) {
        backup.favorites.chunked(500).forEach { setFavorites(it) }
        val mine = playlistsNow().associate { it.name to it.id }
        backup.playlists.forEach { saved ->
            val known = saved.tracks.chunked(500).flatMap { tracks(it) }.map { it.sha256 }.toSet()
            val id = mine[saved.name] ?: createPlaylist(Playlist(name = saved.name))
            saved.tracks.filter { it in known }.forEach { addToPlaylist(id, it) }
        }
    }

    // --- synchronisation ---
    @Query("SELECT * FROM sync_state WHERE id = 0")
    fun syncStateFlow(): Flow<SyncState?>

    @Query("SELECT * FROM sync_state WHERE id = 0")
    suspend fun syncState(): SyncState?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSyncState(state: SyncState)

    @Upsert(entity = Track::class)
    suspend fun upsert(tracks: List<TrackMeta>)

    @Query("DELETE FROM track WHERE state NOT IN ('DONE', 'REMOVED') AND (removedOnServer OR serverId = 0)")
    suspend fun dropUnavailable()

    @Query("UPDATE track SET serverId = 0, acknowledged = 0")
    suspend fun detachFromServer()

    /** Applies one page of changes together with the cursor that covers it. */
    @Transaction
    suspend fun applyPage(state: SyncState, tracks: List<TrackMeta>, newEpoch: Boolean, hold: Boolean = false) {
        if (newEpoch) detachFromServer()
        val ids = tracks.map { it.sha256 }
        val unseen = if (hold) ids.toSet() - tracks(ids).map { it.sha256 }.toSet() else emptySet()
        tracks.forEach { upsert(listOf(it)) } // in feed order: a file may be deleted and published again
        unseen.forEach { setState(it, TrackState.HELD) }
        saveSyncState(state)
    }

    @Query("UPDATE track SET state = 'HELD', attempts = 0, error = NULL WHERE state IN ('PENDING', 'FAILED')")
    suspend fun holdPending()

    @Query("UPDATE track SET state = 'PENDING' WHERE state = 'HELD'")
    suspend fun releaseHeld()

    @Query("SELECT * FROM track WHERE state = 'PENDING' ORDER BY publishedAt DESC, serverId DESC")
    suspend fun pendingNow(): List<Track>

    @Query("SELECT * FROM track WHERE state = 'DONE'")
    suspend fun doneNow(): List<Track>

    @Query("SELECT * FROM track WHERE state = 'DONE' AND NOT acknowledged AND serverId > 0 LIMIT 200")
    suspend fun unacknowledged(): List<Track>

    @Query("UPDATE track SET acknowledged = 1 WHERE sha256 IN (:ids)")
    suspend fun markAcknowledged(ids: List<String>)

    @Query("UPDATE track SET state = :state, attempts = :attempts, error = :error WHERE sha256 = :id")
    suspend fun setState(id: String, state: TrackState, attempts: Int = 0, error: String? = null)

    @Query("UPDATE track SET state = 'PENDING', attempts = 0, error = NULL WHERE state = 'FAILED'")
    suspend fun retryFailed()
}

/** The first version threw away what the server said about lyrics, so the change feed is read once more. */
class ToLyrics : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) = db.execSQL("UPDATE sync_state SET cursor = 0")
}

@Database(
    entities = [Track::class, Playlist::class, PlaylistTrack::class, History::class, SyncState::class, Lyrics::class],
    version = 2, autoMigrations = [AutoMigration(1, 2, ToLyrics::class)],
)
abstract class MusicDb : RoomDatabase() {
    abstract fun dao(): MusicDao
}
