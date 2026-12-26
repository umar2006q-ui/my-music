package uz.mymusic.app.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import uz.mymusic.app.MainActivity
import uz.mymusic.app.R
import uz.mymusic.app.data.Prefs
import uz.mymusic.app.update.Updater
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val engine: SyncEngine, private val updater: Updater, private val notices: Notices,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        updater.checkDaily()?.let(notices::updateAvailable)
        var foreground = true
        val outcome = engine.sync { step ->
            // Android may refuse a foreground start from the background; then the work simply runs in short windows.
            if (foreground) try {
                setForeground(notices.downloading(step))
            } catch (e: IllegalStateException) {
                foreground = false
            }
        }
        notices.lowStorage(outcome == Outcome.LOW_STORAGE)
        return if (outcome == Outcome.RETRY) Result.retry() else Result.success()
    }
}

@Singleton
class Scheduler @Inject constructor(@ApplicationContext private val context: Context, private val prefs: Prefs) {
    private suspend fun constraints() = Constraints.Builder()
        .setRequiredNetworkType(if (prefs.options.first().wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    suspend fun schedulePeriodic() {
        val work = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(constraints()).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.UPDATE, work)
    }

    suspend fun syncNow() {
        val work = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        // Replacing skips a pending back-off; an interrupted file continues from where it stopped.
        WorkManager.getInstance(context).enqueueUniqueWork("sync-now", ExistingWorkPolicy.REPLACE, work)
    }
}

@Singleton
class Notices @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(NotificationChannel(SYNC, "Yuklab olish", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(ALERT, "Ogohlantirishlar", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun builder(channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_note)
        .setContentIntent(
            PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )

    fun downloading(step: Progress): ForegroundInfo {
        val notification = builder(SYNC).setOngoing(true).setSilent(true)
            .setContentTitle("Musiqa yuklanmoqda, ${step.left} ta qoldi").setContentText(step.title).build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(1, notification)
        }
    }

    fun lowStorage(show: Boolean) {
        if (!show) return manager.cancel(2)
        manager.notify(
            2, builder(ALERT).setOnlyAlertOnce(true).setContentTitle("Telefonda joy kam")
                .setContentText("Yuklash to'xtatildi. Joy ochilsa, o'zi davom etadi.").build(),
        )
    }

    fun updateAvailable(version: String) = manager.notify(
        3, builder(ALERT).setAutoCancel(true).setContentTitle("MY MUSIC $version chiqdi")
            .setContentText("Yangilash uchun ilovani oching.").build(),
    )

    private companion object {
        const val SYNC = "sync"
        const val ALERT = "alert"
    }
}
