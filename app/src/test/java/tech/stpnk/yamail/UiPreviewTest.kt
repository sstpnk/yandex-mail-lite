package tech.stpnk.yamail

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import android.widget.EditText
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h760dp-xxhdpi", shadows = [ScaleAwareWebViewShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiPreviewTest {
    @Test fun render() {
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        var activity: MainActivity = controller.get()
        val directory = File(System.getProperty("yamail.uiPreviewDir")!!).apply { mkdirs() }
        fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
        fun snapshot(name: String) {
            shadowOf(Looper.getMainLooper()).idle()
            val root = activity.findViewById<View>(android.R.id.content)
            root.measure(View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2280, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1179, 2280)
            val bitmap = Bitmap.createBitmap(1179, 2280, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply { drawColor(Color.rgb(18, 18, 18)); root.draw(this) }
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fun all() = views(activity.findViewById(android.R.id.content))
        all().filterIsInstance<TextView>().first { it.text == "Посмотреть интерфейс без входа" }.performClick()
        snapshot("inbox")
        all().first { (it.tag as? MailRef)?.mid == "demo-2" }.performLongClick()
        all().first { (it.tag as? MailRef)?.mid == "demo-1" }.performClick()
        snapshot("selection")
        activity.onBackPressedDispatcher.onBackPressed()
        all().filterIsInstance<MailSwipeRow>().first().reveal(-1)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        snapshot("swipe-left")
        all().filterIsInstance<MailSwipeRow>().first().reveal(1)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        snapshot("swipe-right")
        all().filterIsInstance<MailSwipeRow>().first().close()
        all().first { it.contentDescription == "Открыть меню" }.performClick()
        snapshot("drawer")
        val iconList = listOf(MailIcon.INBOX, MailIcon.NEWS, MailIcon.SOCIAL, MailIcon.ATTACHMENT, MailIcon.SENT, MailIcon.TRASH,
            MailIcon.SPAM, MailIcon.DRAFT, MailIcon.ARCHIVE, MailIcon.IMPORTANT, MailIcon.UNREAD, MailIcon.MAILING_MANAGE, MailIcon.SETTINGS, MailIcon.LOGOUT, MailIcon.BROOM)
        val gallery = Bitmap.createBitmap(900, 420, Bitmap.Config.ARGB_8888)
        val galleryCanvas = Canvas(gallery).apply { drawColor(Color.rgb(45, 55, 78)) }
        val caption = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.LTGRAY; textSize = 14f; textAlign = android.graphics.Paint.Align.CENTER }
        iconList.forEachIndexed { index, icon ->
            val x = index % 8 * 112 + 30; val y = index / 8 * 180 + 26
            MailIconDrawable(icon, if (index < 4) Color.rgb(66, 174, 218) else Color.rgb(177, 183, 197), true).apply {
                setBounds(x, y, x + 52, y + 52); draw(galleryCanvas)
            }
            galleryCanvas.drawText(icon.name, x + 26f, y + 90f, caption)
        }
        File(directory, "icons-menu.png").outputStream().use { gallery.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val notificationPreview = Bitmap.createBitmap(480, 160, Bitmap.Config.ARGB_8888)
        val notificationCanvas = Canvas(notificationPreview).apply { drawColor(Color.rgb(18, 18, 18)) }
        listOf(24, 48, 96).forEachIndexed { index, size ->
            activity.getDrawable(R.drawable.ic_mail)!!.mutate().apply {
                setTint(Color.WHITE); setBounds(32 + index * 144, 32, 32 + index * 144 + size, 32 + size)
                draw(notificationCanvas)
            }
        }
        File(directory, "notification-icon.png").outputStream().use { notificationPreview.compress(Bitmap.CompressFormat.PNG, 100, it) }
        (all().filterIsInstance<TextView>().first { it.text == "Управление рассылками" }.parent as View).performClick()
        snapshot("mailings")
        all().first { it.contentDescription == "Рассылка: Новости проекта" }.performClick()
        snapshot("mailing-detail")
        activity.onBackPressedDispatcher.onBackPressed()
        activity.onBackPressedDispatcher.onBackPressed()
        all().first { it.contentDescription == "Написать" }.performClick()
        all().filterIsInstance<EditText>().first { it.contentDescription == "Кому" }.setText("Алексей Иванов")
        all().filterIsInstance<EditText>().first { it.contentDescription == "Тема" }.setText("Тема письма")
        all().filterIsInstance<EditText>().first { it.contentDescription == "Текст письма" }.setText("Текст письма")
        snapshot("compose")
        controller.pause().stop().destroy()
        InteractionActivity.empty = true
        val emptyController = Robolectric.buildActivity(InteractionActivity::class.java).setup()
        activity = emptyController.get()
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8)
        while (!all().filterIsInstance<android.widget.ImageView>().any { it.drawable is MailEmptyDrawable } && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle(); Thread.yield()
        }
        org.junit.Assert.assertTrue(all().filterIsInstance<android.widget.ImageView>().any { it.drawable is MailEmptyDrawable })
        snapshot("empty")
        emptyController.pause().stop().destroy(); InteractionActivity.empty = false
        val readerController = Robolectric.buildActivity(InteractionActivity::class.java).setup()
        activity = readerController.get()
        val readerDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8)
        while (all().none { it.tag is MailRef } && System.nanoTime() < readerDeadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        all().first { it.tag is MailRef }.performClick()
        while (all().none { it.contentDescription == "Действия с письмом" } && System.nanoTime() < readerDeadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        snapshot("reader")
        all().first { it.contentDescription == "Перевести письмо" }.performClick()
        val translateDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8)
        while (org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing != true && System.nanoTime() < translateDeadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
        org.junit.Assert.assertTrue(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
        readerController.pause().stop().destroy()
    }
}
