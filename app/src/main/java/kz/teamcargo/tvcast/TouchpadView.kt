package kz.teamcargo.tvcast

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** Тачпад: водите пальцем — курсор, тап — клик, правая полоса — прокрутка. */
class TouchpadView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var onMove: ((Float, Float) -> Unit)? = null
    var onClick: (() -> Unit)? = null
    var onScroll: ((Float) -> Unit)? = null

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#262B3A") }
    private val strip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#333A4E") }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8A90A0"); textAlign = Paint.Align.CENTER
        textSize = 14 * resources.displayMetrics.scaledDensity
    }
    private val rect = RectF()
    private var lx = 0f
    private var ly = 0f
    private var downT = 0L
    private var total = 0f
    private var scrollMode = false

    override fun onDraw(canvas: Canvas) {
        val r = 16 * resources.displayMetrics.density
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, r, r, bg)
        rect.set(width * 0.84f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, r, r, strip)
        canvas.drawText("Тачпад: водите пальцем, тап = клик", width * 0.42f, height / 2f, txt)
        canvas.drawText("⇅", width * 0.92f, height / 2f, txt)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lx = e.x; ly = e.y; downT = e.eventTime; total = 0f
                scrollMode = e.x > width * 0.84f
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - lx
                val dy = e.y - ly
                lx = e.x; ly = e.y
                total += abs(dx) + abs(dy)
                if (scrollMode) onScroll?.invoke(-dy) else onMove?.invoke(dx, dy)
            }
            MotionEvent.ACTION_UP -> {
                if (!scrollMode && total < 24 && e.eventTime - downT < 300) {
                    performClick()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onClick?.invoke()
        return true
    }
}
