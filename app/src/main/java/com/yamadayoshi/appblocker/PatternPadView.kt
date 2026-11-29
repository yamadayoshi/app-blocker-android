package com.yamadayoshi.appblocker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as M
import com.google.android.material.color.MaterialColors
import kotlin.math.hypot

/**
 * 3x3 grid for drawing the unlock pattern. Dots are numbered 0 to 8 (row by
 * row) and the pattern is sent to [onSubmit] as that sequence, e.g. "03678".
 */
class PatternPadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SecretPadView(context, attrs) {

    override var errorText = context.getString(R.string.pattern_incorrect)

    /** Fewest dots accepted. Unlock screens keep the old minimum; creating a pattern uses [MIN_POINTS]. */
    var minPoints = ENTRY_MIN_POINTS

    private val grid = Grid(context)

    init {
        addView(message, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })
        addView(grid, LayoutParams(dp(280), dp(280)))
    }

    override fun reset() {
        message.text = ""
        grid.clear()
        refreshLockout()
    }

    override fun setInputEnabled(enabled: Boolean) {
        grid.isEnabled = enabled
        grid.alpha = if (enabled) 1f else 0.35f
        if (!enabled) grid.clear()
    }

    private fun submit(sequence: List<Int>) {
        if (sequence.size < minPoints) {
            message.text = context.getString(R.string.pattern_min, minPoints)
            grid.showError()
            return
        }
        val accepted = trySubmit(sequence.joinToString(""))
        if (accepted) grid.clear() else grid.showError()
    }

    private inner class Grid(context: Context) : View(context) {
        private val selected = mutableListOf<Int>()
        private var fingerX = -1f
        private var fingerY = -1f
        private var error = false
        private val clearRunnable = Runnable { clear() }

        private val primary = MaterialColors.getColor(this, M.attr.colorPrimary)
        private val errorColor = MaterialColors.getColor(this, M.attr.colorError)
        private val idleColor = MaterialColors.getColor(this, M.attr.colorOutline)

        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(6).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        private val cell get() = width / 3f
        private fun cx(i: Int) = cell * (i % 3) + cell / 2
        private fun cy(i: Int) = cell * (i / 3) + cell / 2

        fun clear() {
            removeCallbacks(clearRunnable)
            selected.clear()
            error = false
            fingerX = -1f
            invalidate()
        }

        fun showError() {
            error = true
            fingerX = -1f
            performHapticFeedback(
                if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT
                else HapticFeedbackConstants.LONG_PRESS
            )
            invalidate()
            postDelayed(clearRunnable, 900)
        }

        override fun onDraw(canvas: Canvas) {
            val active = if (error) errorColor else primary

            if (selected.isNotEmpty()) {
                path.reset()
                path.moveTo(cx(selected[0]), cy(selected[0]))
                selected.drop(1).forEach { path.lineTo(cx(it), cy(it)) }
                if (fingerX >= 0) path.lineTo(fingerX, fingerY)
                linePaint.color = ColorUtils.setAlphaComponent(active, 170)
                canvas.drawPath(path, linePaint)
            }

            for (i in 0 until 9) {
                if (i in selected) {
                    dotPaint.color = ColorUtils.setAlphaComponent(active, 40)
                    canvas.drawCircle(cx(i), cy(i), dp(28).toFloat(), dotPaint)
                    dotPaint.color = active
                    canvas.drawCircle(cx(i), cy(i), dp(11).toFloat(), dotPaint)
                } else {
                    dotPaint.color = idleColor
                    canvas.drawCircle(cx(i), cy(i), dp(6).toFloat(), dotPaint)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isEnabled) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    clear()
                    message.text = ""
                    parent.requestDisallowInterceptTouchEvent(true)
                    track(event.x, event.y)
                }
                MotionEvent.ACTION_MOVE -> track(event.x, event.y)
                MotionEvent.ACTION_UP -> {
                    fingerX = -1f
                    invalidate()
                    if (selected.isNotEmpty()) submit(selected.toList())
                }
                MotionEvent.ACTION_CANCEL -> clear()
            }
            return true
        }

        private fun track(x: Float, y: Float) {
            fingerX = x
            fingerY = y
            val hit = (0 until 9).firstOrNull { hypot(x - cx(it), y - cy(it)) < cell * 0.3f }
            if (hit != null && hit !in selected) {
                // When skipping a dot in a straight line (e.g. 0 → 2), the middle one is added too
                selected.lastOrNull()?.let { last ->
                    middle(last, hit)?.let { if (it !in selected) selected += it }
                }
                selected += hit
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            invalidate()
        }

        private fun middle(a: Int, b: Int): Int? {
            val (ar, ac) = a / 3 to a % 3
            val (br, bc) = b / 3 to b % 3
            if ((ar + br) % 2 != 0 || (ac + bc) % 2 != 0) return null
            return (ar + br) / 2 * 3 + (ac + bc) / 2
        }
    }

    companion object {
        /** Minimum dots for new patterns. */
        const val MIN_POINTS = 6
        /** Minimum accepted when unlocking (patterns created before the 6-dot rule). */
        const val ENTRY_MIN_POINTS = 4
    }
}
