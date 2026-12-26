package uz.mymusic.app.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.mymusic.app.MainActivity
import uz.mymusic.app.R
import uz.mymusic.app.data.Files
import uz.mymusic.app.data.MusicDao
import uz.mymusic.app.data.Prefs
import javax.inject.Inject

/** The home screen widget shows the saved queue's current song, so it works while the player is not running. */
@AndroidEntryPoint
class PlayerWidget : AppWidgetProvider() {
    @Inject lateinit var player: PlayerController
    @Inject lateinit var prefs: Prefs
    @Inject lateinit var dao: MusicDao
    @Inject lateinit var files: Files

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action !in ACTIONS) return
        val pending = goAsync()
        player.whenConnected {
            when (action) { NEXT -> player.next(); PREVIOUS -> player.previous(); else -> player.toggle() }
            pending.finish()
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                refresh(context, prefs, dao, files, player.state.value.isPlaying)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TOGGLE = "uz.mymusic.app.TOGGLE"
        private const val NEXT = "uz.mymusic.app.NEXT"
        private const val PREVIOUS = "uz.mymusic.app.PREVIOUS"
        private val ACTIONS = setOf(TOGGLE, NEXT, PREVIOUS)

        suspend fun refresh(context: Context, prefs: Prefs, dao: MusicDao, files: Files, playing: Boolean) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val name = ComponentName(context, PlayerWidget::class.java)
            if (manager.getAppWidgetIds(name).isEmpty()) return
            val track = prefs.queue()?.let { it.items.getOrNull(it.index) }?.let { dao.tracks(listOf(it)).firstOrNull() }
            val cover = track?.let {
                withContext(Dispatchers.IO) {
                    // A widget may carry only a small picture.
                    BitmapFactory.decodeFile(files.cover(it.sha256).path, BitmapFactory.Options().apply { inSampleSize = 4 })
                }
            }
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.title, track?.title ?: "MY MUSIC")
            views.setTextViewText(R.id.artist, track?.artist ?: "Musiqa tanlang")
            if (cover != null) views.setImageViewBitmap(R.id.cover, cover) else views.setImageViewResource(R.id.cover, R.drawable.ic_note)
            views.setImageViewResource(R.id.toggle, if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            views.setContentDescription(R.id.toggle, if (playing) "Pauza" else "Ijro etish")
            for ((id, action) in listOf(R.id.toggle to TOGGLE, R.id.next to NEXT, R.id.previous to PREVIOUS)) {
                val intent = Intent(context, PlayerWidget::class.java).setAction(action)
                views.setOnClickPendingIntent(id, PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            }
            views.setOnClickPendingIntent(
                R.id.root, PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            manager.updateAppWidget(name, views)
        }
    }
}
