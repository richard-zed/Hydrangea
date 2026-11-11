package rip.failed.hydrangea

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/**
 * Thin grab strip that lives above the system gesture area. Tap or hold summons the ring.
 * Deliberately a plain View: no Compose, no composition lifecycle, negligible cost sitting
 * on screen permanently.
 */
@SuppressLint("ViewConstructor")
class HomeBarView(context: Context, private val onSummon: () -> Unit) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.FILL
    }

    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var fired = false

    override fun onDraw(canvas: Canvas) {
        // Hairline pill, centred. The strip itself is kept taller than this so the touch
        // target stays usable, but nothing visible fills that height.
        val h = dp(2.5f).coerceAtMost(height * 0.5f)
        val w = width * 0.16f
        val l = (width - w) / 2f
        val t = (height - h) / 2f
        canvas.drawRoundRect(l, t, l + w, t + h, h / 2f, h / 2f, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAt = System.currentTimeMillis()
                downX = event.x
                downY = event.y
                fired = false
                // Haptic lands on touch so the bar feels live immediately; the summon
                // itself waits for release, which is what distinguishes a tap from a swipe.
                performHapticFeedback(
                    android.view.HapticFeedbackConstants.KEYBOARD_TAP,
                    android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING,
                )
                return true
            }
            MotionEvent.ACTION_UP -> {
                val moved = kotlin.math.hypot(event.x - downX, event.y - downY)
                // A tap, or a hold that did not drift — both summon. Drift means the user is
                // swiping, which belongs to the system, so swallow it and do nothing.
                if (!fired && moved < dp(24f)) {
                    fired = true
                    onSummon()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density
}
