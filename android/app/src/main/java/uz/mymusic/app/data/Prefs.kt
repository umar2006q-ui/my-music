package uz.mymusic.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

data class Server(val url: String, val token: String)

enum class Look { DARK, BLACK, LIGHT }

/** `manual`: only the songs the user picks are downloaded. `eq` and `accent` are positions in their lists. */
data class Options(
    val minFreeMb: Int = 1024, val wifiOnly: Boolean = false, val manual: Boolean = false,
    val fade: Boolean = false, val level: Boolean = false, val eq: Int = 0,
    val look: Look = Look.DARK, val accent: Int = 0, val sort: Sort = Sort.NEW, val reversed: Boolean = false,
)

@Serializable
data class SavedQueue(val items: List<String>, val index: Int, val position: Long)

/** AES-GCM with a key that never leaves the Android Keystore. */
open class TokenCipher @Inject constructor() {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    open fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    open fun decrypt(text: String): String? = try {
        val raw = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(MODE)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
        String(cipher.doFinal(raw, 12, raw.size - 12))
    } catch (e: GeneralSecurityException) {
        null // the key is gone: ask to pair again
    }

    private companion object {
        const val ALIAS = "mymusic-token"
        const val MODE = "AES/GCM/NoPadding"
    }
}

@Singleton
class Prefs @Inject constructor(private val store: DataStore<Preferences>, private val cipher: TokenCipher) {
    val server = store.data.map { p ->
        val token = p[TOKEN]?.let(cipher::decrypt)
        p[URL]?.let { url -> token?.let { Server(url, it) } }
    }
    val options = store.data.map {
        Options(
            it[MIN_FREE] ?: 1024, it[WIFI_ONLY] ?: false, it[MANUAL] ?: false, it[FADE] ?: false, it[LEVEL] ?: false, it[EQ] ?: 0,
            Look.entries.getOrElse(it[LOOK] ?: 0) { Look.DARK }, it[ACCENT] ?: 0,
            Sort.entries.getOrElse(it[SORT] ?: 0) { Sort.NEW }, it[REVERSED] ?: false,
        )
    }

    suspend fun setServer(server: Server?) {
        val token = server?.let { cipher.encrypt(it.token) }
        store.edit {
            it.remove(RESTORED)
            it.remove(BACKUP)
            if (server == null) { it.remove(URL); it.remove(TOKEN) } else { it[URL] = server.url; it[TOKEN] = token!! }
        }
    }

    suspend fun setOptions(options: Options) {
        store.edit {
            it[MIN_FREE] = options.minFreeMb; it[WIFI_ONLY] = options.wifiOnly; it[MANUAL] = options.manual
            it[FADE] = options.fade; it[LEVEL] = options.level; it[EQ] = options.eq
            it[LOOK] = options.look.ordinal; it[ACCENT] = options.accent; it[SORT] = options.sort.ordinal; it[REVERSED] = options.reversed
        }
    }

    /** Whether this server's backup was already looked at, and what this phone saved there last. */
    suspend fun restored() = store.data.first()[RESTORED] ?: false
    suspend fun setRestored() { store.edit { it[RESTORED] = true } }
    suspend fun backupHash() = store.data.first()[BACKUP]
    suspend fun setBackupHash(hash: Int) { store.edit { it[BACKUP] = hash } }

    suspend fun saveQueue(queue: SavedQueue) {
        store.edit { it[QUEUE] = Json.encodeToString(queue) }
    }

    suspend fun queue(): SavedQueue? = store.data.first()[QUEUE]?.let { Json.decodeFromString<SavedQueue>(it) }

    suspend fun updateCheckedAt(): Long = store.data.first()[UPDATE_CHECK] ?: 0

    suspend fun setUpdateCheckedAt(time: Long) {
        store.edit { it[UPDATE_CHECK] = time }
    }

    private companion object {
        val URL = stringPreferencesKey("server_url")
        val TOKEN = stringPreferencesKey("token")
        val MIN_FREE = intPreferencesKey("min_free_mb")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val MANUAL = booleanPreferencesKey("manual")
        val FADE = booleanPreferencesKey("fade")
        val LEVEL = booleanPreferencesKey("level")
        val EQ = intPreferencesKey("eq")
        val LOOK = intPreferencesKey("look")
        val ACCENT = intPreferencesKey("accent")
        val SORT = intPreferencesKey("sort")
        val REVERSED = booleanPreferencesKey("reversed")
        val RESTORED = booleanPreferencesKey("restored")
        val BACKUP = intPreferencesKey("backup_hash")
        val QUEUE = stringPreferencesKey("queue")
        val UPDATE_CHECK = longPreferencesKey("update_checked_at")
    }
}
