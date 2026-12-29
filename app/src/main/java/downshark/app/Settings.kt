package downshark.app

import android.content.Context
import downshark.engine.Options
import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

class Settings(context: Context) {
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val kinds = HashMap<String, kotlin.reflect.KClass<*>>()

    var maxActive by int(3)
    var connections by int(16)
    var globalLimitKb by int(0)
    var wifiOnly by bool(false)
    var home by text("https://www.google.com/")
    var search by text("https://www.google.com/search?q=")
    var bypass by bool(true)

    var folder by text("")
    var categories by bool(false)
    var duplicates by text(Duplicates.NUMBER.name)

    var retries by int(5)
    var autoRetries by int(0)
    var autoRetryMinutes by int(5)
    var autoRetryAlways by bool(false)
    var clipboard by bool(true)
    var lastClip by int(0)
    var scheduleOn by bool(false)
    var scheduleFrom by int(1 * 60)
    var scheduleTo by int(6 * 60)
    var scheduleDays by int(127)
    var onlyCharging by bool(false)
    var minBattery by int(0)

    var torrentUploadKb by int(0)
    var torrentPort by int(6881)
    var torrentPeers by int(200)
    var torrentDiscovery by bool(true)
    var torrentMapping by bool(true)
    var torrentTrackers by text("")
    var seedPercent by int(0)

    var proxyType by text("")
    var proxyHost by text("")
    var proxyPort by int(0)
    var proxyUser by text("")
    var proxyPassword by text("")

    var theme by text("")
    var accent by text(Palette.MAIN)
    var darkPages by bool(false)
    var language by text("")
    var skipEditor by bool(false)
    var autoUpdate by bool(true)
    var removeFinished by bool(false)
    var keepScreenOn by bool(false)
    var capture by bool(true)
    var proxyOn by bool(true)
    var notifyDone by bool(true)
    var notifyFailed by bool(true)

    var adBlock by bool(true)
    var adListUrl by text("")
    var addressAtBottom by bool(false)
    var saveHistory by bool(true)
    var clearOnExit by bool(false)
    var thirdPartyCookies by bool(true)
    var currentTab by int(-1)
    var popups by bool(false)
    var secureIncognito by bool(true)

    var dns by text("")
    var dnsAddress by text("")
    var lockPasswords by bool(false)

    fun defaults() = Options(connections = connections, wifiOnly = wifiOnly, maxRetries = retries, seedPercent = seedPercent)

    private fun int(default: Int) = PropertyDelegateProvider<Any?, ReadWriteProperty<Any?, Int>> { _, p -> kinds[p.name] = Int::class; object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = prefs.getInt(property.name, default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) = prefs.edit().putInt(property.name, value).apply()
    } }
    private fun bool(default: Boolean) = PropertyDelegateProvider<Any?, ReadWriteProperty<Any?, Boolean>> { _, p -> kinds[p.name] = Boolean::class; object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = prefs.getBoolean(property.name, default)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) = prefs.edit().putBoolean(property.name, value).apply()
    } }
    private fun text(default: String) = PropertyDelegateProvider<Any?, ReadWriteProperty<Any?, String>> { _, p -> kinds[p.name] = String::class; object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = prefs.getString(property.name, null) ?: default
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) = prefs.edit().putString(property.name, value).apply()
    } }
}

enum class Duplicates(val label: String) { NUMBER("Keep both, add a number"), OVERWRITE("Replace the old file"), SKIP("Do not save the new file") }
