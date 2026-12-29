package tech.stpnk.yamail

import android.content.Context
import android.graphics.Canvas
import android.webkit.WebView

/** One vertical scroller owns the whole letter, including its HTML and attachments. */
internal class MailBodyWebView(context: Context) : WebView(context) {
    private var lastContentHeight = -1
    private var resizePending = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Images and web fonts can change the document height after onPageFinished.
        // Chromium owns wrap-content measurement. Multiplying contentHeight by the
        // zoom/density here feeds the viewport back into layout and grows blank pages.
        if (!resizePending && contentHeight != lastContentHeight) {
            lastContentHeight = contentHeight
            resizePending = true
            postOnAnimation { resizePending = false; requestLayout() }
        }
    }
}
