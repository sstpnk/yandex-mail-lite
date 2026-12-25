package tech.stpnk.yamail

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit

class SavedSessionActivity : MainActivity() {
    companion object { var saved: MailAccount? = null }
    override fun availableAccounts(): List<MailAccount> = listOfNotNull(saved)
    override fun repository(selected: MailAccount): MailRepository {
        val profile = WebProfile(JSONObject().put("modelsPath", "/test").put("service", "WEB").put("version", "1")
            .put("models", JSONObject().put("folders", "folders")))
        val unavailable = object : MailTransport {
            override val cookies = "synthetic=value"
            override fun post(path: String, json: JSONObject): JSONObject = throw IOException("Synthetic offline mailbox")
            override fun form(path: String, fields: Map<String, String>): JSONObject = throw IOException()
            override fun download(path: String): ByteArray = throw IOException()
        }
        return MailRepository(selected, profile, unavailable)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MainSessionTest {
    private lateinit var controller: ActivityController<SavedSessionActivity>
    private lateinit var activity: SavedSessionActivity
    private val saved = MailAccount("saved-id", "person@example.invalid", "session=synthetic", "7", "server-key", "in")
    @Before fun start() {
        SavedSessionActivity.saved = null
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        create()
    }
    private fun create() { controller = Robolectric.buildActivity(SavedSessionActivity::class.java).setup(); activity = controller.get() }
    @After fun stop() { controller.pause().stop().destroy(); SavedSessionActivity.saved = null }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun texts() = views(activity.findViewById(android.R.id.content)).filterIsInstance<TextView>().map { it.text.toString() }
    private fun startLogin(): Int {
        views(activity.findViewById(android.R.id.content)).filterIsInstance<TextView>().single { it.text == "Войти в Яндекс Почту" }.performClick()
        return shadowOf(activity).nextStartedActivityForResult.requestCode
    }
    private fun awaitMailboxError() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!texts().contains("Повторить") && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        assertTrue(texts().contains("Повторить"))
    }
    @Test fun returnedSavedSessionOpensInboxEvenWhenFirstMailRequestFails() {
        val requestCode = startLogin()
        SavedSessionActivity.saved = saved
        assertTrue(activity.activityResultRegistry.dispatchResult(requestCode, Activity.RESULT_OK, Intent().putExtra("accountId", saved.id)))
        awaitMailboxError()
        assertTrue(texts().contains("Входящие"))
        assertFalse(texts().contains("Войти в Яндекс Почту"))
        assertEquals(saved, SavedSessionActivity.saved)
    }
    @Test fun recreationAfterSuccessfulLoginLoadsSavedSessionWithoutAnotherLogin() {
        controller.pause().stop().destroy()
        SavedSessionActivity.saved = saved
        create()
        awaitMailboxError()
        assertTrue(texts().contains("Входящие"))
        assertFalse(texts().contains("Войти в Яндекс Почту"))
    }
    @Test fun successfulResultWithoutSavedAccountShowsExplicitError() {
        val requestCode = startLogin()
        activity.activityResultRegistry.dispatchResult(requestCode, Activity.RESULT_OK, Intent().putExtra("accountId", "missing-id"))
        assertTrue(texts().any { it.contains("сохранённый аккаунт не найден") })
        assertFalse(texts().contains("Входящие"))
    }
    @Test fun damagedOptionalCacheDoesNotSendVerifiedAccountBackToLogin() {
        val requestCode = startLogin()
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0)
        preferences.edit().putString("${saved.id}:cache", "broken").commit()
        SavedSessionActivity.saved = saved
        activity.activityResultRegistry.dispatchResult(requestCode, Activity.RESULT_OK, Intent().putExtra("accountId", saved.id))
        awaitMailboxError()
        assertTrue(texts().contains("Входящие"))
        assertFalse(texts().contains("Войти в Яндекс Почту"))
        assertFalse(preferences.contains("${saved.id}:cache"))
    }
    @Test fun resumeRecoversSavedSessionWhenActivityResultIsLost() {
        startLogin()
        controller.pause()
        SavedSessionActivity.saved = saved
        controller.resume()
        awaitMailboxError()
        assertTrue(texts().contains("Входящие"))
        assertFalse(texts().contains("Войти в Яндекс Почту"))
    }
    @Test fun cancelledResultWithoutSavedSessionHasAnExplanation() {
        val requestCode = startLogin()
        activity.activityResultRegistry.dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
        assertTrue(texts().any { it.contains("окно Яндекса закрылось до сохранения аккаунта") })
    }
}
