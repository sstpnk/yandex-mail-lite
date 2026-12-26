package tech.stpnk.yamail

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

enum class MailIcon { MENU, SEARCH, COMPOSE, CALENDAR, BACK, CLOSE, MORE, REFRESH, INBOX, NEWS, SOCIAL,
    ATTACHMENT, SENT, TRASH, SPAM, DRAFT, IMPORTANT, UNREAD, SETTINGS, LOGOUT, ADD, CHEVRON, FOLDER, INFO, CHECK, ARCHIVE, ALL_INBOXES, REPLY, FORWARD, TAG, PRINT }

class MailIconDrawable(private val icon: MailIcon, private val color: Int, private val filled: Boolean = false) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private var opacity = 255
    private fun line(canvas: Canvas, vararg points: Float) {
        val path = Path().apply { moveTo(points[0], points[1]); for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1]) }
        canvas.drawPath(path, paint)
    }
    override fun draw(canvas: Canvas) {
        val checkpoint = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paint.color = color; paint.alpha = opacity; paint.style = Paint.Style.STROKE
        when (icon) {
            MailIcon.MENU -> { line(canvas, 3f, 5f, 21f, 5f); line(canvas, 3f, 12f, 21f, 12f); line(canvas, 3f, 19f, 21f, 19f) }
            MailIcon.SEARCH -> { canvas.drawCircle(10.5f, 10.5f, 7f, paint); line(canvas, 16f, 16f, 22f, 22f) }
            MailIcon.COMPOSE, MailIcon.DRAFT -> {
                val path = Path().apply { moveTo(4f, 16f); lineTo(16.5f, 3.5f); lineTo(20.5f, 7.5f); lineTo(8f, 20f); lineTo(3f, 21f); close() }
                if (icon == MailIcon.DRAFT) paint.style = Paint.Style.FILL
                canvas.drawPath(path, paint); paint.style = Paint.Style.STROKE; line(canvas, 14f, 6f, 18f, 10f)
                if (icon == MailIcon.COMPOSE) line(canvas, 11f, 4f, 3f, 4f, 3f, 21f, 20f, 21f, 20f, 13f)
            }
            MailIcon.CALENDAR -> { canvas.drawRoundRect(RectF(3f, 5f, 21f, 22f), 1f, 1f, paint); line(canvas, 3f, 10f, 21f, 10f); line(canvas, 7f, 2f, 7f, 7f); line(canvas, 17f, 2f, 17f, 7f) }
            MailIcon.CHECK -> line(canvas, 4f, 12f, 9f, 17f, 21f, 5f)
            MailIcon.ARCHIVE, MailIcon.ALL_INBOXES -> {
                canvas.drawRoundRect(RectF(3f, 4f, 21f, 9f), 1f, 1f, paint)
                line(canvas, 5f, 9f, 5f, 21f, 19f, 21f, 19f, 9f); line(canvas, 10f, 13f, 14f, 13f)
            }
            MailIcon.REPLY -> { line(canvas, 10f, 3f, 2f, 11f, 10f, 19f, 10f, 13f); canvas.drawPath(Path().apply { moveTo(10f, 7f); cubicTo(19f, 7f, 22f, 12f, 22f, 20f); cubicTo(18f, 14f, 15f, 13f, 10f, 13f) }, paint) }
            MailIcon.FORWARD -> { line(canvas, 14f, 3f, 22f, 11f, 14f, 19f, 14f, 13f); canvas.drawPath(Path().apply { moveTo(14f, 7f); cubicTo(5f, 7f, 2f, 12f, 2f, 20f); cubicTo(6f, 14f, 9f, 13f, 14f, 13f) }, paint) }
            MailIcon.TAG -> { canvas.drawPath(Path().apply { moveTo(3f, 5f); lineTo(16f, 5f); lineTo(22f, 12f); lineTo(16f, 19f); lineTo(3f, 19f); close() }, paint); canvas.drawCircle(15f, 12f, 1.5f, paint) }
            MailIcon.PRINT -> { canvas.drawRoundRect(RectF(2f, 8f, 22f, 19f), 1f, 1f, paint); canvas.drawRect(6f, 2f, 18f, 8f, paint); canvas.drawRect(6f, 14f, 18f, 23f, paint) }
            MailIcon.BACK -> line(canvas, 15f, 3f, 6f, 12f, 15f, 21f)
            MailIcon.CLOSE -> { line(canvas, 5f, 5f, 19f, 19f); line(canvas, 19f, 5f, 5f, 19f) }
            MailIcon.MORE -> { paint.style = Paint.Style.FILL; for (y in listOf(5f, 12f, 19f)) canvas.drawCircle(12f, y, 1.5f, paint) }
            MailIcon.REFRESH -> { canvas.drawArc(RectF(4f, 4f, 20f, 20f), 35f, 300f, false, paint); line(canvas, 16f, 3f, 21f, 4f, 20f, 9f) }
            MailIcon.INBOX, MailIcon.UNREAD, MailIcon.NEWS -> {
                if (icon == MailIcon.NEWS) { line(canvas, 5f, 2f, 19f, 2f); line(canvas, 3f, 5f, 21f, 5f) }
                val top = if (icon == MailIcon.NEWS) 8f else 5f
                if (filled) {
                    paint.style = Paint.Style.FILL
                    val shape = Path().apply {
                        fillType = Path.FillType.EVEN_ODD; addRoundRect(RectF(2f, top, 22f, 21f), 1.5f, 1.5f, Path.Direction.CW)
                        moveTo(4f, top + 1.5f); lineTo(20f, top + 1.5f); lineTo(12f, top + 8f); close()
                    }
                    canvas.drawPath(shape, paint)
                } else { canvas.drawRoundRect(RectF(2f, top, 22f, 21f), 1.5f, 1.5f, paint); line(canvas, 3f, top + 1f, 12f, top + 8f, 21f, top + 1f) }
            }
            MailIcon.SOCIAL -> { if (filled) paint.style = Paint.Style.FILL; canvas.drawRoundRect(RectF(2f, 3f, 19f, 16f), 1.5f, 1.5f, paint); canvas.drawPath(Path().apply { moveTo(5f, 15f); lineTo(5f, 21f); lineTo(11f, 15f); close() }, paint); paint.style = Paint.Style.STROKE; line(canvas, 21f, 7f, 23f, 7f, 23f, 20f, 18f, 20f) }
            MailIcon.ATTACHMENT -> {
                val path = Path().apply { moveTo(8f, 17f); lineTo(17f, 8f); cubicTo(20f, 5f, 16f, 1f, 13f, 4f); lineTo(3f, 14f); cubicTo(-2f, 19f, 5f, 26f, 10f, 21f); lineTo(21f, 10f) }
                canvas.drawPath(path, paint)
            }
            MailIcon.SENT -> { val p = Path().apply { moveTo(2f, 9f); lineTo(22f, 2f); lineTo(15f, 22f); lineTo(10f, 14f); close() }; canvas.drawPath(p, paint); line(canvas, 10f, 14f, 22f, 2f) }
            MailIcon.TRASH -> { if (filled) paint.style = Paint.Style.FILL; canvas.drawRoundRect(RectF(5f, 7f, 19f, 22f), 1.5f, 1.5f, paint); paint.style = Paint.Style.STROKE; line(canvas, 2f, 7f, 22f, 7f); canvas.drawArc(RectF(8f, 1f, 16f, 12f), 180f, 180f, false, paint) }
            MailIcon.SPAM -> { if (filled) paint.style = Paint.Style.FILL; val p = Path().apply { moveTo(3f, 3f); lineTo(19f, 3f); lineTo(21f, 13f); lineTo(15f, 13f); lineTo(14f, 22f); lineTo(11f, 22f); lineTo(8f, 14f); lineTo(3f, 14f); close() }; canvas.drawPath(p, paint) }
            MailIcon.IMPORTANT -> { paint.style = Paint.Style.FILL; canvas.drawPath(Path().apply { moveTo(5f, 2f); lineTo(19f, 2f); lineTo(19f, 23f); lineTo(12f, 18f); lineTo(5f, 23f); close() }, paint) }
            MailIcon.SETTINGS -> {
                canvas.drawCircle(12f, 12f, 7f, paint); canvas.drawCircle(12f, 12f, 3f, paint)
                for (i in 0..7) { canvas.save(); canvas.rotate(i * 45f, 12f, 12f); line(canvas, 12f, 1f, 12f, 5f); canvas.restore() }
            }
            MailIcon.LOGOUT -> { line(canvas, 9f, 3f, 3f, 3f, 3f, 21f, 9f, 21f); line(canvas, 9f, 12f, 23f, 12f); line(canvas, 17f, 6f, 23f, 12f, 17f, 18f) }
            MailIcon.ADD -> { line(canvas, 12f, 3f, 12f, 21f); line(canvas, 3f, 12f, 21f, 12f) }
            MailIcon.CHEVRON -> line(canvas, 5f, 8f, 12f, 15f, 19f, 8f)
            MailIcon.FOLDER -> canvas.drawPath(Path().apply { moveTo(2f, 7f); lineTo(2f, 4f); lineTo(9f, 4f); lineTo(12f, 7f); lineTo(22f, 7f); lineTo(22f, 21f); lineTo(2f, 21f); close() }, paint)
            MailIcon.INFO -> { canvas.drawCircle(12f, 12f, 10f, paint); line(canvas, 12f, 11f, 12f, 18f); paint.style = Paint.Style.FILL; canvas.drawCircle(12f, 6f, 1f, paint) }
        }
        canvas.restoreToCount(checkpoint)
    }
    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
