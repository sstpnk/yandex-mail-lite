package tech.stpnk.yamail

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.Shadows.shadowOf
import com.yandex.authsdk.YandexAuthOptions

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MainActivityTest {
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    @Before fun start() {
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity = controller.get()
    }
    @After fun stop() { controller.pause().stop().destroy() }

    private fun allViews(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { allViews(view.getChildAt(it)) } else emptyList()
    private fun views() = allViews(activity.findViewById(android.R.id.content))
    private fun click(text: String) { views().first { (it as? TextView)?.text?.toString() == text }.performClick() }
    private fun openDemo() { click("Посмотреть интерфейс без входа") }

    @Test fun loginOpensWithoutCredentialsOrNetwork() {
        assertTrue(views().any { (it as? EditText)?.hint == "Пароль приложения" })
        assertTrue(views().any { (it as? TextView)?.text == "Войти через Яндекс ID" })
    }
    @Test fun oauthSetupMatchesBuildConfiguration() {
        click("Войти через Яндекс ID")
        if (BuildConfig.YANDEX_CLIENT_ID.isBlank()) {
            val message = ShadowAlertDialog.getLatestAlertDialog().findViewById<TextView>(android.R.id.message).text.toString()
            assertTrue(message.contains("собственная регистрация"))
        } else {
            assertEquals(BuildConfig.YANDEX_CLIENT_ID, YandexAuthOptions(activity, loggingEnabled = false).clientId)
            val intent = shadowOf(activity).nextStartedActivityForResult?.intent
            assertNotNull(intent)
            assertTrue(intent!!.component!!.className.startsWith("com.yandex.authsdk."))
        }
    }
    @Test fun demoInboxReaderAndBackWork() {
        openDemo()
        click("Встреча и материалы")
        // The text belongs to the clickable row, so invoke its row ancestor.
        val subject = views().filterIsInstance<TextView>().first { it.text == "Встреча и материалы" }
        (subject.parent.parent as View).performClick()
        assertTrue(views().filterIsInstance<TextView>().any { it.text.toString().startsWith("Это вымышленное письмо") })
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(views().filterIsInstance<TextView>().any { it.text.toString().startsWith("Предпросмотр") })
    }
    @Test fun drawerOmitsRemovedServices() {
        openDemo()
        views().first { it.contentDescription == "Открыть меню" }.performClick()
        val text = views().filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(text.any { it.contains("Важные") })
        assertFalse(text.any { it == "Другие сервисы" || it == "Вакансии" || it == "Полная версия" })
    }
    @Test fun composerHasIndependentSubjectBodyAndSignature() {
        openDemo()
        views().first { it.contentDescription == "Написать" }.performClick()
        val fields = views().filterIsInstance<EditText>()
        assertTrue(fields.any { it.hint == "Кому" })
        assertTrue(fields.any { it.hint == "Тема" })
        val body = fields.first { it.hint == "Текст письма" }
        body.setText("Новый текст")
        assertEquals("Алексей (подпись)", fields.first { it.hint == "Подпись" }.text.toString())
    }
}
