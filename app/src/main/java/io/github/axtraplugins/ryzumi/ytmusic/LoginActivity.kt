package io.github.axtraplugins.ryzumi.ytmusic

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.Toast
import io.github.axtraplugins.ryzumi.ytmusic.innertube.InnerTubeClient

/**
 * In-app Google / YouTube Music sign-in screen that captures session cookies
 * automatically once authentication redirects back to music.youtube.com.
 */
class LoginActivity : Activity() {
    private lateinit var webView: WebView
    private var completed = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        webView = findViewById(R.id.login_webview)
        findViewById<Button>(R.id.btn_login_cancel).setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
        findViewById<Button>(R.id.btn_login_done).setOnClickListener {
            tryExtractAndFinish(webView.url, explicitTap = true)
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = MOBILE_CHROME_UA
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                tryExtractAndFinish(url, explicitTap = false)
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                tryExtractAndFinish(url, explicitTap = false)
            }
        }

        webView.loadUrl(LOGIN_URL)
    }

    private fun tryExtractAndFinish(url: String?, explicitTap: Boolean) {
        if (completed) return
        if (!explicitTap && (url == null || !url.startsWith(YTM_ORIGIN))) {
            return
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        val raw = cookieManager.getCookie(YTM_ORIGIN).orEmpty()
        val cleaned = InnerTubeClient.sanitizeCookieHeader(raw)

        if (InnerTubeClient.hasRequiredAuthCookie(cleaned)) {
            completed = true
            setResult(RESULT_OK, Intent().putExtra(EXTRA_COOKIE, cleaned))
            finish()
        } else if (explicitTap) {
            Toast.makeText(this, "Finish signing in to YouTube Music first.", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_COOKIE = "extra_cookie"
        private const val YTM_ORIGIN = "https://music.youtube.com"
        private const val LOGIN_URL =
            "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F"
        private const val MOBILE_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
