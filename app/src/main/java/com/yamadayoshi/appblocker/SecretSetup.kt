package com.yamadayoshi.appblocker

import android.content.Context

/**
 * Two-step creation of a PIN or pattern (enter, then confirm), shared by the
 * first-run setup screen and the "change PIN or pattern" dialog.
 *
 * [onStep] is called with the title and message to show for the current step
 * (and whether it's the first one: entering the secret, not confirming it);
 * [onSaved] after the secret is stored.
 */
class SecretSetup(
    private val context: Context,
    private val prefs: Prefs,
    private val type: String,
    private val onStep: (title: String, message: String, firstStep: Boolean) -> Unit,
    private val onSaved: () -> Unit,
) {
    private val isPattern = type == Prefs.LOCK_PATTERN
    private var first: String? = null

    /** Wires [input] to this flow and shows the first step. */
    fun attach(input: SecretInput) {
        when (input) {
            is PinPadView -> input.minLength = PinPadView.MIN_LENGTH
            is PatternPadView -> input.minPoints = PatternPadView.MIN_POINTS
        }
        // Creating a secret isn't an unlock attempt: no lockout here
        input.lockoutRemaining = { 0L }
        input.reset()
        first = null
        input.onSubmit = { secret -> submit(input, secret) }
        showFirstStep()
    }

    private fun submit(input: SecretInput, secret: String): Boolean = when {
        first == null && !isPattern && PinRules.isWeak(secret) -> {
            input.errorText = context.getString(R.string.pin_too_easy)
            false
        }
        first == null -> {
            first = secret
            onStep(
                context.getString(if (isPattern) R.string.confirm_pattern else R.string.confirm_pin),
                context.getString(if (isPattern) R.string.confirm_pattern_msg else R.string.confirm_pin_msg),
                false,
            )
            true
        }
        secret == first -> {
            prefs.setSecret(type, secret)
            onSaved()
            true
        }
        else -> {
            first = null
            input.errorText = context.getString(R.string.lock_mismatch)
            showFirstStep()
            false
        }
    }

    private fun showFirstStep() = onStep(
        context.getString(if (isPattern) R.string.new_pattern else R.string.new_pin),
        if (isPattern) context.getString(R.string.pattern_rule, PatternPadView.MIN_POINTS)
        else context.getString(R.string.pin_rule, PinPadView.MIN_LENGTH, PinPadView.MAX_LENGTH),
        true,
    )
}
