package com.ytclip.app

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity

class SignInActivity : ComponentActivity() {

    private lateinit var web: WebView
    private lateinit var hint: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        hint = TextView(this).apply {
            text = "Sign in to your Google/YouTube account below, then tap Save."
            setPadding(32, 24, 32, 24)
        }

        val save = Button(this).apply {
            text = "Save sign-in"
            setOnClickListener { finishSignIn() }
        }
        val cancel = Button(this).apply {
            text = "Cancel"
            setOnClickListener { finish() }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 8, 24, 8)
            addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(save, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = YtSession.USER_AGENT
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            cm.setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    hint.text = "Signed-in page loaded? Tap Save. (${url ?: ""})"
                }
            }
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        web.loadUrl(YtSession.LOGIN_URL)
    }

    private fun finishSignIn() {
        CookieManager.getInstance().flush()
        val text = YtSession.exportCookies()
        if (!YtSession.hasSession(text)) {
            Toast.makeText(
                this,
                "Not signed in yet. Finish signing in, then tap Save.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        YtSession.save(this, text)
        setResult(Activity.RESULT_OK)
        finish()
    }

    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            web.stopLoading()
            web.destroy()
        }
        super.onDestroy()
    }
}
