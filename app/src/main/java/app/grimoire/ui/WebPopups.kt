package app.grimoire.ui

import android.annotation.SuppressLint
import android.app.Dialog
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import app.grimoire.source.Http

/** What every site shown in Grimoire needs: scripts, storage, the app's user agent and cookies, and popups. */
@SuppressLint("SetJavaScriptEnabled")
fun WebView.siteSettings() {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.userAgentString = Http.USER_AGENT
    // window.open and target="_blank" reach onCreateWindow instead of being dropped.
    settings.setSupportMultipleWindows(true)
    settings.javaScriptCanOpenWindowsAutomatically = true
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
}

/**
 * Opens the windows a site asks for. A link meant for a new tab opens in the same view; a window
 * opened by a script (a login with Google, Apple, a "connect" button…) opens in a full-screen
 * dialog above the page, keeps its link to the page (window.opener) and closes when the site
 * closes it, or with Back. [setUp] gives a popup what the page has (downloads…).
 */
open class PopupChromeClient(private val setUp: (WebView) -> Unit = {}) : WebChromeClient() {
    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
        val hit = view.hitTestResult
        val link = hit.extra
        if (!isDialog && link != null && link.startsWith("http") &&
            (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)
        ) {
            view.loadUrl(link)
            return false
        }
        val popup = WebView(view.context)
        popup.siteSettings()
        popup.webViewClient = WebViewClient()
        val dialog = Dialog(view.context, android.R.style.Theme_DeviceDefault_NoActionBar)
        popup.webChromeClient = object : PopupChromeClient(setUp) {
            override fun onCloseWindow(window: WebView) {
                dialog.dismiss()
            }
        }
        setUp(popup)
        dialog.setContentView(popup, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dialog.setOnDismissListener {
            CookieManager.getInstance().flush()
            popup.destroy()
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP && popup.canGoBack()) {
                popup.goBack()
                true
            } else false
        }
        dialog.show()
        (resultMsg.obj as WebView.WebViewTransport).webView = popup
        resultMsg.sendToTarget()
        return true
    }
}
