package downshark.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import downshark.engine.Status
import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.webkit.CookieManager
import android.webkit.WebView
import downshark.engine.DownloadManager
import downshark.engine.Http
import downshark.engine.NewDownload
import downshark.engine.ProxySettings
import downshark.engine.TorrentSettings
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.io.File

class App : Application() {
    lateinit var settings: Settings private set
    lateinit var http: Http private set
    lateinit var library: Library private set
    lateinit var icons: Favicons private set
    lateinit var ads: AdBlocker private set
    lateinit var storage: Storage private set
    val scripts by lazy { Userscripts(this) }

    lateinit var downloads: DownloadManager private set
    lateinit var torrentEngine: TorrentEngine private set
    lateinit var conditions: Conditions private set
    val finisher by lazy { MediaFinisher(this, storage) }
    val isPrivate by lazy { getProcessName().endsWith(":incognito") }

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        Language.load(this)
        if (isPrivate) {
            File(dataDir, "app_webview_$PRIVATE").deleteRecursively()
            File(cacheDir, "webview_$PRIVATE").deleteRecursively()
            WebView.setDataDirectorySuffix(PRIVATE)
        }
        icons = Favicons(File(filesDir, "icons"))
        library = Library(this, icons)
        http = Http(
            cookies = { url -> runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull() },
            login = { host -> if (isPrivate) null else library.login(host)?.let { "${it.first}:${it.second}" } },
        )
        applyProxy()
        ads = AdBlocker(this, http, settings)
        if (isPrivate) return
        storage = Storage(this, settings)
        CoroutineScope(Dispatchers.IO).launch { PageFiles.tidy(this@App) }
        torrentEngine = TorrentEngine(File(filesDir, "torrent-engine"), http)
        downloads = DownloadManager(File(filesDir, "downloads"), http, finisher, initialHold = Conditions.reason(this), torrentEngine = torrentEngine::prepare)
        conditions = Conditions(this)
        applySettings()
        watchNetwork()
        Alerts(this).watch()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            downloads.downloads.collect { list ->
                if (settings.removeFinished) list.filter { it.status == Status.COMPLETED }.forEach { d -> launch { delay(3000); downloads.remove(d.id) } }
            }
        }
    }

    fun applySettings() {
        downloads.maxActive = settings.maxActive
        downloads.globalLimiter.bytesPerSecond = settings.globalLimitKb * 1024L
        downloads.autoRetries = settings.autoRetries
        downloads.autoRetryDelayMs = settings.autoRetryMinutes.coerceAtLeast(1) * 60_000L
        downloads.autoRetryAlways = settings.autoRetryAlways
        downloads.torrentSettings = settings.let { s ->
            TorrentSettings(s.torrentUploadKb * 1024L, s.globalLimitKb * 1024L, s.torrentPeers, s.torrentPort.takeIf { it in 0..65535 } ?: 6881, s.torrentDiscovery, s.torrentMapping, s.torrentTrackers.split(Regex("\\s+")).filter { "://" in it })
        }
        conditions.update()
    }

    fun applyProxy() {
        val s = settings
        val proxy = if (!s.proxyOn || s.proxyType.isEmpty() || s.proxyHost.isBlank() || s.proxyPort !in 1..65535) null
            else ProxySettings(s.proxyHost.trim(), s.proxyPort, s.proxyType == "socks", s.proxyUser, Vault.open(s.proxyPassword).orEmpty())
        val names = if (proxy == null) DnsChoice.use(s.dns, s.dnsAddress) else { DnsChoice.use("", ""); null }
        http.resolver = names?.first
        val changed = http.proxy != proxy
        http.proxy = proxy
        if (changed && ::downloads.isInitialized) downloads.proxyChanged()
        Authenticator.setDefault(proxy?.takeIf { it.socks && it.user.isNotEmpty() }?.let { p ->
            object : Authenticator() { override fun getPasswordAuthentication() = if (requestingHost == p.host) PasswordAuthentication(p.user, p.password.toCharArray()) else null }
        })
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val run = java.util.concurrent.Executor { it.run() }
        if (names != null) ProxyController.getInstance().setProxyOverride(ProxyConfig.Builder().addProxyRule("http://127.0.0.1:${names.second}").build(), run) {}
        else if (proxy == null) ProxyController.getInstance().clearProxyOverride(run) {}
        else ProxyController.getInstance().setProxyOverride(ProxyConfig.Builder().addProxyRule((if (proxy.socks) "socks5://" else "http://") + proxy.host + ":" + proxy.port).build(), run) {}
    }

    fun start(new: NewDownload) = DownloadService.add(this, new)

    private fun watchNetwork() {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        downloads.setNetwork(online = connectivity.activeNetwork != null, unmetered = !connectivity.isActiveNetworkMetered)
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                report(true, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            override fun onLost(network: Network) = report(false, false)

            private var last: Pair<Boolean, Boolean>? = null
            private fun report(online: Boolean, unmetered: Boolean) {
                if (last == online to unmetered) return
                last = online to unmetered
                downloads.setNetwork(online, unmetered)
            }
        })
    }

    private companion object { const val PRIVATE = "incognito" }
}
