package downshark.app

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import downshark.engine.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class PauseTile : TileService() {
    private val app get() = application as App
    private var job: Job? = null

    override fun onStartListening() {
        job = CoroutineScope(Dispatchers.Main).launch {
            app.downloads.downloads.collect { list ->
                val active = list.count { it.status in ACTIVE }
                val paused = list.count { it.status == Status.PAUSED }
                qsTile?.apply {
                    state = if (active > 0) Tile.STATE_ACTIVE else if (paused > 0) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
                    label = "DownShark"
                    subtitle = t(if (active > 0) "$active active" else if (paused > 0) "$paused paused" else "No downloads")
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() { job?.cancel() }

    override fun onClick() {
        if (app.downloads.downloads.value.any { it.status in ACTIVE }) app.downloads.pauseAll()
        else { app.downloads.resumeAll(); try { DownloadService.start(this) } catch (e: IllegalStateException) { android.util.Log.w("DownShark", "Could not start the service", e) } }
    }

    private companion object { val ACTIVE = setOf(Status.QUEUED, Status.RUNNING, Status.FINISHING) }
}
