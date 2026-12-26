package uz.mymusic.app

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.hilt.work.HiltWorkerFactory
import androidx.room.Room
import androidx.work.Configuration
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.MusicDb
import uz.mymusic.app.sync.Scheduler
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@HiltAndroidApp
class MyMusicApp : Application(), Configuration.Provider {
    @Inject lateinit var workers: HiltWorkerFactory
    @Inject lateinit var scheduler: Scheduler

    override val workManagerConfiguration get() = Configuration.Builder().setWorkerFactory(workers).build()

    override fun onCreate() {
        super.onCreate()
        CoroutineScope(Dispatchers.Default).launch { scheduler.schedulePeriodic() }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    // No destructive fallback on purpose: a schema change must come with a migration.
    @Provides @Singleton
    fun db(@ApplicationContext context: Context) = Room.databaseBuilder(context, MusicDb::class.java, "music.db").build()

    @Provides
    fun dao(db: MusicDb) = db.dao()

    @Provides @Singleton
    fun files(@ApplicationContext context: Context) = Files(context.filesDir)

    @Provides @Singleton
    fun preferences(@ApplicationContext context: Context) =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("settings") }

    @Provides @Singleton
    fun http() = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
}
