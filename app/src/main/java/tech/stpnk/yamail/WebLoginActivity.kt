package tech.stpnk.yamail

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

open class WebLoginActivity : ComponentActivity() {
    private lateinit var browser: WebView
    private lateinit var status: TextView
    private lateinit var retry: Button
    private lateinit var progress: ProgressBar
    private lateinit var profile: WebProfile
    private val worker = Executors.newSingleThreadExecutor()
    private var metadata = SessionMetadata()
    private var connecting = false
    private var completed = false
    private var revision = 0
    private var choosing = false
    private var mailReady = false
    private var pageEpoch = 0
    private var readingConfig = false
    private var saving = false
    private var pendingAccount: MailAccount? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profile = WebProfile.load(this)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        val bar = LinearLayout(this)
        bar.addView(Button(this).apply { text = "Назад"; setOnClickListener { if (!saving) finish() } }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(Button(this).apply {
            text = "Сменить аккаунт"
            setOnClickListener {
                if (saving) return@setOnClickListener
                pendingAccount = null
                revision++; pageEpoch++; metadata = SessionMetadata(); mailReady = false; choosing = false; readingConfig = false
                browser.visibility = View.VISIBLE; retry.visibility = View.GONE; progress.visibility = View.GONE
                status.text = "Выберите аккаунт на странице Яндекса"
                browser.loadUrl(MailWebOrigin.LOGIN)
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        column.addView(bar)
        status = TextView(this).apply { text = "Войдите в Яндекс и выберите нужный аккаунт"; setPadding(16, 8, 16, 8) }
        column.addView(status)
        progress = ProgressBar(this).apply { visibility = View.GONE }; column.addView(progress)
        retry = Button(this).apply {
            text = "Повторить подключение"; visibility = View.GONE
            setOnClickListener { pendingAccount?.let { complete(it) } ?: if (mailReady) connect() else browser.reload() }
        }
        column.addView(retry)
        browser = WebView(this)
        column.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(column)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (saving) return
                if (browser.visibility == View.VISIBLE && browser.canGoBack()) browser.goBack() else finish()
            }
        })
        browser.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = false; allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, true)
        installSessionObserver()
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.url.scheme != "https"
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                revision++; pageEpoch++; metadata = SessionMetadata(); mailReady = false; readingConfig = false
                browser.visibility = if (MailWebOrigin.isMail(url)) View.INVISIBLE else View.VISIBLE
                progress.visibility = View.GONE; retry.visibility = View.GONE; retry.isEnabled = true
                status.text = if (MailWebOrigin.isMail(url)) "Подключение почты в приложении…" else "Войдите в Яндекс и выберите нужный аккаунт"
            }
            override fun onPageCommitVisible(view: WebView, url: String) { mailLoaded(url) }
            override fun onPageFinished(view: WebView, url: String) { mailLoaded(url) }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) showFailure("Не удалось загрузить страницу входа. Проверьте соединение и повторите.")
            }
        }
        val savedCookies = CookieManager.getInstance().getCookie(MailWebOrigin.INBOX)
        browser.loadUrl(if (savedCookies.isNullOrBlank()) MailWebOrigin.LOGIN else MailWebOrigin.INBOX)
    }

    protected open fun installSessionObserver() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(browser, "yamailSession", setOf(MailWebOrigin.BASE)) { _, message, origin, mainFrame, _ ->
                val updated = SessionMetadata.accept(metadata, origin.toString(), mainFrame, message.data ?: "")
                if (updated != null && updated != metadata) {
                    metadata = updated; revision++; connect()
                }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(browser, profile.sessionScript(this), setOf(MailWebOrigin.BASE))
            }
        }
    }

    private fun mailLoaded(url: String) {
        if (!MailWebOrigin.isMail(url) || !MailWebOrigin.isMail(browser.url ?: "") || completed) return
        mailReady = true
        browser.visibility = View.INVISIBLE
        val currentPage = pageEpoch
        readingConfig = true
        browser.evaluateJavascript(profile.sessionScript(this) + "\nwindow.yamailReadConfig ? window.yamailReadConfig() : null;") { result ->
            if (isFinishing || isDestroyed || currentPage != pageEpoch || !mailReady || !MailWebOrigin.isMail(browser.url ?: "")) return@evaluateJavascript
            val updated = SessionMetadata.accept(metadata, MailWebOrigin.BASE, true, result ?: "")
            if (updated != null && updated != metadata) { metadata = updated; revision++ }
            readingConfig = false
            connect()
        }
    }

    protected open fun verifySession(candidate: MailAccount): WebBootstrap = MailRepository.create(this, candidate).bootstrap()

    private fun connect() {
        if (connecting || saving || pendingAccount != null || completed || choosing || readingConfig || !mailReady || !MailWebOrigin.isMail(browser.url ?: "")) return
        val cookies = CookieManager.getInstance().getCookie(MailWebOrigin.relative(profile.value("modelsPath")))
        if (cookies.isNullOrBlank()) {
            showFailure("Яндекс ещё не передал почтовую сессию. Нажмите «Сменить аккаунт» и завершите вход.")
            return
        }
        val candidate = MailAccount(UUID.randomUUID().toString(), "", cookies, metadata.uid, metadata.ckey,
            service = metadata.service, version = metadata.version, userAgent = browser.settings.userAgentString)
        val current = revision
        connecting = true; retry.isEnabled = false; progress.visibility = View.VISIBLE
        status.text = "Вход выполнен. Подключение почты в приложении…"
        worker.execute {
            try {
                val bootstrap = verifySession(candidate)
                runOnUiThread {
                    connecting = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (current != revision || !mailReady) { connect(); return@runOnUiThread }
                    progress.visibility = View.GONE; retry.isEnabled = true
                    choose(bootstrap)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    connecting = false
                    if (!isFinishing && !isDestroyed) {
                        if (current != revision) connect()
                        else showFailure(when (error) {
                            is WebSessionRequiredException -> "Яндекс открыл почту, но не подтвердил сессию приложения. Повторите подключение или смените аккаунт."
                            is WebMailException -> error.message ?: "Веб-почта отклонила подключение приложения."
                            is java.io.IOException -> "Не удалось подключить почту в приложении. Проверьте соединение и повторите."
                            else -> "Не удалось прочитать данные аккаунта. Сессия не сохранена. Повторите подключение."
                        })
                    }
                }
            }
        }
    }

    private fun showFailure(message: String) {
        status.text = message; progress.visibility = View.GONE; retry.isEnabled = true; retry.visibility = View.VISIBLE
    }

    private fun choose(bootstrap: WebBootstrap) {
        val choices = (bootstrap.accounts + (bootstrap.account.webUid to bootstrap.account.email)).distinctBy { it.first }
        if (choices.size == 1) { complete(bootstrap.account); return }
        choosing = true
        AlertDialog.Builder(this).setTitle("Подключить аккаунт")
            .setItems(choices.map { it.second }.toTypedArray()) { _, index ->
                val uid = choices[index].first
                if (uid == bootstrap.account.webUid) complete(bootstrap.account)
                else {
                    status.text = "Подключение выбранного ящика…"; progress.visibility = View.VISIBLE
                    val current = revision
                    worker.execute {
                        try {
                            val account = verifySession(bootstrap.account.copy(webUid = uid, ckey = "")).account
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    if (current == revision && mailReady) complete(account) else { choosing = false; connect() }
                                }
                            }
                        } catch (_: java.io.IOException) { selectionFailed() }
                        catch (_: org.json.JSONException) { selectionFailed() }
                    }
                }
            }.setNegativeButton("Отмена") { _, _ -> choosing = false; showFailure("Аккаунт не выбран. Повторите подключение.") }
            .setOnCancelListener { choosing = false; showFailure("Аккаунт не выбран. Повторите подключение.") }.show()
    }

    private fun selectionFailed() = runOnUiThread {
        if (!isFinishing && !isDestroyed) {
            choosing = false
            showFailure("Не удалось подключить этот ящик. Выберите его на странице Яндекса и повторите вход.")
        }
    }

    protected open fun saveSession(account: MailAccount): MailAccount = MailStorage(this).saveAccount(account)

    private fun complete(account: MailAccount) {
        if (completed || saving) return
        pendingAccount = account
        saving = true; choosing = false; retry.isEnabled = false; progress.visibility = View.VISIBLE
        status.text = "Сохранение аккаунта на этом устройстве…"
        worker.execute {
            try {
                val saved = saveSession(account)
                runOnUiThread {
                    saving = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    completed = true; pendingAccount = null
                    CookieManager.getInstance().flush()
                    setResult(Activity.RESULT_OK, Intent().putExtra("accountId", saved.id))
                    finish()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    saving = false
                    if (!isFinishing && !isDestroyed) showFailure("Вход выполнен, но Android не смог сохранить аккаунт в защищённом хранилище. Повторите сохранение.")
                }
            }
        }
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
