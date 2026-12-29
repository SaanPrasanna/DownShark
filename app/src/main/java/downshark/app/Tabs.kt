package downshark.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import androidx.webkit.WebSettingsCompat
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import downshark.engine.Media
import downshark.engine.PageLink
import org.json.JSONObject
import java.io.ByteArrayInputStream

class Prompt(val title: String, val text: String, val yes: String, val no: String = "Cancel", val answer: (Boolean) -> Unit)

class Tab(val id: Long, val sniffer: Sniffer, url: String = "", title: String = "") {
    var url by mutableStateOf(url)
    var title by mutableStateOf(title)
    var progress by mutableFloatStateOf(1f)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var blocked by mutableIntStateOf(0)
    var matches by mutableStateOf("")
    var view: WebView? by mutableStateOf(null)
    var saved: Bundle? = null
    var lastUsed = 0L
    var openedBy: Long = 0
    var bypass: androidx.webkit.ScriptHandler? = null
    @Volatile var page = ""
    val frames: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    var held: Held? = null
    var icon: Bitmap? by mutableStateOf(null)
    val ports = ArrayList<androidx.webkit.JavaScriptReplyProxy>()
    val commands = mutableStateListOf<ScriptCommand>()
    var hiding: androidx.webkit.ScriptHandler? = null
    var scripts: Attached? = null
}

class Held(val from: Tab, val link: String?) { var asking = false }

@SuppressLint("SetJavaScriptEnabled")
class Tabs(private val activity: BrowserActivity, private val private: Boolean) {
    private val app = activity.app
    private val files = PageFiles(activity, activity.work)
    val hidden = Hidden(app)
    private val settings = app.settings
    private val library = app.library
    val all = mutableStateListOf<Tab>()
    var current by mutableStateOf<Tab?>(null)
        private set
    private var nextId = 1L
    private var fullscreen: Pair<View, WebChromeClient.CustomViewCallback>? = null
    @Volatile private var adsAllowed = library.hostsWith(ADS)
    private val refused = HashSet<String>()
    private val wanted = HashSet<String>()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    fun restore() {
        if (!private) library.tabs().forEach { all += Tab(nextId++, Sniffer(app.http), it.url, it.title) }
        (all.getOrNull(settings.currentTab) ?: all.lastOrNull())?.let(::select)
    }

    fun open(url: String, background: Boolean = false, from: Tab? = null): Tab {
        val tab = Tab(nextId++, Sniffer(app.http), url).apply { openedBy = from?.id ?: 0 }
        val at = from?.let { all.indexOf(it) + 1 } ?: all.size
        all.add(at, tab)
        if (background) persist() else select(tab)
        return tab
    }

    fun select(tab: Tab) {
        current?.takeIf { it !== tab }?.view?.onPause()
        tab.lastUsed = System.nanoTime()
        current = tab
        app.ads.prepare()
        val existing = tab.view
        if (existing == null) {
            val view = create(tab)
            tab.view = view
            val state = tab.saved
            if (state == null || view.restoreState(state) == null) if (tab.url.isNotEmpty()) load(tab, tab.url)
            tab.saved = null
        } else existing.onResume()
        all.filter { it.view != null && it !== tab }.sortedByDescending { it.lastUsed }.drop(MAX_LIVE - 1).forEach(::unload)
        persist()
    }

