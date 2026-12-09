package it.farnararo.confluo.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import it.farnararo.confluo.ConfluoApp
import it.farnararo.confluo.model.ChatRoomSummary

object InboxWidgetUpdater {
    suspend fun update(context: Context, rooms: List<ChatRoomSummary>) {
        val app = context.applicationContext as? ConfluoApp ?: return
        val snapshot = InboxWidgetSnapshotBuilder.build(rooms)
        app.sessionStore.saveWidgetSnapshot(snapshot)
        runCatching {
            InboxGlanceWidget().updateAll(app)
        }.onFailure {
            Log.w("ConfluoWidget", "Failed to update Glance widget", it)
        }
    }
}
