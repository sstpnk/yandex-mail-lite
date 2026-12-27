package tech.stpnk.yamail

import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class UpdateActivity : MainActivity() {
    companion object {
        val checks = AtomicInteger()
        var result: AppRelease? = null
        var failure: Exception? = null
    }
    override fun latestRelease(): AppRelease? { checks.incrementAndGet(); failure?.let { throw it }; return result }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AboutUpdatesTest {
    private lateinit var controller: ActivityController<UpdateActivity>
    private lateinit var activity: UpdateActivity
    private lateinit var dialog: AlertDialog
    private val source = "https://github.com/sstpnk/yandex-mail-lite/releases/download/v0.2.0/app.apk"
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    @Before fun start() {
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        UpdateActivity.checks.set(0); UpdateActivity.result = AppRelease(BuildConfig.VERSION_NAME, source); UpdateActivity.failure = null
        controller = Robolectric.buildActivity(UpdateActivity::class.java).setup(); activity = controller.get()
        fun all() = views(activity.findViewById(android.R.id.content))
        all().filterIsInstance<TextView>().first { it.text == "Посмотреть интерфейс без входа" }.performClick()
        all().first { it.contentDescription == "Открыть меню" }.performClick()
        (all().filterIsInstance<TextView>().first { it.text == "О приложении" }.parent as View).performClick()
        dialog = ShadowAlertDialog.getLatestAlertDialog()
    }
    @After fun stop() { ShadowAlertDialog.getLatestAlertDialog()?.dismiss(); dialog.dismiss(); controller.pause().stop().destroy() }
    private fun awaitResult(): AlertDialog {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (ShadowAlertDialog.getLatestAlertDialog() === dialog && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        assertNotSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
        return ShadowAlertDialog.getLatestAlertDialog()
    }
    @Test fun aboutHasExactCopyAndUpdateToTheLeftWithoutAutomaticRequests() {
        assertEquals("Я.Почта ${BuildConfig.VERSION_NAME}\nЛегкий клиент для Яндекс Почты. Без рекламы и аналитики", dialog.findViewById<TextView>(android.R.id.message).text.toString())
        assertEquals("Обновить", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
        assertEquals("Понятно", dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        val root = dialog.window!!.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST)); root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        assertTrue(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).left < dialog.getButton(AlertDialog.BUTTON_POSITIVE).left)
        assertEquals(0, UpdateActivity.checks.get())
    }
    @Test fun currentVersionIsReportedWithoutOpeningABrowser() {
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        assertTrue(awaitResult().findViewById<TextView>(android.R.id.message).text.toString().contains("актуальная версия"))
        assertNull(shadowOf(activity).nextStartedActivity)
    }
    @Test fun newerVersionRequiresConfirmationBeforeDownloading() {
        UpdateActivity.result = AppRelease("0.2.0", source)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        val result = awaitResult(); assertEquals("Скачать APK", result.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertNull(shadowOf(activity).nextStartedActivity)
        result.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action); assertEquals(source, intent.dataString)
    }
    @Test fun missingReleaseHasAnExplanation() {
        UpdateActivity.result = null; dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        assertEquals("Опубликованных релизов пока нет", awaitResult().findViewById<TextView>(android.R.id.message).text.toString())
    }
    @Test fun failedCheckCanBeRetried() {
        UpdateActivity.failure = ReleaseUpdateException("GitHub временно недоступен")
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        assertEquals("GitHub временно недоступен", awaitResult().findViewById<TextView>(android.R.id.message).text.toString())
        assertTrue(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled)
    }
}
