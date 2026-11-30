package com.yamadayoshi.appblocker

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import java.text.DateFormat
import java.util.Date

/**
 * Keeps blocking running and reports changes on Telegram:
 * - if [AppWatchService] isn't running (e.g. App Blocker was force-stopped) but
 *   the permissions are there, it starts it again;
 * - if blocking can't run (a permission was revoked, or Android refused the
 *   restart), it reports "blocking was turned off", then "back on" once fixed.
 *
 * Called whenever any part of the app starts (app startup, boot, updates, the
 * notification listener that Android reconnects by itself after a force-stop)
 * and when the permissions change.
 */
object BlockingWatch {

    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun canDrawOverlays(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    /** Both permissions blocking needs. */
    fun hasPermissions(ctx: Context) = hasUsageAccess(ctx) && canDrawOverlays(ctx)

    fun isBlockerEnabled(ctx: Context) = hasPermissions(ctx) && AppWatchService.running

    private val handler = Handler(Looper.getMainLooper())
    private var recheckPending = false

    /**
     * [final] is set on the delayed re-check: Android may refuse to restart the
     * service from one entry point (e.g. app startup right after a force-stop)
     * and allow it from another a moment later (the notification listener
     * reconnecting), so a refused restart is only reported if it still isn't
     * running [RECHECK_MS] later.
     */
    @Synchronized
    fun check(ctx: Context, final: Boolean = false) {
        val prefs = Prefs(ctx)
        // Nothing to run or warn about before the app is set up
        if (!prefs.hasLock) return
        val permissions = hasPermissions(ctx)
        val wasKilled = !AppWatchService.running && prefs.watchRunning
        val restarted = permissions && !AppWatchService.running && AppWatchService.start(ctx)
        val on = permissions && (AppWatchService.running || restarted)
        if (permissions && !on && !final) {
            if (!recheckPending) {
                recheckPending = true
                val app = ctx.applicationContext
                handler.postDelayed({
                    recheckPending = false
                    check(app, final = true)
                }, RECHECK_MS)
            }
            return
        }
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
            // Stopped without going through onDestroy (force-stop) and restarted:
            // worth knowing someone tried, unless it's just a reboot or an update
            restarted && wasKilled && !isRebootOrUpdate(ctx) ->
                TelegramOutbox.add(ctx, ctx.getString(R.string.tg_blocking_restarted, time))
        }
    }

    private const val RECHECK_MS = 10_000L

    /** The service also stops without onDestroy on reboot and on app updates. */
    private fun isRebootOrUpdate(ctx: Context): Boolean {
        val recentBoot = SystemClock.elapsedRealtime() < 5 * 60_000
        val lastUpdate = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        val recentUpdate = System.currentTimeMillis() - lastUpdate < 2 * 60_000
        return recentBoot || recentUpdate
    }
}
