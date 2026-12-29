package tech.stpnk.yamail

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ScrollView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowWebView
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector
import java.util.concurrent.TimeUnit

@Implements(WebView::class)
open class ScaleAwareWebViewShadow : ShadowWebView() {
    @RealObject private lateinit var measuredView: WebView
    @ForType(View::class) interface ViewMeasure {
        @Direct fun setMeasuredDimension(width: Int, height: Int)
    }
    companion object { var contentScale = 3f }
    @Implementation protected fun getScale() = contentScale
    // Emulate Chromium's intrinsic wrap-content measurement, which its fake provider omits.
    @Implementation protected fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val desired = kotlin.math.ceil(measuredView.contentHeight * contentScale.toDouble()).toInt()
        val height = when (View.MeasureSpec.getMode(heightSpec)) {
            View.MeasureSpec.EXACTLY -> View.MeasureSpec.getSize(heightSpec)
            View.MeasureSpec.AT_MOST -> desired.coerceAtMost(View.MeasureSpec.getSize(heightSpec))
            else -> desired
        }
        reflector(ViewMeasure::class.java, measuredView).setMeasuredDimension(View.MeasureSpec.getSize(widthSpec), height)
    }
}

@Implements(WebView::class)
class LongDocumentWebViewShadow : ScaleAwareWebViewShadow() {
    @RealObject private lateinit var realView: WebView
    @ForType(View::class) interface ViewFrame {
        @Direct fun setFrame(left: Int, top: Int, right: Int, bottom: Int): Boolean
    }
    companion object { var cssHeight = 6000 }
    @Implementation protected fun getContentHeight() = cssHeight
    // Robolectric's fake WebView provider doesn't apply the delegate's frame.
    @Implementation protected fun setFrame(left: Int, top: Int, right: Int, bottom: Int) =
        reflector(ViewFrame::class.java, realView).setFrame(left, top, right, bottom)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h760dp-xxhdpi", shadows = [LongDocumentWebViewShadow::class])
class MailReaderLayoutTest {
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    @Test fun longHtmlAndItsLastLineScrollAboveTheFloatingButtons() {
        RuntimeEnvironment.getApplication().getSharedPreferences("mail", 0).edit().clear().commit()
        InteractionActivity.empty = false; InteractionActivity.threaded = false
        InteractionActivity.accounts = listOf(MailAccount("a", "a@example.invalid", "synthetic=value", "1", "key", "in"))
        LongDocumentWebViewShadow.cssHeight = 6000
        ScaleAwareWebViewShadow.contentScale = 3f
        val controller = Robolectric.buildActivity(InteractionActivity::class.java).setup()
        try {
            val activity = controller.get()
            fun views() = descendants(activity.findViewById(android.R.id.content))
            fun await(condition: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (!condition() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.yield() }
                assertTrue(condition())
            }
            await { views().any { it.tag is MailRef } }
            views().first { it.tag is MailRef }.performClick()
            await { views().any { it is MailBodyWebView } }
            val root = activity.findViewById<View>(android.R.id.content)
            val html = views().filterIsInstance<MailBodyWebView>().single()
            val scroll = views().first { it.contentDescription == "Содержимое письма" } as ScrollView
            val actions = views().first { it.contentDescription == "Действия с письмом" }
            fun layout() {
                shadowOf(Looper.getMainLooper()).idle()
                descendants(root).forEach { it.forceLayout() }
                root.measure(View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2280, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 1179, 2280)
            }
            layout()
            assertTrue("HTML height=${html.height}, measured=${html.measuredHeight}, CSS=${html.contentHeight}, scroll=${scroll.height}, root=${root.height}", html.height >= 18000)
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            assertTrue(scroll.scrollY > 12000)
            val documentPosition = IntArray(2); val actionsPosition = IntArray(2)
            html.getLocationInWindow(documentPosition); actions.getLocationInWindow(actionsPosition)
            assertTrue(documentPosition[1] + html.height <= actionsPosition[1] - 48)
            // A late image or overview-scale change must not leave the old fixed viewport.
            LongDocumentWebViewShadow.cssHeight = 10000; ScaleAwareWebViewShadow.contentScale = 2f; html.requestLayout(); layout()
            assertEquals(20000, html.height)
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            html.getLocationInWindow(documentPosition); actions.getLocationInWindow(actionsPosition)
            assertTrue(documentPosition[1] + html.height <= actionsPosition[1] - 48)
        } finally { controller.pause().stop().destroy(); LongDocumentWebViewShadow.cssHeight = 6000; ScaleAwareWebViewShadow.contentScale = 3f }
    }
}
