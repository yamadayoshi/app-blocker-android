package com.yamadayoshi.appblocker

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import java.text.DateFormat
import java.util.Date

/**
 * Notices when blocking stops working (the accessibility service was turned
 * off, or App Blocker was force-stopped, which makes the system turn it off)
 * and when it's back, and queues a Telegram message for each change.
 *
 * Called from several places that run at different moments, so a force-stop is
 * noticed as soon as any part of the app starts again: the notification
 * listener (which Android reconnects by itself), the accessibility service, and
 * app startup.
 */
object BlockingWatch {

    fun isBlockerEnabled(ctx: Context): Boolean {
        val expected = ComponentName(ctx, BlockerService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    /** Compares the current state with the last one reported and alerts on a change. */
    @Synchronized
    fun check(ctx: Context) {
        val prefs = Prefs(ctx)
        // Nothing to warn about before the app is set up
        if (!prefs.hasLock) return
        val on = isBlockerEnabled(ctx)
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())
        when {
            !on && !prefs.blockingOffReported -> {
                prefs.blockingOffReported = true
                TelegramOutbox.add(ctx, ctx.getString(R.string.tg_blocking_off, time))
            }
            on && prefs.blockingOffReported -> {
                prefs.blockingOffReported = false
                TelegramOutbox.add(ctx, ctx.getString(R.string.tg_blocking_on, time))
            }
        }
    }
}
