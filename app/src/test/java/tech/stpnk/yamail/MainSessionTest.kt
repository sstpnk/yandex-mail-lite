package tech.stpnk.yamail

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONException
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
    companion object {
        var saved: MailAccount? = null
        var requestFailure: Exception? = IOException("Synthetic offline mailbox")
    }
    override fun availableAccounts(): List<MailAccount> = listOfNotNull(saved)
    override fun repository(selected: MailAccount): MailRepository {
        val profile = WebProfile(JSONObject().put("modelsPath", "/test").put("service", "WEB").put("version", "1")
            .put("models", JSONObject().put("folders", "folders").put("messages", "messages")))
        val unavailable = object : MailTransport {
            override val cookies = "synthetic=value"
            override fun post(path: String, json: JSONObject): JSONObject {
                requestFailure?.let { throw it }
                val models = JSONArray()
                val requested = json.getJSONArray("models")
                for (i in 0 until requested.length()) {
                    val name = requested.getJSONObject(i).getString("name")
                    val data = if (name == "folders") JSONObject().put("folders", JSONArray()
                        .put(JSONObject().put("fid", "in").put("symbol", "inbox").put("name", "Inbox"))
                        .put(JSONObject().put("fid", "parent").put("name", "Parent").put("subfolder", JSONArray().put("child")))
                        .put(JSONObject().put("fid", "child").put("name", "Child")))
                    else JSONObject().put("messages", JSONArray()).put("details", JSONObject().put("has-more-pages", false))
                    models.put(JSONObject().put("name", name).put("status", "ok").put("data", data))
                }
                return JSONObject().put("uid", selected.webUid).put("models", models)
            }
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
        SavedSessionActivity.requestFailure = IOException("Synthetic offline mailbox")
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        create()
    }
    private fun create() { controller = Robolectric.buildActivity(SavedSessionActivity::class.java).setup(); activity = controller.get() }
    @After fun stop() { controller.pause().stop().destroy(); SavedSessionActivity.saved = null; SavedSessionActivity.requestFailure = IOException() }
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
    @Test fun childFolderReferencesDoNotBlockTheMailbox() {
        val requestCode = startLogin()
        SavedSessionActivity.saved = saved
        SavedSessionActivity.requestFailure = null
        activity.activityResultRegistry.dispatchResult(requestCode, Activity.RESULT_OK, Intent().putExtra("accountId", saved.id))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!texts().contains("Здесь пока нет писем") && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        assertTrue(texts().contains("Здесь пока нет писем"))
        assertFalse(texts().contains("Загрузка писем…"))
        assertFalse(texts().contains("Повторить"))
        views(activity.findViewById(android.R.id.content)).single { it.contentDescription == "Открыть меню" }.performClick()
        assertEquals(1, texts().count { it == "Parent" })
        views(activity.findViewById(android.R.id.content)).single { it.contentDescription == "Вложенные папки: Parent" }.performClick()
        assertEquals(1, texts().count { it == "Child" })
    }
    @Test fun responseFormatErrorRemovesLoadingTextAndDoesNotExposePayload() {
        val requestCode = startLogin()
        SavedSessionActivity.saved = saved
        SavedSessionActivity.requestFailure = JSONException("private-mail-body@example.invalid")
        activity.activityResultRegistry.dispatchResult(requestCode, Activity.RESULT_OK, Intent().putExtra("accountId", saved.id))
        awaitMailboxError()
        assertTrue(texts().contains("Не удалось прочитать данные почты. Повторите загрузку."))
        assertFalse(texts().contains("Загрузка писем…"))
        assertFalse(texts().any { it.contains("private-mail-body") })
        assertFalse(texts().contains("Войти в Яндекс Почту"))
    }
}
