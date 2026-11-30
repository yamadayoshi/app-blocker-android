package com.yamadayoshi.appblocker

import android.content.Context
import android.content.Intent

/**
 * Single source of truth for "is this app blocked right now?", shared by
 * AppWatchService (opening apps) and NotificationGuardService (notifications).
 */
class BlockPolicy(private val context: Context, private val prefs: Prefs) {

    private val launchableCache = HashMap<String, Boolean>()

    /**
     * Whether [pkg] is blocked: on the hand-picked list, or any app with a
     * launcher icon while "Block all" is on. An app unlocked for the current
     * visit isn't blocked.
     */
    fun isBlocked(pkg: String): Boolean {
        if (!prefs.enabled) return false
        if (pkg == context.packageName) return false
        if (pkg == prefs.unlockedApp) return false
        return pkg in prefs.blockedApps || (prefs.blockAll && isLaunchableApp(pkg))
    }

    /** Whether anything is being blocked at all. */
    fun isAnythingBlocked(): Boolean =
        prefs.enabled && (prefs.blockAll || prefs.blockedApps.isNotEmpty())

    /** Apps with a launcher icon, except the home screen itself ("Block all" targets). */
    private fun isLaunchableApp(pkg: String): Boolean = launchableCache.getOrPut(pkg) {
        val pm = context.packageManager
        val home = pm.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
        )?.activityInfo?.packageName
        pkg != home && pm.getLaunchIntentForPackage(pkg) != null
    }
}
