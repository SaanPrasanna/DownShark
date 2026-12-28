package downshark.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import downshark.engine.NewDownload
import downshark.engine.Snapshot
import downshark.engine.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as App
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, t("Downloads"), NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, build("Starting", null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        scope.launch {
            app.downloads.loaded.join()
            launch { while (true) { delay(20_000); app.conditions.update() } }
            var idle = 0
            app.downloads.downloads.collect { list ->
                val active = list.filter { it.status in ACTIVE }
                if (active.isNotEmpty() && app.conditions.sleepUntilNeeded(active)) { stopSelf(); return@collect }
                hold(active.any { it.status != Status.QUEUED })
                if (active.isEmpty()) {
                    if (idle++ > 0) stopSelf() else launch { delay(1500); if (app.downloads.downloads.value.none { it.status in ACTIVE }) stopSelf() }
                } else {
                    idle = 0
                    manager.notify(ID, describe(active))
                    delay(900)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        app.conditions.update()
        when (intent?.action) {
            PAUSE_ALL -> app.downloads.pauseAll()
            ADD -> intent.getStringExtra(ADD)?.let { app.downloads.add(Json.decodeFromString(NewDownload.serializer(), it)) }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) { app.downloads.pauseAll(); stopSelf() }

    override fun onDestroy() { hold(false); scope.cancel(); super.onDestroy() }

    private fun hold(on: Boolean) {
        if (on && wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "downshark:download").apply { acquire(6 * 3_600_000L) }
            @Suppress("DEPRECATION")
            wifiLock = runCatching { applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "downshark:download").apply { acquire() } }.getOrNull()
        } else if (!on) { wakeLock?.takeIf { it.isHeld }?.release(); wakeLock = null; wifiLock?.takeIf { it.isHeld }?.release(); wifiLock = null }
    }

    private fun describe(active: List<Snapshot>): Notification {
        val running = active.filter { it.status != Status.QUEUED }
        val first = running.firstOrNull() ?: return build("${active.size} waiting", null)
        if (running.all { it.status == Status.SEEDING }) return build("Sharing ${running.size} finished torrent" + if (running.size == 1) "" else "s", null, "${bytes(running.sumOf { it.swarm?.uploadSpeed ?: 0 })}/s up")
        val title = if (running.size == 1) first.fileName else "${running.size} downloads"
        val percent = running.mapNotNull { it.fraction }.takeIf { it.isNotEmpty() }?.average()?.times(100)?.toInt()
        return build(title, percent, "${bytes(running.sumOf { it.speed })}/s")
    }

    private fun build(title: String, percent: Int?, text: String = ""): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(MainActivity.SHOW_DOWNLOADS), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(PAUSE_ALL), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle(t(title)).setContentText(t(text))
            .setProgress(100, percent ?: 0, percent == null).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, t("Pause all"), pause).build()).build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 1
        private const val PAUSE_ALL = "downshark.PAUSE_ALL"
        val ACTIVE = setOf(Status.QUEUED, Status.RUNNING, Status.FINISHING, Status.SEEDING)
        private const val ADD = "downshark.ADD"

        fun add(context: Context, new: NewDownload) {
            context.startForegroundService(Intent(context, DownloadService::class.java).setAction(ADD).putExtra(ADD, Json.encodeToString(NewDownload.serializer(), new)))
        }
        fun start(context: Context) { context.startForegroundService(Intent(context, DownloadService::class.java)) }
    }
}
