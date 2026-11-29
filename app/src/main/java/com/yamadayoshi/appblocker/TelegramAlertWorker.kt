package com.yamadayoshi.appblocker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Sends pending intruder records to Telegram: first the photo (or a text if
 * there's none), then the location as a map pin. Runs only with internet and
 * keeps retrying until everything is sent, also across app restarts and reboots
 * (WorkManager persists it).
 */
class TelegramAlertWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        val telegram = Prefs(ctx).telegram() ?: return Result.success()
        var pending = false
        val now = System.currentTimeMillis()

        // Status messages (e.g. "blocking was turned off"), oldest first
        for (text in TelegramOutbox.peek(ctx)) {
            if (telegram.sendMessage(text)) TelegramOutbox.removeFirst(ctx) else { pending = true; break }
        }

        for (r in IntruderLog.all(ctx).filter { !it.alertDone }) {
            val age = now - r.time
            if (!r.alertPhotoSent) {
                val photo = IntruderLog.photoFile(ctx, r)
                when {
                    // Wait a little for the photo; send text only if it doesn't come
                    photo == null && age < PHOTO_WAIT_MS -> pending = true
                    sendFirstMessage(telegram, r, photo) ->
                        IntruderLog.update(ctx, r.time) { it.copy(alertPhotoSent = true) }
                    else -> pending = true
                }
            }
            if (!r.alertLocationSent) {
                when {
                    r.lat != null && r.lon != null ->
                        if (telegram.sendLocation(r.lat, r.lon, r.accuracyMeters)) {
                            IntruderLog.update(ctx, r.time) { it.copy(alertLocationSent = true) }
                        } else pending = true
                    // Nothing to send: location off, or no fix in time
                    r.locationOff || age > LOCATION_WAIT_MS ->
                        IntruderLog.update(ctx, r.time) { it.copy(alertLocationSent = true) }
                    else -> pending = true
                }
            }
        }
        return if (pending) Result.retry() else Result.success()
    }

    private fun sendFirstMessage(telegram: Telegram, r: IntruderRecord, photo: java.io.File?): Boolean {
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.time))
        val caption = applicationContext.getString(R.string.tg_alert_caption, time)
        return if (photo != null) telegram.sendPhoto(photo, caption) else telegram.sendMessage(caption)
    }

    companion object {
        private const val WORK_NAME = "telegram-alerts"
        private const val PHOTO_WAIT_MS = 20_000L
        /** A bit longer than IntruderCapture's location search, so a late fix still goes out. */
        private const val LOCATION_WAIT_MS = 90_000L

        /** Queues sending of pending records (no-op if already queued). */
        fun schedule(ctx: Context) {
            if (Prefs(ctx).telegram() == null) return
            val request = OneTimeWorkRequestBuilder<TelegramAlertWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                // Give the photo a moment to be saved before the first try
                .setInitialDelay(3, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
