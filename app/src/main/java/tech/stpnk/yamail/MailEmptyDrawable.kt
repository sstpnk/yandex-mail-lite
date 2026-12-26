package tech.stpnk.yamail

import android.graphics.*
import android.graphics.drawable.Drawable

class MailEmptyDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(52, 52, 57) }
    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 128f, bounds.height() / 128f)
        val path = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRoundRect(RectF(6f, 6f, 122f, 122f), 20f, 20f, Path.Direction.CW)
            moveTo(20f, 22f); quadTo(20f, 19f, 24f, 19f); lineTo(104f, 19f); quadTo(108f, 19f, 108f, 22f)
            lineTo(108f, 84f); lineTo(82f, 84f); cubicTo(77f, 104f, 51f, 104f, 46f, 84f); lineTo(20f, 84f); close()
        }
        canvas.drawPath(path, paint); canvas.restoreToCount(saved)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
