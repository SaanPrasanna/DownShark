package downshark.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import downshark.engine.Snapshot
import downshark.engine.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class Alerts(private val app: App) {
    private val manager = app.getSystemService(NotificationManager::class.java)

    fun watch() {
        manager.createNotificationChannel(NotificationChannel(DONE, t("Finished downloads"), NotificationManager.IMPORTANCE_DEFAULT).apply { enableVibration(true) })
        manager.createNotificationChannel(NotificationChannel(FAILED, t("Failed downloads"), NotificationManager.IMPORTANCE_DEFAULT).apply { enableVibration(true) })
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            app.downloads.loaded.join()
            var before = emptyMap<String, Status>()
            app.downloads.downloads.collect { list ->
                for (d in list) {
                    val old = before[d.id] ?: continue
                    if (old !in RUNNING || d.status == old) continue
                    if ((d.status == Status.COMPLETED && old != Status.SEEDING || d.status == Status.SEEDING) && app.settings.notifyDone) show(d, DONE)
                    if (d.status == Status.FAILED && app.settings.notifyFailed) show(d, FAILED)
                }
                before = list.associate { it.id to it.status }
            }
        }
    }

    private fun show(d: Snapshot, channel: String) {
        val done = channel == DONE
        val intent = if (done && d.output.isNotEmpty()) Uri.parse(d.output).let { uri ->
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, app.contentResolver.getType(uri) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }.takeIf { it.resolveActivity(app.packageManager) != null } ?: list() else list()
        manager.notify(d.id, 2, Notification.Builder(app, channel).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(d.fileName).setContentText(if (done) "${t("Saved")}  ·  ${bytes(d.downloaded)}" else t(d.error))
            .setAutoCancel(true).setGroup(channel).setContentIntent(PendingIntent.getActivity(app, d.id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }

    private fun list() = Intent(app, MainActivity::class.java).setAction(MainActivity.SHOW_DOWNLOADS)

    companion object {
        private const val DONE = "done"
        private const val FAILED = "failed"
        private val RUNNING = setOf(Status.QUEUED, Status.RUNNING, Status.FINISHING)
        fun openSettings(context: Context) = context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
}
