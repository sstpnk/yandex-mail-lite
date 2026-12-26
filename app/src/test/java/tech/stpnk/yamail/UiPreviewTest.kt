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
@Config(sdk = [28], qualifiers = "w393dp-h760dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiPreviewTest {
    @Test fun render() {
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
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
        all().first { it.contentDescription == "Открыть меню" }.performClick()
        snapshot("drawer")
        activity.onBackPressedDispatcher.onBackPressed()
        all().first { it.contentDescription == "Написать" }.performClick()
        all().filterIsInstance<EditText>().first { it.contentDescription == "Кому" }.setText("Алексей Иванов")
        all().filterIsInstance<EditText>().first { it.contentDescription == "Тема" }.setText("Тема письма")
        all().filterIsInstance<EditText>().first { it.contentDescription == "Текст письма" }.setText("Текст письма")
        snapshot("compose")
        controller.pause().stop().destroy()
    }
}
