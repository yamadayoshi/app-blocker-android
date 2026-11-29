package com.yamadayoshi.appblocker

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import com.google.android.material.R as M
import com.google.android.material.color.MaterialColors

/** A secret input (PIN keypad or pattern grid). */
interface SecretInput {
    /** Receives the entered secret and returns whether it was accepted. */
    var onSubmit: ((String) -> Boolean)?
    /** Message shown when [onSubmit] rejects the secret. */
    var errorText: String
    /** How long (ms) until another attempt is allowed; 0 = allowed now. */
    var lockoutRemaining: () -> Long
    fun reset()
}

/**
 * Base for secret inputs: error message and the lockout after too many wrong
 * attempts (with a countdown and input disabled).
 */
abstract class SecretPadView(
    context: Context,
    attrs: AttributeSet?,
) : LinearLayout(context, attrs), SecretInput {

    override var onSubmit: ((String) -> Boolean)? = null
    override var lockoutRemaining: () -> Long = { 0L }

    protected val message = TextView(context)
    private var lockedOut = false
    private val ticker = Runnable { refreshLockout() }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        TextViewCompat.setTextAppearance(message, M.style.TextAppearance_Material3_BodyMedium)
        message.setTextColor(MaterialColors.getColor(this, M.attr.colorError))
        message.gravity = Gravity.CENTER
    }

    /** Enables/disables input (keys or grid) during a lockout. */
    protected abstract fun setInputEnabled(enabled: Boolean)

    /** Submits the secret; returns whether it was accepted and updates the message/lockout. */
    protected fun trySubmit(secret: String): Boolean {
        if (lockedOut) return false
        val accepted = onSubmit?.invoke(secret) ?: false
        if (!accepted) message.text = errorText
        refreshLockout()
        return accepted
    }

    /** Shows the countdown (and disables input) while a lockout is active. */
    protected fun refreshLockout() {
        removeCallbacks(ticker)
        val remaining = lockoutRemaining()
        val now = remaining > 0
        if (now) {
            message.text = context.getString(R.string.lockout_message, formatDuration(remaining))
            postDelayed(ticker, 1000)
        } else if (lockedOut) {
            message.text = ""
        }
        if (now != lockedOut) {
            lockedOut = now
            setInputEnabled(!now)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshLockout()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    protected fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun formatDuration(ms: Long): String {
        val total = (ms + 999) / 1000
        return "%d:%02d".format(total / 60, total % 60)
    }
}
