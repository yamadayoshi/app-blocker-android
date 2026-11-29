package com.yamadayoshi.appblocker

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.R as M
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/**
 * Numeric keypad for entering the PIN, with dots showing the digits typed.
 * [onSubmit] receives the PIN when ✓ is tapped and returns whether it was
 * accepted; if not, the dots shake and [errorText] is shown.
 */
class PinPadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SecretPadView(context, attrs) {

    override var errorText = context.getString(R.string.pin_incorrect)

    /**
     * Shortest PIN accepted. Unlock screens keep the old minimum so PINs created
     * before the 6-digit rule still work; creating a PIN uses [MIN_LENGTH].
     */
    var minLength = ENTRY_MIN_LENGTH
        set(v) { field = v; render() }

    private val pin = StringBuilder()
    private val dots = LinearLayout(context)
    private val keyButtons = mutableListOf<MaterialButton>()

    init {
        dots.gravity = Gravity.CENTER
        addView(dots, LayoutParams(LayoutParams.WRAP_CONTENT, dp(20)))

        addView(message, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8); bottomMargin = dp(12)
        })

        val inflater = LayoutInflater.from(context)
        listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf(DEL, "0", OK),
        ).forEach { keys ->
            val row = LinearLayout(context)
            keys.forEach { key ->
                val b = inflater.inflate(R.layout.item_pin_key, row, false) as MaterialButton
                when (key) {
                    DEL -> {
                        b.setIconResource(R.drawable.ic_backspace)
                        b.contentDescription = context.getString(R.string.key_delete)
                        b.setOnLongClickListener { pin.clear(); render(); true }
                    }
                    OK -> {
                        b.setIconResource(R.drawable.ic_check)
                        b.contentDescription = context.getString(R.string.key_confirm)
                    }
                    else -> b.text = key
                }
                b.setOnClickListener { press(key) }
                keyButtons += b
                row.addView(b, LayoutParams(dp(76), dp(76)).apply { setMargins(dp(10), dp(6), dp(10), dp(6)) })
            }
            addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        render()
    }

    /** Clears the typed digits and the error message. */
    override fun reset() {
        pin.clear()
        message.text = ""
        render()
        refreshLockout()
    }

    override fun setInputEnabled(enabled: Boolean) {
        keyButtons.forEach { it.isEnabled = enabled }
        if (!enabled) { pin.clear(); render() }
    }

    private fun press(key: String) {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        when (key) {
            DEL -> if (pin.isNotEmpty()) pin.deleteCharAt(pin.length - 1)
            OK -> return submit()
            else -> if (pin.length < MAX_LENGTH) pin.append(key)
        }
        message.text = ""
        render()
    }

    private fun submit() {
        if (pin.length < minLength) {
            message.text = context.getString(R.string.pin_min, minLength)
            shake()
            return
        }
        val accepted = trySubmit(pin.toString())
        pin.clear()
        if (!accepted) shake()
        render()
    }

    private fun render() {
        dots.removeAllViews()
        val filled = color(M.attr.colorPrimary)
        val outline = color(M.attr.colorOutline)
        repeat(maxOf(minLength, pin.length)) { i ->
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (i < pin.length) setColor(filled)
                    else { setColor(Color.TRANSPARENT); setStroke(dp(2), outline) }
                }
            }
            dots.addView(dot, LayoutParams(dp(14), dp(14)).apply { setMargins(dp(7), 0, dp(7), 0) })
        }
    }

    private fun shake() {
        performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT
            else HapticFeedbackConstants.LONG_PRESS
        )
        ObjectAnimator.ofFloat(dots, "translationX", 0f, 24f, -24f, 16f, -16f, 8f, -8f, 0f)
            .setDuration(400)
            .start()
    }

    private fun color(attr: Int) = MaterialColors.getColor(this, attr)

    companion object {
        private const val DEL = "del"
        private const val OK = "ok"
        /** Minimum length for new PINs. */
        const val MIN_LENGTH = 6
        /** Minimum accepted when unlocking (PINs created before the 6-digit rule). */
        const val ENTRY_MIN_LENGTH = 4
        const val MAX_LENGTH = 12
    }
}
