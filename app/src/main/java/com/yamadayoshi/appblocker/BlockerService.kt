package com.yamadayoshi.appblocker

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * Watches which app is in the foreground and, if it's on the block list,
 * opens BlockActivity on top of it.
 *
 * An app unlocked with the PIN/pattern stays open only for that visit: leaving
 * it (home, another app) or turning the screen off locks it again.
 */
class BlockerService : AccessibilityService() {

    private lateinit var prefs: Prefs
    private lateinit var policy: BlockPolicy
    private val handler = Handler(Looper.getMainLooper())

    /** Last app screen seen in the foreground, other than our own. */
    private var foregroundPkg: String? = null
    /** Whether that screen is an overlay drawn over the launcher (e.g. Google Discover). */
    private var foregroundIsOverlay = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                // Screen off ends the unlocked visit
                Intent.ACTION_SCREEN_OFF -> prefs.unlockedApp = null
                // Back on: if a blocked app is still in front, cover it again
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT ->
                    foregroundPkg?.let { if (shouldBlock(it)) block(it, foregroundIsOverlay) }
            }
        }
    }

    override fun onServiceConnected() {
        prefs = Prefs(this)
        policy = BlockPolicy(this, prefs)
        prefs.unlockedApp = null
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)
        // Reports "blocking is back on" if it had been turned off
        BlockingWatch.check(this)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg in IGNORED_PACKAGES) return
        val cls = event.className?.toString()
        // Only real screens count: Activities, plus a few known app surfaces drawn
        // over the launcher. Other floating windows, like Samsung Wallet's payment
        // handle, also fire this event and would otherwise show the block screen
        // (or end an unlocked visit) without any app being opened.
        val overlay = "$pkg/$cls" in OVERLAY_SCREENS
        if (!overlay && !isActivity(pkg, cls)) return

        foregroundPkg = pkg
        foregroundIsOverlay = overlay
        // Switching to any other app ends the unlocked visit
        if (prefs.unlockedApp != null && prefs.unlockedApp != pkg) prefs.unlockedApp = null

        if (shouldBlock(pkg)) block(pkg, overlay)
    }

    private fun shouldBlock(pkg: String): Boolean {
        if (policy.isBlocked(pkg)) return true
        // The system installer ("Uninstall" screen) is blocked whenever any app is
        // blocked, so App Blocker itself can't be removed.
        return pkg in INSTALLER_PACKAGES && pkg != prefs.unlockedApp && policy.isAnythingBlocked()
    }

    private fun block(pkg: String, overlay: Boolean) {
        if (overlay) {
            // Overlays live inside the launcher: covering them with the block screen
            // doesn't work, because going home brings the launcher back on the same
            // page and the overlay shows again (a loop). Instead press Home, which
            // makes the launcher leave the overlay for its main page. Pressing it
            // while the overlay is still sliding in is ignored, so wait for the
            // animation and press once more to be safe (Home on the main page is a no-op).
            handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 400)
            handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_HOME) }, 1000)
            Toast.makeText(this, getString(R.string.overlay_blocked, appLabel(pkg)), Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(this, BlockActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(BlockActivity.EXTRA_PACKAGE, pkg)
        )
    }

    private fun appLabel(pkg: String): CharSequence =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)) }
            .getOrDefault(pkg)

    override fun onInterrupt() {}

    private val activityCache = HashMap<String, Boolean>()

    private fun isActivity(pkg: String, cls: String?): Boolean {
        if (cls == null) return false
        return activityCache.getOrPut("$pkg/$cls") {
            runCatching { packageManager.getActivityInfo(ComponentName(pkg, cls), 0) }.isSuccess
        }
    }

    companion object {
        /** Packages that show the install/uninstall screens. */
        val INSTALLER_PACKAGES = setOf(
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
        )

        /**
         * App content shown as a window over the launcher instead of an Activity,
         * as "package/window class". Closed (not covered) when that app is blocked.
         * - Google Discover: the feed left of the Samsung home screen, drawn by the
         *   Google app. It shows the signed-in Google account and leads into it.
         */
        private val OVERLAY_SCREENS = setOf(
            "com.google.android.googlequicksearchbox/android.widget.FrameLayout",
        )

        /**
         * System screens that pop up over an app (share sheet, app chooser,
         * system dialogs) without the user really leaving it.
         */
        private val IGNORED_PACKAGES = setOf("android", "com.android.systemui")
    }
}
