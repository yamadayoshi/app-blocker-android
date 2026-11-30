package com.yamadayoshi.appblocker

import android.content.Intent
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity

/** Screen shown when the user opens a blocked app. */
class BlockActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PACKAGE = "pkg"
    }

    private lateinit var prefs: Prefs
    private var blockedPkg: String? = null

    private val actions by lazy { findViewById<View>(R.id.actions) }
    private val pinContainer by lazy { findViewById<View>(R.id.pinContainer) }
    private val pad by lazy { findViewById<PinPadView>(R.id.pad) }
    private val pattern by lazy { findViewById<PatternPadView>(R.id.pattern) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_block)
        prefs = Prefs(this)

        // Back goes to the home screen instead of back into the blocked app
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (pinContainer.visibility == View.VISIBLE) showPin(false) else goHome()
            }
        })

        findViewById<Button>(R.id.btnHome).setOnClickListener { goHome() }
        findViewById<Button>(R.id.btnUnlock).setOnClickListener { showPin(true) }
        findViewById<Button>(R.id.btnCancelPin).setOnClickListener { showPin(false) }
        val check: (String) -> Boolean = { secret ->
            prefs.attempt(secret).also {
                if (it) unlock() else IntruderCapture.onFailedAttempt(this, prefs)
            }
        }
        pad.onSubmit = check
        pattern.onSubmit = check
        pad.lockoutRemaining = prefs::lockoutRemainingMs
        pattern.lockoutRemaining = prefs::lockoutRemainingMs

        // Hidden shortcut: long-pressing the lock opens App Blocker (which asks for the secret)
        findViewById<View>(R.id.lockBadge).setOnLongClickListener {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            true
        }

        // Show the app icon in grayscale
        findViewById<ImageView>(R.id.appIcon).colorFilter =
            ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        bind(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        bind(intent)
    }

    private fun bind(intent: Intent) {
        blockedPkg = intent.getStringExtra(EXTRA_PACKAGE)
        val info = blockedPkg?.let { runCatching { packageManager.getApplicationInfo(it, 0) }.getOrNull() }
        val label = info?.let { packageManager.getApplicationLabel(it) } ?: getString(R.string.this_app)
        findViewById<ImageView>(R.id.appIcon).setImageDrawable(
            info?.let { packageManager.getApplicationIcon(it) }
                ?: getDrawable(R.drawable.ic_lock)
        )
        findViewById<TextView>(R.id.blockedTitle).text = getString(R.string.app_is_blocked, label)
        findViewById<Button>(R.id.btnUnlock).visibility = if (prefs.hasLock) View.VISIBLE else View.GONE
        showPin(false)
    }

    private fun showPin(show: Boolean) {
        pad.reset()
        pattern.reset()
        val usePattern = prefs.lockType == Prefs.LOCK_PATTERN
        pad.visibility = if (usePattern) View.GONE else View.VISIBLE
        pattern.visibility = if (usePattern) View.VISIBLE else View.GONE
        pinContainer.visibility = if (show) View.VISIBLE else View.GONE
        actions.visibility = if (show) View.GONE else View.VISIBLE
    }

    private fun unlock() {
        val pkg = blockedPkg ?: return
        // Allowed only until the user leaves the app (see AppWatchService)
        prefs.unlockedApp = pkg
        packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) }
        finish()
    }

    private fun goHome() {
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }
}
