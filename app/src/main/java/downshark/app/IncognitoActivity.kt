package downshark.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.view.WindowManager
import android.webkit.CookieManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import downshark.engine.NewDownload

class IncognitoActivity : BrowserActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        if (app.settings.secureIncognito) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        tabs = Tabs(this, private = true)
        tabs.open(intent.dataString ?: app.settings.home)
        setContent {
            MaterialTheme(Palette.scheme(this, app.settings.accent, dark = true, black = false)) {
                BackHandler { if (!tabs.back()) finishAndRemoveTask() }
                Surface(Modifier.fillMaxSize()) { BrowserScreen(this@IncognitoActivity) }
                Dialogs()
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); intent.dataString?.let { tabs.open(it) } }
    override fun lastTabClosed() = finishAndRemoveTask()

    override fun onStartDownload(new: NewDownload) {
        val cookies = CookieManager.getInstance().getCookie(new.url).orEmpty()
        app.start(new.copy(headers = new.headers.filterKeys { !it.equals("Cookie", true) } + ("Cookie" to cookies)))
        toast("Download started")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) { CookieManager.getInstance().removeAllCookies(null); cleanup(); Process.killProcess(Process.myPid()) }
    }

    private fun cleanup() { java.io.File(dataDir, "app_webview_incognito").deleteRecursively() }

    companion object {
        fun open(context: Context, url: String? = null) = context.startActivity(Intent(context, IncognitoActivity::class.java).setData(url?.let(Uri::parse)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
