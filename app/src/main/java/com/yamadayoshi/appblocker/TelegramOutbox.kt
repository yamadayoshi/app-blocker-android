package com.yamadayoshi.appblocker

import android.content.Context
import org.json.JSONArray

/**
 * Text messages waiting to be sent to Telegram (e.g. "blocking was turned off").
 * Stored on disk so they survive the app being killed; sent by
 * [TelegramAlertWorker] together with intruder records.
 */
object TelegramOutbox {
    private const val PREFS = "telegram_outbox"
    private const val KEY = "messages"

    /** Queues [text] and schedules sending. Does nothing if Telegram isn't set up. */
    fun add(ctx: Context, text: String) {
        if (Prefs(ctx).telegram() == null) return
        synchronized(this) { write(ctx, read(ctx) + text) }
        TelegramAlertWorker.schedule(ctx)
    }

    @Synchronized
    fun peek(ctx: Context): List<String> = read(ctx)

    /** Removes the oldest message once it has been sent. */
    @Synchronized
    fun removeFirst(ctx: Context) = write(ctx, read(ctx).drop(1))

    private fun read(ctx: Context): List<String> {
        val json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).map { array.getString(it) }
    }

    private fun write(ctx: Context, messages: List<String>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, JSONArray(messages).toString())
            .commit()
    }
}
