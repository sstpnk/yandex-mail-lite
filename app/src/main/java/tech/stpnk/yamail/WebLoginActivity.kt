package tech.stpnk.yamail

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

class WebLoginActivity : ComponentActivity() {
    private lateinit var browser: WebView
    private lateinit var status: TextView
    private val worker = Executors.newSingleThreadExecutor()
    private var metadata = SessionMetadata()
    private var connecting = false
    private var completed = false
    private var revision = 0
    private var choosing = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        column.addView(Button(this).apply { text = "Назад в приложение"; setOnClickListener { finish() } })
        status = TextView(this).apply { text = "Войдите в Яндекс и выберите нужный аккаунт"; setPadding(16, 8, 16, 8) }
        column.addView(status)
        column.addView(Button(this).apply {
            text = "Выбрать аккаунт в Яндексе"
            setOnClickListener { revision++; metadata = SessionMetadata(); browser.loadUrl(MailWebOrigin.LOGIN) }
        })
        column.addView(Button(this).apply {
            text = "Обновить страницу"
            setOnClickListener { browser.reload() }
        })
        browser = WebView(this)
        column.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(column)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (browser.canGoBack()) browser.goBack() else finish() }
        })
        browser.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = false; allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, true)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(browser, "yamailSession", setOf(MailWebOrigin.BASE)) { _, message, origin, mainFrame, _ ->
                val updated = SessionMetadata.accept(metadata, origin.toString(), mainFrame, message.data ?: "")
                if (updated != null && updated != metadata) {
                    metadata = updated; revision++; connect()
                }
            }
        } else { status.setText(R.string.update_webview); return }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(browser, assets.open("mail-session.js").bufferedReader().use { it.readText() }, setOf(MailWebOrigin.BASE))
        } else { status.setText(R.string.update_webview); return }
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.url.scheme != "https"
            override fun onPageFinished(view: WebView, url: String) {
                if (MailWebOrigin.isMail(url)) connect()
            }
        }
        browser.loadUrl(MailWebOrigin.LOGIN)
    }

    private fun connect() {
        if (connecting || completed || choosing || !MailWebOrigin.isMail(browser.url ?: "")) return
        val cookies = CookieManager.getInstance().getCookie(MailWebOrigin.BASE) ?: return
        if (metadata.uid.isBlank() || metadata.ckey.isBlank()) return
        val candidate = MailAccount(UUID.randomUUID().toString(), "", cookies, metadata.uid, metadata.ckey,
            service = metadata.service, version = metadata.version, userAgent = browser.settings.userAgentString)
        val current = revision
        connecting = true; status.text = "Подключение выбранного ящика…"
        worker.execute {
            try {
                val bootstrap = MailRepository.create(this, candidate).bootstrap()
                runOnUiThread {
                    connecting = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (current != revision) { connect(); return@runOnUiThread }
                    choose(bootstrap)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    connecting = false
                    if (!isFinishing && !isDestroyed) {
                        status.text = "Вход ещё не завершён. Выберите аккаунт в Яндексе; если почта уже открылась, обновите страницу."
                        if (current != revision) connect()
                    }
                }
            }
        }
    }

    private fun choose(bootstrap: WebBootstrap) {
        val choices = (bootstrap.accounts + (bootstrap.account.webUid to bootstrap.account.email)).distinctBy { it.first }
        choosing = true
        AlertDialog.Builder(this).setTitle("Подключить аккаунт")
            .setItems(choices.map { it.second }.toTypedArray()) { _, index ->
                val uid = choices[index].first
                if (uid == bootstrap.account.webUid) complete(bootstrap.account)
                else {
                    status.text = "Подключение выбранного ящика…"
                    val current = revision
                    worker.execute {
                        try {
                            val account = MailRepository.create(this, bootstrap.account.copy(webUid = uid, ckey = "")).bootstrap().account
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    if (current == revision) complete(account) else { choosing = false; connect() }
                                }
                            }
                        } catch (_: java.io.IOException) { selectionFailed() }
                        catch (_: org.json.JSONException) { selectionFailed() }
                    }
                }
            }.setNegativeButton("Отмена") { _, _ -> choosing = false }
            .setOnCancelListener { choosing = false }.show()
    }

    private fun selectionFailed() = runOnUiThread {
        if (!isFinishing && !isDestroyed) {
            choosing = false
            status.text = "Не удалось подключить этот ящик. Выберите его на странице Яндекса и повторите вход."
        }
    }

    private fun complete(account: MailAccount) {
        completed = true
        CookieManager.getInstance().flush()
        setResult(Activity.RESULT_OK, Intent().putExtra("account", account.toJson().toString()))
        finish()
    }

    override fun onDestroy() { browser.stopLoading(); browser.destroy(); worker.shutdownNow(); super.onDestroy() }
}

data class SessionMetadata(val uid: String = "", val ckey: String = "", val service: String = "", val version: String = "") {
    override fun toString() = "SessionMetadata()"
    companion object {
        fun accept(previous: SessionMetadata, origin: String, mainFrame: Boolean, text: String): SessionMetadata? {
            if (!mainFrame || !MailWebOrigin.isMail(origin) || text.length > 8192) return null
            val data = try { JSONObject(text) } catch (_: org.json.JSONException) { return null }
            val uid = data.optString("uid").ifBlank { previous.uid }
            if (uid.isNotBlank() && !uid.matches(Regex("[0-9]{1,30}"))) return null
            val ckey = data.optString("ckey").ifBlank { if (uid == previous.uid) previous.ckey else "" }
            if (ckey.length > 4096 || ckey.any { it.isISOControl() }) return null
            val service = data.optString("service").ifBlank { previous.service }
            val version = data.optString("version").ifBlank { previous.version }
            if (!service.matches(Regex("[A-Za-z0-9_-]{0,80}")) || !version.matches(Regex("[A-Za-z0-9_.-]{0,80}"))) return null
            return SessionMetadata(uid, ckey, service, version)
        }
    }
}
