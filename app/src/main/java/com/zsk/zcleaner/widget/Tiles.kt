package com.zsk.zcleaner.widget

import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.work.WorkManager
import androidx.work.await
import com.zsk.zcleaner.graph
import com.zsk.zcleaner.ui.bytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

abstract class ZTile : TileService() {
    protected val scope = CoroutineScope(Dispatchers.Main)

    protected fun show(text: String, active: Boolean = false) {
        val tile = qsTile ?: return
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = text
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    protected fun open(screen: String?) {
        val intent = openApp(this, screen)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(intent)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

class CleanTile : ZTile() {
    override fun onStartListening() {
        scope.launch {
            val safe = graph.store.settings.first().safeBytes
            show(if (safe > 0) "${bytes(safe)} can go" else if (safe == 0L) "All clean" else "Tap to clean")
        }
    }

    override fun onClick() {
        if (!graph.hasFiles) return open(null)
        show("Cleaning", active = true)
        scope.launch {
            quickClean(this@CleanTile).await()
            WorkManager.getInstance(this@CleanTile).getWorkInfosForUniqueWorkFlow("quick").first { all -> all.all { it.state.isFinished } }
            onStartListening()
        }
    }
}

class MemoryTile : ZTile() {
    override fun onStartListening() = show("${graph.apps.memory().percent}% in use")

    override fun onClick() {
        scope.launch {
            graph.ready.join()
            if (!graph.access.elevated) return@launch open("memory")
            show("Closing idle apps", active = true)
            quickClose(this@MemoryTile).await()
            WorkManager.getInstance(this@MemoryTile).getWorkInfosForUniqueWorkFlow("close").first { all -> all.all { it.state.isFinished } }
            onStartListening()
        }
    }
}
