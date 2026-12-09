package it.farnararo.confluo.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import it.farnararo.confluo.ConfluoApp
import it.farnararo.confluo.model.ChatRoomSummary

object InboxWidgetUpdater {
    @Volatile
    private var lastSnapshot: WidgetSnapshot? = null

    suspend fun update(context: Context, rooms: List<ChatRoomSummary>) {
        val app = context.applicationContext as? ConfluoApp ?: return
        val snapshot = InboxWidgetSnapshotBuilder.build(rooms)
        // La maggior parte dei refresh della lista non cambia le chat non lette: niente scrittura né redraw.
        if (snapshot == lastSnapshot) return
        lastSnapshot = snapshot
        app.sessionStore.saveWidgetSnapshot(snapshot)
        redraw(app)
    }

    /** Svuota il widget (logout, clear cache). */
    suspend fun clear(context: Context) {
        val app = context.applicationContext as? ConfluoApp ?: return
        val empty = WidgetSnapshot()
        lastSnapshot = empty
        app.sessionStore.saveWidgetSnapshot(empty)
        redraw(app)
    }

    private suspend fun redraw(app: ConfluoApp) {
        runCatching {
            InboxGlanceWidget().updateAll(app)
        }.onFailure {
            Log.w("ConfluoWidget", "Failed to update Glance widget", it)
        }
    }
}