    private fun unload(tab: Tab) { tab.saved = Bundle().also { tab.view?.saveState(it) }; destroy(tab) }
    private fun destroy(tab: Tab) { tab.view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }; tab.view = null; tab.bypass = null; tab.hiding = null; tab.scripts = null; tab.ports.clear(); tab.commands.clear(); tab.held = null }

    fun close(tab: Tab) {
        val index = all.indexOf(tab)
        if (index < 0) return
        all.remove(tab); destroy(tab); tab.sniffer.clear()
        if (current === tab) {
            current = null
            (all.firstOrNull { it.id == tab.openedBy } ?: all.getOrNull(index - 1) ?: all.getOrNull(index))?.let(::select)
        }
        if (all.isEmpty()) activity.lastTabClosed()
        persist()
    }

    fun closeAll() { val old = all.toList(); all.clear(); current = null; old.forEach { destroy(it); it.sniffer.clear() }; persist(); activity.lastTabClosed() }

    fun persist() {
        if (private) return
        val kept = all.filter { it.url.isNotEmpty() }
        library.saveTabs(kept.map { SavedTab(it.url, it.title) })
        settings.currentTab = kept.indexOf(current)
    }

    fun go(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            text.startsWith("magnet:") -> { current?.let { activity.check(text, it.sniffer) }; return }
            Regex("\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?").matches(text) -> "http://$text"
            ' ' !in text && (Regex("[^/]+\\.[a-zA-Z0-9-]{2,}(:\\d+)?(/.*)?").matches(text) || text.startsWith("localhost")) -> "https://$text"
            else -> settings.search + Uri.encode(text)
        }
        val load = { current?.let { load(it, url) } ?: open(url); Unit }
        if (!private && downshark.engine.Userscript.isLink(url)) (activity as? MainActivity)?.offerScript(url, load) else load()
    }

    private fun load(tab: Tab, url: String) { tab.url = url; tab.view?.let { applySite(it, url); it.loadUrl(url) } }

    fun reload() { current?.let { t -> t.sniffer.clear(); t.view?.let { applySite(it, t.url); it.reload() } } }

    fun pageLinks(done: (List<PageLink>) -> Unit) {
        val tab = current ?: return
        tab.view?.evaluateJavascript(LINKS) { json ->
            done(runCatching {
                val a = org.json.JSONArray(json)
                (0 until a.length()).map { i -> a.getJSONArray(i).let { PageLink(it.getString(0), it.getString(1), tab.url) } }.filter { it.url.startsWith("http") || it.url.startsWith("magnet:") }.distinctBy { it.url }
            }.getOrDefault(emptyList()))
        }
    }

    fun setDesktop(tab: Tab, on: Boolean) {
        tab.desktop = on
        tab.view?.let { applyAgent(it, on); it.reload() }
        tab.sniffer.userAgent = tab.view?.settings?.userAgentString.orEmpty()
    }

    fun adsBlockedOn(url: String) = settings.adBlock && Media.host(url) !in adsAllowed
    fun setAdsBlocked(url: String, on: Boolean) { library.setSite(url, ADS, if (on) null else "allow"); adsAllowed = library.hostsWith(ADS); reload() }
    fun scriptsOn(url: String) = library.site(url, SCRIPTS) != "block"
    fun setScripts(url: String, on: Boolean) { library.setSite(url, SCRIPTS, if (on) null else "block"); reload() }

    fun applyBypass() {
        all.forEach { tab ->
            val view = tab.view ?: return@forEach
            if (settings.bypass) { if (tab.bypass == null) tab.bypass = Bypass.attach(view) } else { tab.bypass?.remove(); tab.bypass = null }
        }
        reload()
    }

    fun applyScripts() {
        all.forEach { tab -> tab.view?.let { view -> tab.scripts?.let { app.scripts.detach(view, it) }; tab.scripts = app.scripts.attach(view, tab, activity); tab.commands.clear() } }
        reload()
    }

    private fun applyHidden() = all.forEach { tab -> tab.view?.let { view -> tab.hiding?.remove(); tab.hiding = hidden.attach(view) } }
    fun hide(tab: Tab, selector: String) {
        hidden.set(tab.url, (hidden.on(tab.url) + selector).distinct())
        applyHidden()
        tab.view?.evaluateJavascript("document.querySelectorAll(${JSONObject.quote(selector)}).forEach(function(e){e.style.setProperty('display','none','important')})", null)
    }
    fun showAgain(tab: Tab, kept: List<String>) { hidden.set(tab.url, kept); applyHidden(); if (tab === current) reload() }

    fun destroyAll() = all.forEach(::destroy)

    fun back(): Boolean {
        if (exitFullscreen()) return true
        val tab = current ?: return false
        if (tab.canGoBack) { tab.view?.goBack(); return true }
        if (tab.openedBy != 0L && all.size > 1) { close(tab); return true }
        return false
    }

    private fun exitFullscreen(): Boolean {
        val (view, callback) = fullscreen ?: return false
        (activity.window.decorView as FrameLayout).removeView(view)
        fullscreen = null
        callback.onCustomViewHidden()
        return true
    }

    private fun applySite(view: WebView, url: String) { val on = scriptsOn(url); if (view.settings.javaScriptEnabled != on) view.settings.javaScriptEnabled = on }

    private fun applyAgent(view: WebView, desktop: Boolean) {
        view.settings.userAgentString = null
        val normal = view.settings.userAgentString
        view.settings.userAgentString = if (desktop) normal.replace(Regex("\\(Linux;[^)]*\\)"), "(X11; Linux x86_64)").replace(" Mobile", "").replace(Regex(" Version/[\\d.]+"), "")
            else normal.replace("; wv", "").replace(Regex(" Version/[\\d.]+"), "")
    }

    @Suppress("DEPRECATION") private val iconsOn by lazy { runCatching { android.webkit.WebIconDatabase.getInstance().open("") } }

    private fun create(tab: Tab) = WebView(activity).apply {
        iconsOn
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.allowFileAccess = false
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, this@Tabs.settings.darkPages)
        settings.allowContentAccess = false
        settings.setSupportMultipleWindows(true)
        applyAgent(this, tab.desktop)
        tab.sniffer.userAgent = settings.userAgentString
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, this@Tabs.settings.thirdPartyCookies && !private)
        setDownloadListener { url, _, _, _, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                files.save(url, listOfNotNull(tab, all.firstOrNull { it.id == tab.openedBy }), tab.page.ifEmpty { all.firstOrNull { it.id == tab.openedBy }?.page.orEmpty() })
                if (tab.held != null) later { settle(tab, null, false) } else if (tab.openedBy != 0L && copyBackForwardList().size == 0) later { close(tab) }
                return@setDownloadListener
            }
            tab.sniffer.navigationBecameDownload()
            if (tab.openedBy != 0L && !canGoBack() && copyBackForwardList().size == 0) close(tab)
            else if (tab.url == url || copyBackForwardList().size == 0) { tab.url = copyBackForwardList().currentItem?.url.orEmpty().takeIf { it != url }.orEmpty(); persist() }
            activity.check(url, tab.sniffer)
        }
        setFindListener { active, count, _ -> tab.matches = if (count == 0) "0" else "${active + 1}/$count" }
        setOnLongClickListener {
            val hit = hitTestResult
            val link = hit.extra
            when (hit.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> { activity.linkMenu = LinkMenu(link.orEmpty(), null); true }
                WebView.HitTestResult.IMAGE_TYPE -> { activity.linkMenu = LinkMenu(null, link); true }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    requestFocusNodeHref(android.os.Handler(android.os.Looper.getMainLooper()) { m -> activity.linkMenu = LinkMenu(m.data.getString("url"), link); true }.obtainMessage()); true
                }
                else -> false
            }
        }
        webViewClient = Client(tab)
        webChromeClient = Chrome(tab)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addWebMessageListener(this, "downshark", setOf("*")) { _, message, _, _, _ ->
                runCatching { JSONObject(message.data!!).let { tab.sniffer.offer(it.getString("u"), contentType = it.optString("t")) } }
            }
            WebViewCompat.addDocumentStartJavaScript(this, Sniffer.SCRIPT, setOf("*"))
        }
        app.ads.attach(this, { adsBlockedOn(tab.page) }, { tab.page })
        Bypass.listen(this, app.http)
        if (this@Tabs.settings.bypass) tab.bypass = Bypass.attach(this)
        files.attach(this, tab)
        tab.hiding = hidden.attach(this)
        app.scripts.open(this)
        tab.scripts = app.scripts.attach(this, tab, activity)
    }

    private fun settle(child: Tab, url: String?, open: Boolean) {
        val held = child.held ?: return
        child.held = null
        if (!open) { destroy(child); return }
        val at = all.indexOf(held.from)
        if (at < 0) { destroy(child); return }
        all.add(at + 1, child)
        select(child)
        if (url != null) child.view?.loadUrl(url)
    }

    private fun judge(child: Tab, url: String) {
        val held = child.held ?: return
        val from = held.from.page
        val site = downshark.engine.Site.ofUrl(from).domain; val target = downshark.engine.Site.ofUrl(url)
        val ad = app.ads.blocksPage(url, from)
        when {
            ad || site in refused && target.domain != site && !fits(held.link, url) -> { held.from.blocked++; settle(child, url, false); activity.toast("Ad pop-up blocked") }
            target.domain == site || fits(held.link, url) || target.names.any { it in SIGN_IN } -> settle(child, url, true)
            else -> { held.asking = true; activity.ask(Prompt("Open a new tab?", "$site wants to open ${target.host}. Pages often do this to show ads.", "Open", "Block") { ok -> if (!ok) { refused += site; held.from.blocked++ }; settle(child, url, ok) }) }
        }
    }
    private fun later(action: () -> Unit) { handler.post(action) }
    private fun fits(link: String?, url: String) = link != null && link.startsWith("http") && downshark.engine.Site.ofUrl(link).domain == downshark.engine.Site.ofUrl(url).domain

    private inner class Client(private val tab: Tab) : WebViewClient() {
        private var page by tab::page
        private var judged = ""

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (request.isForMainFrame) { page = url; tab.frames.clear(); tab.sniffer.navigating(url); view.post { tab.commands.clear(); if (tab.ports.size > 30) tab.ports.subList(0, tab.ports.size - 30).clear() }; return null }
            if (adsBlockedOn(page)) {
                val load = AdBlocker.loadOf(request)
                val from = request.requestHeaders["Referer"]?.takeIf { it.startsWith("http") && Media.host(it) in tab.frames } ?: page
                app.ads.check(url, load, page, from, request.method, request.requestHeaders["Origin"])?.let { answer -> view.post { tab.blocked++ }; return answer }
                if (load == downshark.engine.Load.FRAME) Media.host(url).let { if (it != Media.host(page)) tab.frames += it }
            }
            if (request.method == "GET" && settings.capture) tab.sniffer.offer(url, request.requestHeaders.orEmpty())
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (request.url.scheme in setOf("http", "https", "about", "data", "blob")) {
                if (!request.isForMainFrame) return false
                val web = request.url.scheme!!.startsWith("http")
                if (tab.held != null) { if (!web) return false; if (judged != url) { judged = url; later { judge(tab, url) } }; return true }
                if (web && !private && url !in wanted && downshark.engine.Userscript.isLink(url)) { (activity as? MainActivity)?.offerScript(url) { wanted += url; view.loadUrl(url) }; return true }
                if (web && page.startsWith("http")) {
                    if (settings.bypass) app.ads.skip(url, page)?.let { real -> val from = page; later { if (tab.view === view) view.loadUrl(real, mapOf("Referer" to from)) }; return true }
                    if (adsBlockedOn(page) && url !in wanted && app.ads.blocksPage(url, page)) {
                        tab.blocked++
                        activity.ask(Prompt("Ad page blocked", "This page tried to open ${request.url.host}, which is on the block list.", "Open anyway", "Stay here") { ok -> if (ok) { wanted += url; view.loadUrl(url) } })
                        return true
                    }
                }
                applySite(view, url)
                return false
            }
            if (request.isForMainFrame && request.hasGesture()) { if (url.startsWith("magnet:")) activity.check(url, tab.sniffer) else activity.openExternal(url) }
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (tab.held != null) { if (url.startsWith("http") && judged != url) { judged = url; later { view.stopLoading(); judge(tab, url) } }; return }
            if (Media.host(url) != Media.host(tab.url)) tab.icon = null
            page = url; tab.url = url; tab.blocked = 0; tab.sniffer.pageShown(url); if (tab.id == current?.id) persist()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            tab.url = url; tab.canGoBack = view.canGoBack(); tab.canGoForward = view.canGoForward()
            tab.sniffer.pageShown(url)
            if (!private && !isReload && settings.saveHistory) library.visited(url, "")
        }

        private var triedLogin = ""

        override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String?) {
            val proxy = app.http.proxy
            if (proxy != null && proxy.user.isNotEmpty() && host.substringBefore(':') == proxy.host) { handler.proceed(proxy.user, proxy.password); return }
            val saved = if (private) null else library.login(host)
            if (saved != null && triedLogin != page) { triedLogin = page; handler.proceed(saved.first, saved.second); return }
            activity.login = LoginRequest(host) { user, password, keep ->
                if (user == null) handler.cancel() else { if (keep) library.saveLogin(host, user, password); handler.proceed(user, password) }
            }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            destroy(tab)
            if (current === tab) { activity.toast("The page crashed and was closed. Open the tab again to reload it."); current = null; all.firstOrNull { it !== tab }?.let(::select) }
            return true
        }
    }

    private inner class Chrome(private val tab: Tab) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) { tab.progress = newProgress / 100f }

        override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
            val url = view.url ?: return
            if (icon == null || !url.startsWith("http")) return
            tab.icon = icon
            if (!private && settings.saveHistory) app.icons.save(url, icon)
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            tab.title = title.orEmpty()
            tab.sniffer.title = title.orEmpty().takeUnless { it.startsWith("http") || view.url.orEmpty().contains(it) }.orEmpty()
            if (!private && settings.saveHistory && tab.title.isNotEmpty()) view.url?.let { library.titled(it, tab.title) }
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            if (!isUserGesture && !settings.popups) { activity.toast("Pop-up blocked"); return false }
            val child = Tab(nextId++, Sniffer(app.http)).apply { openedBy = tab.id }
            val hit = view.hitTestResult
            child.held = Held(tab, hit.extra?.takeIf { hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE })
            child.view = create(child)
            (result.obj as WebView.WebViewTransport).webView = child.view
            result.sendToTarget()
            if (!adsBlockedOn(tab.page)) settle(child, null, true)
            else handler.postDelayed({ if (child.held?.asking == false) settle(child, null, true) }, 3000)
            return true
        }

        override fun onCloseWindow(window: WebView) { if (tab.held != null) settle(tab, null, false) else if (tab.openedBy != 0L) close(tab) }

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean { activity.chooseFiles(params, callback); return true }

        override fun onPermissionRequest(request: PermissionRequest) {
            val wanted = request.resources.mapNotNull { r -> SitePermission.entries.firstOrNull { it.resource == r } }
            if (wanted.isEmpty()) request.deny()
            else activity.askSite(request.origin.toString(), wanted) { ok -> if (ok) request.grant(wanted.mapNotNull { it.resource }.toTypedArray()) else request.deny() }
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            activity.askSite(origin, listOf(SitePermission.LOCATION)) { callback.invoke(origin, it, false) }

        override fun onShowCustomView(custom: View, callback: CustomViewCallback) {
            exitFullscreen()
            custom.setBackgroundColor(android.graphics.Color.BLACK)
            (activity.window.decorView as FrameLayout).addView(custom, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            fullscreen = custom to callback
        }
        override fun onHideCustomView() { exitFullscreen() }
    }

    companion object {
        private const val MAX_LIVE = 5
        private const val LINKS = "(function(){var r=[];document.querySelectorAll('a[href],img[src],video[src],audio[src],source[src],iframe[src]').forEach(function(e){if(r.length<3000)r.push([String(e.href||e.currentSrc||e.src),(e.textContent||e.alt||e.title||'').trim().slice(0,200)])});return r})()"
        private val SIGN_IN = setOf("accounts.google.com", "appleid.apple.com", "facebook.com", "login.microsoftonline.com", "login.live.com", "github.com", "gitlab.com", "discord.com", "twitter.com", "x.com", "oauth.telegram.org", "paypal.com", "auth0.com", "okta.com", "login.yahoo.com", "linkedin.com", "steamcommunity.com", "id.twitch.tv", "vk.com", "stripe.com", "amazon.com")
        const val ADS = "ads"
        const val SCRIPTS = "scripts"
    }
}

class LoginRequest(val host: String, val answer: (user: String?, password: String, keep: Boolean) -> Unit)

class LinkMenu(val link: String?, val image: String?)

enum class SitePermission(val label: String, val resource: String?, val android: String) {
    CAMERA("camera", PermissionRequest.RESOURCE_VIDEO_CAPTURE, android.Manifest.permission.CAMERA),
    MICROPHONE("microphone", PermissionRequest.RESOURCE_AUDIO_CAPTURE, android.Manifest.permission.RECORD_AUDIO),
    LOCATION("location", null, android.Manifest.permission.ACCESS_COARSE_LOCATION),
}
