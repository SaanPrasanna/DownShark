package downshark.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import downshark.engine.Schedule
import downshark.engine.Snapshot
import downshark.engine.Status
import java.time.LocalDateTime
import java.time.ZoneId

class Conditions(private val app: App) {
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private var last: String? = null

    init {
        app.registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = update() }, IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(Intent.ACTION_BATTERY_CHANGED); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
    }

    @Synchronized fun update() {
        val reason = reason(app)
        if (reason != last) { last = reason; app.downloads.setHold(reason) }
        val s = app.settings
        if (s.scheduleOn) schedule(s).nextOpen(LocalDateTime.now())?.let { alarm(it.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), SCHEDULE) } else alarms.cancel(intent(SCHEDULE))
    }

    fun sleepUntilNeeded(active: List<Snapshot>): Boolean {
        if (active.any { it.status != Status.QUEUED } || !exact()) return false
        val s = app.settings
        val closed = s.scheduleOn && !schedule(s).isOpen(LocalDateTime.now())
        val opens = if (closed) schedule(s).nextOpen(LocalDateTime.now())?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE else 0
        val next = active.minOf { maxOf(it.options.startAt, it.retryAt, if (it.options.ignoreHold) 0 else opens) }
        if (next < System.currentTimeMillis() + 120_000) return false
        if (next != Long.MAX_VALUE) alarm(next, NEXT)
        return true
    }

    fun exact() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    private fun alarm(at: Long, code: Int) =
        if (exact()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(code)) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(code))

    private fun intent(code: Int) = PendingIntent.getBroadcast(app, code, Intent(app, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    companion object {
        private const val SCHEDULE = 10
        private const val NEXT = 11
        fun schedule(s: Settings) = Schedule(s.scheduleFrom, s.scheduleTo, s.scheduleDays)
        fun clock(minutes: Int) = "%d:%02d".format(minutes / 60, minutes % 60)

        fun reason(app: App): String {
            val s = app.settings
            if (s.scheduleOn && !schedule(s).isOpen(LocalDateTime.now())) return "Waiting for ${clock(s.scheduleFrom)}"
            if (!s.onlyCharging && s.minBattery == 0) return ""
            val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return ""
            val charging = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val percent = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            return if (charging) "" else if (s.onlyCharging) "Waiting for the charger" else if (percent < s.minBattery) "Battery below ${s.minBattery}%" else ""
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        val pending = goAsync()
        app.downloads.loaded.invokeOnCompletion {
            try {
                app.conditions.update()
                if (app.downloads.downloads.value.any { it.status in DownloadService.ACTIVE }) DownloadService.start(context)
            } catch (e: Exception) { android.util.Log.w("DownShark", "Could not continue downloads", e) } finally { pending.finish() }
        }
    }
}
