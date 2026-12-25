package tech.stpnk.yamail

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.Button
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SessionTestActivity : WebLoginActivity() {
    var candidate: MailAccount? = null
    var failure: Exception? = null
    var saveFailure: Exception? = null
    var savedAccount: MailAccount? = null
    val called = CountDownLatch(1)
    val returned = CountDownLatch(1)
    override fun installSessionObserver() { }
    override fun saveSession(account: MailAccount): MailAccount {
        saveFailure?.let { throw it }
        return account.copy(id = "saved-id").also { savedAccount = it }
    }
    override fun verifySession(candidate: MailAccount): WebBootstrap {
        this.candidate = candidate
        called.countDown()
        try {
            failure?.let { throw it }
            return WebBootstrap(candidate.copy(webUid = "7", ckey = "server-key", email = "person@example.invalid", inboxFid = "in"), emptyList())
        } finally { returned.countDown() }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WebLoginActivityTest {
    private lateinit var controller: ActivityController<SessionTestActivity>
    private lateinit var activity: SessionTestActivity
    private lateinit var browser: WebView
    @Before fun start() {
        CookieManager.getInstance().removeAllCookies(null)
        controller = Robolectric.buildActivity(SessionTestActivity::class.java).setup()
        activity = controller.get()
        browser = views(activity.findViewById(android.R.id.content)).filterIsInstance<WebView>().single()
    }
    @After fun stop() { controller.pause().stop().destroy() }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun texts() = views(activity.findViewById(android.R.id.content)).filterIsInstance<TextView>().map { it.text.toString() }
    private fun mailLoaded(config: String = "{}") {
        CookieManager.getInstance().setCookie(MailWebOrigin.BASE, "session=synthetic; Path=/; Secure")
        browser.loadUrl(MailWebOrigin.INBOX)
        shadowOf(browser).webViewClient.onPageStarted(browser, MailWebOrigin.INBOX, null)
        shadowOf(browser).webViewClient.onPageFinished(browser, MailWebOrigin.INBOX)
        shadowOf(browser).lastEvaluatedJavascriptCallback.onReceiveValue(config)
    }
    private fun awaitUi(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!predicate() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue(predicate())
    }
    @Test fun loadedMailWithoutInterceptedRequestsCompletesNativeLogin() {
        mailLoaded()
        assertTrue(activity.called.await(3, TimeUnit.SECONDS))
        awaitUi { activity.isFinishing }
        val candidate = activity.candidate!!
        assertEquals("", candidate.webUid)
        assertEquals("", candidate.ckey)
        assertTrue(candidate.cookies.contains("session=synthetic"))
        assertEquals(View.INVISIBLE, browser.visibility)
        val result = shadowOf(activity)
        assertEquals(Activity.RESULT_OK, result.resultCode)
        assertEquals("saved-id", result.resultIntent.getStringExtra("accountId"))
        assertFalse(result.resultIntent.hasExtra("account"))
        val account = activity.savedAccount!!
        assertEquals("7", account.webUid)
        assertEquals("server-key", account.ckey)
    }
    @Test fun failedSecureSaveKeepsLoginOpenAndRetriesWithoutReauthentication() {
        activity.saveFailure = java.security.GeneralSecurityException("Synthetic storage failure")
        mailLoaded()
        awaitUi { texts().any { it.contains("не смог сохранить аккаунт") } }
        assertFalse(activity.isFinishing)
        assertNull(activity.savedAccount)
        val candidate = activity.candidate
        activity.failure = IllegalStateException("Authentication must not run again")
        activity.saveFailure = null
        val retry = views(activity.findViewById(android.R.id.content)).filterIsInstance<Button>().single { it.text == "Повторить подключение" }
        retry.performClick()
        awaitUi { activity.isFinishing }
        assertSame(candidate, activity.candidate)
        assertEquals("saved-id", activity.savedAccount!!.id)
    }
    @Test fun serverFailureShowsNativeErrorAndRetryInsteadOfWebInbox() {
        activity.failure = WebMailException("Веб-почта отклонила подключение приложения.")
        mailLoaded()
        assertTrue(activity.returned.await(3, TimeUnit.SECONDS))
        awaitUi { texts().contains("Веб-почта отклонила подключение приложения.") }
        assertFalse(activity.isFinishing)
        assertEquals(View.INVISIBLE, browser.visibility)
        val retry = views(activity.findViewById(android.R.id.content)).filterIsInstance<Button>().single { it.text == "Повторить подключение" }
        assertEquals(View.VISIBLE, retry.visibility)
        assertTrue(retry.isEnabled)
        activity.failure = null
        retry.performClick()
        awaitUi { activity.isFinishing }
    }
    @Test fun configurationResultAfterNavigationIsDiscarded() {
        CookieManager.getInstance().setCookie(MailWebOrigin.BASE, "session=synthetic; Path=/; Secure")
        browser.loadUrl(MailWebOrigin.INBOX)
        shadowOf(browser).webViewClient.onPageStarted(browser, MailWebOrigin.INBOX, null)
        shadowOf(browser).webViewClient.onPageFinished(browser, MailWebOrigin.INBOX)
        val callback = shadowOf(browser).lastEvaluatedJavascriptCallback
        browser.loadUrl(MailWebOrigin.LOGIN)
        shadowOf(browser).webViewClient.onPageStarted(browser, MailWebOrigin.LOGIN, null)
        callback.onReceiveValue("{\"uid\":\"7\",\"ckey\":\"old-page-key\"}")
        assertNull(activity.candidate)
        assertFalse(activity.isFinishing)
        assertEquals(View.VISIBLE, browser.visibility)
    }
    @Test fun inlineConfigurationSuppliesChosenUidWithoutNetworkObservation() {
        mailLoaded("{\"uid\":\"7\",\"ckey\":\"inline-key\",\"version\":\"1.0\"}")
        awaitUi { activity.isFinishing }
        assertEquals("7", activity.candidate!!.webUid)
        assertEquals("inline-key", activity.candidate!!.ckey)
        assertEquals("1.0", activity.candidate!!.version)
    }
    @Test fun mailboxWithoutCookiesDoesNotReturnAnUnverifiedAccount() {
        browser.loadUrl(MailWebOrigin.INBOX)
        shadowOf(browser).webViewClient.onPageFinished(browser, MailWebOrigin.INBOX)
        shadowOf(browser).lastEvaluatedJavascriptCallback.onReceiveValue("{}")
        assertFalse(activity.isFinishing)
        assertNull(activity.candidate)
        assertTrue(texts().any { it.contains("не передал почтовую сессию") })
    }
}
