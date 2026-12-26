package tech.stpnk.yamail

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

// These views are constructed in code with their required actions.
@SuppressLint("ViewConstructor")
class MailSwipeRow(context: Context, private val content: View, right: View, left: View,
                   private val enabled: () -> Boolean, private val markRead: () -> Unit) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val rightWidth = (148 * resources.displayMetrics.density).toInt()
    private val leftWidth = (196 * resources.displayMetrics.density).toInt()
    private var startX = 0f
    private var startY = 0f
    private var origin = 0f
    private var dragging = false
    init {
        clipChildren = true
        addView(right, LayoutParams(rightWidth, -1, android.view.Gravity.START))
        addView(left, LayoutParams(leftWidth, -1, android.view.Gravity.END))
        addView(content, LayoutParams(-1, -2))
    }
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!enabled()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX = event.x; startY = event.y; origin = content.translationX; dragging = false }
            MotionEvent.ACTION_MOVE -> if (abs(event.x - startX) > slop && abs(event.x - startX) > abs(event.y - startY) * 1.3f) {
                dragging = true; parent.requestDisallowInterceptTouchEvent(true); return true
            }
        }
        return false
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!enabled()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> content.translationX = (origin + event.x - startX).coerceIn(-leftWidth.toFloat(), rightWidth.toFloat())
            MotionEvent.ACTION_UP -> {
                val distance = origin + event.x - startX
                if (distance > width * 0.72f) { close(); markRead() }
                else reveal(when { distance > rightWidth / 3 -> 1; distance < -leftWidth / 3 -> -1; else -> 0 })
                parent.requestDisallowInterceptTouchEvent(false); dragging = false; performClick()
            }
            MotionEvent.ACTION_CANCEL -> { close(); dragging = false; parent.requestDisallowInterceptTouchEvent(false) }
        }
        return true
    }
    fun reveal(direction: Int) {
        content.animate().translationX(when { direction > 0 -> rightWidth.toFloat(); direction < 0 -> -leftWidth.toFloat(); else -> 0f }).setDuration(140).start()
    }
    fun close() = reveal(0)
    override fun performClick(): Boolean { super.performClick(); return true }
}
