package com.yamadayoshi.appblocker

import android.app.AppOpsManager
import android.app.Notification
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Removes notifications from blocked apps as soon as they're posted, so their
 * previews (e.g. an SMS verification code) can't be read from the notification
 * shade or lock screen. The content stays in the app itself, which needs the
 * PIN/pattern to open.
 *
 * Nothing is stored or sent anywhere: notifications are only checked by package
 * and dismissed.
 */
class NotificationGuardService : NotificationListenerService() {

    private lateinit var prefs: Prefs
    private lateinit var policy: BlockPolicy

    // Re-check what's on screen when the block list or settings change
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in WATCHED_KEYS) sweep()
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        policy = BlockPolicy(this, prefs)
    }

    // Usage access or "display over other apps" revoked from Settings is noticed right away
    private val permissionWatcher = AppOpsManager.OnOpChangedListener { _, pkg ->
        if (pkg == packageName) Handler(Looper.getMainLooper()).post { BlockingWatch.check(this) }
    }

    override fun onListenerConnected() {
        prefs.registerListener(prefsListener)
        val ops = getSystemService(AppOpsManager::class.java)
        ops.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, packageName, permissionWatcher)
        ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, permissionWatcher)
        sweep()
        // Android reconnects this listener by itself after App Blocker is
        // force-stopped (which stops blocking), so blocking is restarted from here
        BlockingWatch.check(this)
    }

    override fun onListenerDisconnected() {
        prefs.unregisterListener(prefsListener)
        getSystemService(AppOpsManager::class.java).stopWatchingMode(permissionWatcher)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (shouldHide(sbn)) cancel(sbn)
    }

    /** Removes every currently shown notification that should be hidden. */
    private fun sweep() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        active.filter(::shouldHide).forEach(::cancel)
    }

    private fun shouldHide(sbn: StatusBarNotification): Boolean {
        if (!prefs.hideNotifications) return false
        val n = sbn.notification
        // Never touch calls and alarms (must stay answerable/dismissable), nor
        // ongoing notifications (media, navigation, foreground services), which
        // the system doesn't let us remove anyway.
        if (sbn.isOngoing) return false
        if (n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_ALARM) return false
        return policy.isBlocked(sbn.packageName)
    }

    private fun cancel(sbn: StatusBarNotification) {
        runCatching { cancelNotification(sbn.key) }
    }

    companion object {
        private val WATCHED_KEYS = setOf("blocked", "block_all", "enabled", "hide_notifications", "unlocked_app")
    }
}
