package betterstreaming.app

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.Toast
import betterstreaming.core.PlayerState.Status

private val Context.remote get() = (applicationContext as StreamingApp).remote

private fun Context.tell(text: String?) { if (text != null) Handler(Looper.getMainLooper()).post { Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show() } }

/** Startbildschirm: Pause, zuletzt gesehen, Fernseher wählen. */
class TvWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = manager.updateAppWidget(ids, view(context))

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PRESS) return super.onReceive(context, intent)
        val pending = goAsync()
        context.remote.toggleFromOutside(orLast = true) { context.tell(it); pending?.finish() }
    }

    companion object {
        private const val PRESS = "betterstreaming.WIDGET"

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, TvWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, view(context))
        }

        internal fun view(context: Context): RemoteViews {
            val ui = context.remote.ui.value
            val paused = ui.player.status == Status.PAUSED
            val last = ui.last?.let { ui.titles[it.id] ?: "Letztes Video" }
            return RemoteViews(context.packageName, R.layout.widget).apply {
                setTextViewText(R.id.tv, ui.names.ifEmpty { "Fernseher wählen" })
                setTextViewText(R.id.title, if (ui.playing) ui.title ?: "YouTube" else last?.let { "Zuletzt: $it" } ?: "Gerade läuft nichts")
                setImageViewResource(R.id.button, if (ui.playing && !paused) R.drawable.ic_pause else R.drawable.ic_play)
                setContentDescription(R.id.button, if (!ui.playing) "Zuletzt gesehenes Video am Fernseher abspielen" else if (paused) "Weiter" else "Pause")
                setOnClickPendingIntent(R.id.button, PendingIntent.getBroadcast(context, 1, Intent(context, TvWidget::class.java).setAction(PRESS), PendingIntent.FLAG_IMMUTABLE))
                setOnClickPendingIntent(R.id.texts, pick(context))
            }
        }

        fun pick(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 2, Intent(context, MainActivity::class.java).setAction(MainActivity.PICK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** Schnellkachel: Pause und weiter. */
class PauseTile : TileService() {
    override fun onStartListening() = show()

    override fun onClick() {
        qsTile?.apply { state = Tile.STATE_UNAVAILABLE; updateTile() }
        remote.toggleFromOutside(orLast = false) { tell(it); Handler(Looper.getMainLooper()).post(::show) }
    }

    private fun show() {
        val ui = remote.ui.value
        qsTile?.apply {
            state = if (ui.playing && ui.player.status != Status.PAUSED) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = ui.names
            updateTile()
        }
    }
}

/** Schnellkachel: Geräteauswahl öffnen. */
class PickTile : TileService() {
    override fun onStartListening() { qsTile?.apply { state = Tile.STATE_INACTIVE; subtitle = remote.ui.value.names; updateTile() } }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    override fun onClick() {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(TvWidget.pick(this))
        else startActivityAndCollapse(Intent(this, MainActivity::class.java).setAction(MainActivity.PICK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
