package app.setmusicplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import app.setmusicplayer.App
import app.setmusicplayer.R
import app.setmusicplayer.playback.PlaybackService
import app.setmusicplayer.playback.SessionContract
import app.setmusicplayer.ui.MainActivity

/** What the widget shows: the song playing or played last, or nothing yet. */
data class WidgetState(val songId: String?, val title: String, val artist: String, val playing: Boolean) {
    companion object {
        val EMPTY = WidgetState(null, "", "", playing = false)
    }
}

/**
 * The home-screen widget (docs/UI.md §5). [PlaybackService] calls [show] whenever
 * the song or play/pause changes; with the service gone, the widget shows the song
 * played last from `settings.json`. The buttons reach the service through a
 * short-lived MediaController ([SessionContract.WIDGET_BUTTON]).
 */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        show(context, shown ?: lastPlayed(context), force = true)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val button = intent.getStringExtra(EXTRA_BUTTON)
        if (intent.action == ACTION_BUTTON && button != null) press(context, button) else super.onReceive(context, intent)
    }

    /** Sends [button] to the playback service, starting it if needed. */
    private fun press(context: Context, button: String) {
        val pending = goAsync()
        val app = context.applicationContext
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        val main = ContextCompat.getMainExecutor(app)
        future.addListener({
            val controller = runCatching { future.get() }.getOrNull()
            if (controller == null) {
                pending.finish()
                return@addListener
            }
            controller.sendCustomCommand(
                SessionCommand(SessionContract.WIDGET_BUTTON, Bundle.EMPTY),
                bundleOf(SessionContract.ARG_BUTTON to button),
            ).addListener({
                controller.release()
                pending.finish()
            }, main)
        }, main)
    }

    companion object {
        private const val ACTION_BUTTON = "app.setmusicplayer.widget.BUTTON"
        private const val EXTRA_BUTTON = "button"

        /** Cover size in pixels; small, as the system keeps a copy of the views. */
        private const val COVER_PX = 192

        /** What the widgets show now (main thread only). */
        private var shown: WidgetState? = null

        /** Shows [state] on every widget placed. Main thread only. */
        fun show(context: Context, state: WidgetState, force: Boolean = false) {
            if (!force && state == shown) return
            shown = state
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, PlayerWidget::class.java))
            if (ids.isEmpty()) return
            val songId = state.songId
            if (songId == null) {
                manager.updateAppWidget(ids, views(app, state, null))
                return
            }
            // Answers at once when the cover is in memory; otherwise show the icon first.
            var answered = false
            (app as App).container.covers.load(songId, COVER_PX) { cover ->
                answered = true
                if (shown == state) manager.updateAppWidget(ids, views(app, state, cover))
            }
            if (!answered) manager.updateAppWidget(ids, views(app, state, null))
        }

        /** The song played last, as saved; it is not playing (the service is gone). */
        fun lastPlayed(context: Context): WidgetState {
            val last = (context.applicationContext as App).container.settings.value.lastPlayed ?: return WidgetState.EMPTY
            return WidgetState(last.songId, last.title, last.artist, playing = false)
        }

        fun views(context: Context, state: WidgetState, cover: Bitmap?): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_player)
            views.setTextViewText(R.id.widgetTitle, state.title.ifEmpty { context.getString(R.string.widget_nothing_played) })
            views.setTextViewText(R.id.widgetArtist, state.artist)
            if (cover != null) views.setImageViewBitmap(R.id.widgetCover, cover)
            views.setViewVisibility(R.id.widgetCover, if (cover != null) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widgetCoverIcon, if (cover != null) View.GONE else View.VISIBLE)
            views.setImageViewResource(R.id.widgetPlayPause, if (state.playing) R.drawable.ic_pause else R.drawable.ic_play)
            views.setContentDescription(R.id.widgetPlayPause, context.getString(if (state.playing) R.string.pause else R.string.play))

            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widgetBody, open)
            views.setOnClickPendingIntent(R.id.widgetPrevious, buttonIntent(context, SessionContract.BUTTON_PREVIOUS, 1))
            views.setOnClickPendingIntent(R.id.widgetPlayPause, buttonIntent(context, SessionContract.BUTTON_PLAY_PAUSE, 2))
            views.setOnClickPendingIntent(R.id.widgetNext, buttonIntent(context, SessionContract.BUTTON_NEXT, 3))
            return views
        }

        private fun buttonIntent(context: Context, button: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, PlayerWidget::class.java).setAction(ACTION_BUTTON).putExtra(EXTRA_BUTTON, button)
            return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
