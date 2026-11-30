package com.yamadayoshi.appblocker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Watches which app is in the foreground and, if it's blocked, opens
 * BlockActivity on top of it.
 *
 * Uses usage access (UsageStatsManager) instead of an accessibility service:
 * banking apps such as Nubank refuse to run while a non-store app has
 * accessibility enabled. Usage access has no "app opened" callback, so the
 * service polls every [POLL_MS], only while the screen is on.
 *
 * An app unlocked with the PIN/pattern stays open only for that visit: leaving
 * it (home, another app) or turning the screen off locks it again.
 */
class AppWatchService : Service() {

    private lateinit var prefs: Prefs
    private lateinit var policy: BlockPolicy
    private lateinit var usage: UsageStatsManager
    private val handler = Handler(Looper.getMainLooper())

    /** Last app seen in the foreground, other than our own. */
    private var foregroundPkg: String? = null
    /** Only usage events after this time are new. */
    private var since = 0L
    private var polling = false

    private val poll = object : Runnable {
        override fun run() {
            checkForeground()
            if (polling) handler.postDelayed(this, POLL_MS)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                // Screen off ends the unlocked visit, and there's nothing to watch
                Intent.ACTION_SCREEN_OFF -> {
                    prefs.unlockedApp = null
                    stopPolling()
                }
                // Back on: if a blocked app is still in front, cover it again
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    foregroundPkg?.let { if (shouldBlock(it)) showBlockScreen(it) }
                    startPolling()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        prefs = Prefs(this)
        policy = BlockPolicy(this, prefs)
        usage = getSystemService(UsageStatsManager::class.java)
        prefs.unlockedApp = null
        prefs.watchRunning = true
        startInForeground()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)

        // Look a little back so the app already on screen is checked right away
        since = System.currentTimeMillis() - 10_000
        if (getSystemService(PowerManager::class.java).isInteractive) startPolling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        prefs.watchRunning = false
        stopPolling()
        runCatching { unregisterReceiver(screenReceiver) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startPolling() {
        if (polling) return
        polling = true
        handler.post(poll)
    }

    private fun stopPolling() {
        polling = false
        handler.removeCallbacks(poll)
    }

    /** Reads the usage events since the last check and reacts to the latest app brought to the front. */
    private fun checkForeground() {
        val now = System.currentTimeMillis()
        val events = runCatching { usage.queryEvents(maxOf(since, now - 60_000), now) }.getOrNull() ?: return
        val event = UsageEvents.Event()
        var latestPkg: String? = null
        var latestTime = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == RESUMED && event.timeStamp >= since && event.timeStamp >= latestTime) {
                latestPkg = event.packageName
                latestTime = event.timeStamp
            }
        }
        latestPkg?.let {
            since = latestTime + 1
            onAppResumed(it)
        }
    }

    private fun onAppResumed(pkg: String) {
        if (pkg == packageName || pkg in IGNORED_PACKAGES) return
        foregroundPkg = pkg
        // Switching to any other app ends the unlocked visit
        if (prefs.unlockedApp != null && prefs.unlockedApp != pkg) prefs.unlockedApp = null
        if (shouldBlock(pkg)) showBlockScreen(pkg)
    }

    private fun shouldBlock(pkg: String): Boolean {
        if (policy.isBlocked(pkg)) return true
        // The system installer ("Uninstall" screen) is blocked whenever any app is
        // blocked, so App Blocker itself can't be removed.
        return pkg in INSTALLER_PACKAGES && pkg != prefs.unlockedApp && policy.isAnythingBlocked()
    }

    private fun showBlockScreen(pkg: String) {
        // Allowed from the background thanks to "display over other apps"
        startActivity(
            Intent(this, BlockActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(BlockActivity.EXTRA_PACKAGE, pkg)
        )
    }

    /**
     * Android requires a notification for a service that keeps running. App
     * Blocker doesn't ask for the notification permission, so on Android 13+
     * it only shows in the Task Manager, not in the notification shade.
     */
    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.watch_channel), NotificationManager.IMPORTANCE_MIN)
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_lock)
            .setContentTitle(getString(R.string.watch_notification))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
    }

    companion object {
        /** How often the foreground app is checked while the screen is on. */
        const val POLL_MS = 300L
        private const val CHANNEL = "watch"
        private const val NOTIFICATION_ID = 1

        @Suppress("DEPRECATION") // ACTIVITY_RESUMED (API 29) has the same value
        private val RESUMED = UsageEvents.Event.MOVE_TO_FOREGROUND

        /** Whether the service is running in this process. */
        @Volatile
        var running = false
            private set

        /** Starts the service; returns false if Android refused (e.g. background start limits). */
        fun start(ctx: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(ctx, Intent(ctx, AppWatchService::class.java))
        }.isSuccess

        /** Packages that show the install/uninstall screens. */
        val INSTALLER_PACKAGES = setOf(
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
        )

        /**
         * System screens that pop up over an app (share sheet, app chooser,
         * system dialogs) without the user really leaving it.
         */
        private val IGNORED_PACKAGES = setOf("android", "com.android.systemui")
    }
}
