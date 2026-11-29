package com.yamadayoshi.appblocker

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest

/** Stores the blocker's settings in SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("blocker", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** Take a front-camera photo and record the location after repeated wrong attempts. */
    var intruderDetection: Boolean
        get() = sp.getBoolean("intruder_detection", false)
        set(v) = sp.edit().putBoolean("intruder_detection", v).apply()

    /** Consecutive wrong unlock/recovery attempts so far. */
    val failedAttempts: Int get() = sp.getInt(KEY_FAILS, 0)

    /** Remove notifications from blocked apps (needs notification access). On by default. */
    var hideNotifications: Boolean
        get() = sp.getBoolean("hide_notifications", true)
        set(v) = sp.edit().putBoolean("hide_notifications", v).apply()

    fun registerListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.registerOnSharedPreferenceChangeListener(l)

    fun unregisterListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.unregisterOnSharedPreferenceChangeListener(l)

    /**
     * "Block all" mode: blocks every app with a launcher icon, including apps
     * installed later. Independent of [blockedApps], so turning it off returns
     * to the hand-picked list.
     */
    var blockAll: Boolean
        get() = sp.getBoolean("block_all", false)
        set(v) = sp.edit().putBoolean("block_all", v).apply()

    var blockedApps: Set<String>
        get() = sp.getStringSet("blocked", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("blocked", v).apply()

    /** Secret type: [LOCK_PIN] or [LOCK_PATTERN]. */
    val lockType: String get() = sp.getString("lock_type", LOCK_PIN)!!

    val hasLock: Boolean get() = sp.contains("pin_hash")

    /** Saves the secret (a PIN, or a pattern as its dot sequence, e.g. "03678"). */
    fun setSecret(type: String, value: String) = sp.edit()
        .putString("lock_type", type)
        .putString("pin_hash", hash(type, value))
        .apply()

    fun checkSecret(value: String): Boolean = sp.getString("pin_hash", null) == hash(lockType, value)

    /**
     * Rate-limited unlock attempt: after [FREE_ATTEMPTS] consecutive failures,
     * each new failure imposes an increasingly long wait (see [LOCKOUT_STEPS]).
     * The counter is persisted, so closing the app doesn't reset it.
     */
    fun attempt(value: String): Boolean {
        if (lockoutRemainingMs() > 0) return false
        val ok = checkSecret(value)
        if (ok) clearFailures() else registerFailure()
        return ok
    }

    val hasRecoveryCode: Boolean get() = sp.contains(KEY_RECOVERY_HASH)

    /** Stores [code] (salted hash only) as the recovery code, replacing any previous one. */
    fun saveRecoveryCode(code: String) {
        val salt = RecoveryCode.newSalt()
        sp.edit()
            .putString(KEY_RECOVERY_SALT, salt)
            .putString(KEY_RECOVERY_HASH, RecoveryCode.hash(code, salt))
            .commit()
    }

    /**
     * Rate-limited recovery (shares the unlock attempt counter). On success the
     * PIN/pattern and the used code are removed, so the app asks for a new
     * PIN/pattern; the block list and other settings are kept.
     */
    fun attemptRecovery(code: String): Boolean {
        if (lockoutRemainingMs() > 0) return false
        val salt = sp.getString(KEY_RECOVERY_SALT, null)
        val expected = sp.getString(KEY_RECOVERY_HASH, null)
        val ok = salt != null && expected != null && RecoveryCode.hash(code, salt) == expected
        if (!ok) {
            registerFailure()
            return false
        }
        clearFailures()
        sp.edit()
            .remove("pin_hash").remove("lock_type")
            .remove(KEY_RECOVERY_HASH).remove(KEY_RECOVERY_SALT)
            .commit()
        return true
    }

    private fun clearFailures() {
        sp.edit().remove(KEY_FAILS).remove(KEY_UNTIL).remove(KEY_DURATION).commit()
    }

    private fun registerFailure() {
        val fails = sp.getInt(KEY_FAILS, 0) + 1
        val edit = sp.edit().putInt(KEY_FAILS, fails)
        if (fails >= FREE_ATTEMPTS) {
            val step = (fails - FREE_ATTEMPTS).coerceAtMost(LOCKOUT_STEPS.lastIndex)
            val duration = LOCKOUT_STEPS[step]
            edit.putLong(KEY_UNTIL, System.currentTimeMillis() + duration)
                .putLong(KEY_DURATION, duration)
        }
        edit.commit()
    }

    /** Time (ms) until another attempt is allowed; 0 if allowed now. */
    fun lockoutRemainingMs(): Long {
        val until = sp.getLong(KEY_UNTIL, 0L)
        if (until == 0L) return 0L
        val duration = sp.getLong(KEY_DURATION, 0L)
        val now = System.currentTimeMillis()
        // If the device clock was set back to dodge the lockout, it doesn't shrink
        if (now < until - duration) return duration
        return (until - now).coerceAtLeast(0L)
    }

    /**
     * App unlocked with the PIN/pattern for the current visit only. Cleared by
     * BlockerService as soon as the user leaves that app or the screen turns
     * off, so the next visit asks again.
     */
    var unlockedApp: String?
        get() = sp.getString("unlocked_app", null)
        set(v) = sp.edit().putString("unlocked_app", v).apply()

    // PINs are hashed without a prefix to stay compatible with PINs saved earlier
    private fun hash(type: String, value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest((if (type == LOCK_PIN) value else "$type:$value").toByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val LOCK_PIN = "pin"
        const val LOCK_PATTERN = "pattern"

        /** Failures allowed before the first lockout. */
        const val FREE_ATTEMPTS = 5
        /** Lockouts from the 5th failure on: 30 s, 1 min, 5 min, 15 min, then 1 h. */
        private val LOCKOUT_STEPS = longArrayOf(30_000, 60_000, 5 * 60_000, 15 * 60_000, 60 * 60_000)
        private const val KEY_FAILS = "failed_attempts"
        private const val KEY_UNTIL = "lockout_until"
        private const val KEY_DURATION = "lockout_duration"
        private const val KEY_RECOVERY_HASH = "recovery_hash"
        private const val KEY_RECOVERY_SALT = "recovery_salt"
    }
}
