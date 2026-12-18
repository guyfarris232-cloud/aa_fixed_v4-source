package com.ytclip.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Keeps the YouTube sign-in session that the user creates inside the app.
 * Cookies live in the WebView cookie store (persisted by Android) and are
 * exported to a Netscape cookies.txt file that yt-dlp understands.
 */
object YtSession {

    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Mobile Safari/537.36"

    const val LOGIN_URL =
        "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F&hl=en"

    private const val HOME = "https://www.youtube.com/"
    private const val PREFS = "yt_session"
    private const val KEY_SIGNED_IN = "signed_in"

    // URL to read cookies from -> domain written into the cookies file.
    private val SOURCES = listOf(
        "https://www.youtube.com/" to ".youtube.com",
        "https://youtube.com/" to ".youtube.com",
        "https://accounts.google.com/" to ".google.com",
        "https://www.google.com/" to ".google.com",
        "https://google.com/" to ".google.com",
    )

    private val SESSION_COOKIES = setOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PSID", "SID")

    fun cookieFile(ctx: Context): File = File(ctx.filesDir, "cookies.txt")

    fun isSignedIn(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_SIGNED_IN, false) && cookieFile(ctx).exists()

    /** Reads the current WebView cookies for the YouTube/Google hosts as Netscape cookies.txt text. */
    fun exportCookies(): String {
        val cm = CookieManager.getInstance()
        val expiry = System.currentTimeMillis() / 1000L + 365L * 24 * 3600
        val seen = LinkedHashMap<String, String>()
        for ((url, domain) in SOURCES) {
            val raw = cm.getCookie(url) ?: continue
            for (pair in raw.split(";")) {
                val t = pair.trim()
                val eq = t.indexOf('=')
                if (eq <= 0) continue
                val name = t.substring(0, eq)
                val value = t.substring(eq + 1)
                val key = "$domain|$name"
                if (!seen.containsKey(key)) {
                    seen[key] = "$domain\tTRUE\t/\tTRUE\t$expiry\t$name\t$value"
                }
            }
        }
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        seen.values.forEach { sb.append(it).append('\n') }
        return sb.toString()
    }

    fun hasSession(text: String): Boolean =
        text.lineSequence().any { line ->
            val f = line.split('\t')
            f.size >= 7 && f[5] in SESSION_COOKIES
        }

    /** Called after the sign-in screen succeeds. */
    fun save(ctx: Context, text: String) {
        cookieFile(ctx).writeText(text)
        prefs(ctx).edit().putBoolean(KEY_SIGNED_IN, true).apply()
    }

    /**
     * Silently re-visits YouTube with the saved session so the cookies get rotated,
     * then exports them again. Must NOT be called on the main thread.
     * Returns the cookies file, or null when the session is no longer signed in.
     */
    fun refresh(ctx: Context, timeoutMs: Long = 25_000L): File? {
        val main = Handler(Looper.getMainLooper())
        val latch = CountDownLatch(1)
        var web: WebView? = null

        main.post {
            try {
                val w = WebView(ctx.applicationContext)
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.settings.userAgentString = USER_AGENT
                w.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        latch.countDown()
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame != false) latch.countDown()
                    }
                }
                web = w
                w.loadUrl(HOME)
            } catch (_: Exception) {
                latch.countDown()
            }
        }

        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        CookieManager.getInstance().flush()
        val text = exportCookies()

        main.post {
            try {
                web?.stopLoading()
                web?.destroy()
            } catch (_: Exception) {
            }
        }

        return if (hasSession(text)) {
            cookieFile(ctx).writeText(text)
            cookieFile(ctx)
        } else {
            prefs(ctx).edit().putBoolean(KEY_SIGNED_IN, false).apply()
            null
        }
    }

    fun signOut(ctx: Context) {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
        cookieFile(ctx).delete()
        prefs(ctx).edit().remove(KEY_SIGNED_IN).apply()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
