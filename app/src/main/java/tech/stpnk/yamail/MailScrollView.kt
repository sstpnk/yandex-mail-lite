package tech.stpnk.yamail

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ScrollView
import kotlin.math.abs

// These views are constructed in code with their required actions.
@SuppressLint("ViewConstructor")
class MailScrollView(context: Context, private val refresh: () -> Unit, private val nearEnd: () -> Unit) : ScrollView(context) {
    private var startX = 0f
    private var startY = 0f
    private var pulling = false
    private var atTop = false
    private val threshold = 72 * resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = event.x; startY = event.y; atTop = scrollY == 0; pulling = false }
            MotionEvent.ACTION_MOVE -> if (atTop && event.y - startY > slop && event.y - startY > abs(event.x - startX) * 1.3f) {
                pulling = true; return true
            }
        }
        return super.onInterceptTouchEvent(event)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!pulling) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            pulling = false; if (event.y - startY >= threshold) refresh(); performClick()
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) pulling = false
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) { super.onScrollChanged(x, y, oldX, oldY); checkEnd() }
    fun checkEnd() {
        if (childCount > 0 && height > 0 && getChildAt(0).height - scrollY - height < 240 * resources.displayMetrics.density) nearEnd()
    }
}
