package com.yamadayoshi.appblocker

import android.app.Dialog
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.DateFormat
import java.util.Date
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.R as M
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch

data class AppEntry(val pkg: String, val label: String, val icon: Drawable)

/** Settings screen: pick apps, turn blocking on/off, set the PIN/pattern. */
class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private var apps: List<AppEntry> = emptyList()
    private var visibleApps: List<AppEntry> = emptyList()
    private val blocked = mutableSetOf<String>()
    private var unlocked = false
    private val adapter = AppAdapter()

    private val content by lazy { findViewById<View>(R.id.content) }
    private val lockScreen by lazy { findViewById<View>(R.id.lockScreen) }
    private val lockPad by lazy { findViewById<PinPadView>(R.id.lockPad) }
    private val lockPattern by lazy { findViewById<PatternPadView>(R.id.lockPattern) }
    private val lockTitle by lazy { findViewById<TextView>(R.id.lockTitle) }
    private val lockSubtitle by lazy { findViewById<TextView>(R.id.lockSubtitle) }
    private val setupTypeToggle by lazy { findViewById<MaterialButtonToggleGroup>(R.id.setupTypeToggle) }
    private val btnForgot by lazy { findViewById<View>(R.id.btnForgot) }

    /** Dialogs that must not stay on screen once the app locks again. */
    private val sensitiveDialogs = mutableListOf<Dialog>()

    /** Unlock check for the lock screen: rate-limited, then opens the settings. */
    private val unlockCheck: (String) -> Boolean = { secret ->
        prefs.attempt(secret).also {
            if (it) {
                unlocked = true
                showContent()
                suggestStrongerSecretIfShort(secret)
            } else {
                IntruderCapture.onFailedAttempt(this, prefs)
            }
        }
    }

    /** Asks for camera + location; intruder detection turns on if either is granted. */
    private val intruderPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val camera = result[Manifest.permission.CAMERA] == true
        val location = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        prefs.intruderDetection = camera || location
        Toast.makeText(
            this,
            if (prefs.intruderDetection) R.string.intruder_on_toast else R.string.intruder_perm_denied,
            Toast.LENGTH_LONG,
        ).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Don't show the app's content in the recent apps screen
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        else window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        prefs = Prefs(this)
        blocked += prefs.blockedApps

        btnForgot.setOnClickListener { showRecoverDialog() }

        setupTypeToggle.addOnButtonCheckedListener { _, id, checked ->
            if (checked) startSetup(if (id == R.id.setupTypePattern) Prefs.LOCK_PATTERN else Prefs.LOCK_PIN)
        }

        findViewById<Button>(R.id.btnPermissions).setOnClickListener { openMissingPermission() }

        val switch = findViewById<MaterialSwitch>(R.id.switchEnabled)
        switch.isChecked = prefs.enabled
        switch.setOnCheckedChangeListener { _, checked ->
            prefs.enabled = checked
            updateStatus()
        }

        findViewById<Button>(R.id.btnNotifAccess).setOnClickListener { openNotificationAccess() }

        findViewById<Button>(R.id.btnMenu).setOnClickListener { showMenu(it) }

        apps = loadLaunchableApps()
        visibleApps = apps
        val list = findViewById<ListView>(R.id.appList)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            val pkg = visibleApps[pos].pkg
            if (!blocked.add(pkg)) blocked.remove(pkg)
            saveBlocked()
        }

        findViewById<TextView>(R.id.search).doAfterTextChanged { filter(it?.toString().orEmpty()) }

        // "Block all" is a mode on top of the hand-picked list, which it never changes
        findViewById<Button>(R.id.btnBlockAll).setOnClickListener {
            prefs.blockAll = !prefs.blockAll
            Toast.makeText(
                this,
                if (prefs.blockAll) getString(R.string.all_blocked_toast)
                else getString(R.string.my_list_toast, blocked.size),
                Toast.LENGTH_SHORT,
            ).show()
            saveBlocked()
        }
    }

    override fun onResume() {
        super.onResume()
        // Starts blocking once its permissions are granted (e.g. back from Settings)
        BlockingWatch.check(this)
        when {
            // A PIN/pattern is required before anything else can be seen or changed
            !prefs.hasLock -> showSetup()
            !unlocked -> showLock()
            else -> showContent()
        }
    }

    override fun onStop() {
        super.onStop()
        // Lock again on leave, before the screen becomes visible again
        unlocked = false
        sensitiveDialogs.forEach { it.dismiss() }
        sensitiveDialogs.clear()
        if (prefs.hasLock) showLock()
    }

    private fun showLock() {
        val usePattern = prefs.lockType == Prefs.LOCK_PATTERN
        lockTitle.setText(if (usePattern) R.string.lock_title_pattern else R.string.lock_title_pin)
        lockSubtitle.setText(R.string.lock_subtitle)
        setupTypeToggle.visibility = View.GONE
        btnForgot.visibility = if (prefs.hasRecoveryCode) View.VISIBLE else View.GONE
        // Unlocking accepts secrets created before the 6-digit/6-dot minimum
        lockPad.minLength = PinPadView.ENTRY_MIN_LENGTH
        lockPattern.minPoints = PatternPadView.ENTRY_MIN_POINTS
        for (input in listOf<SecretInput>(lockPad, lockPattern)) {
            input.onSubmit = unlockCheck
            input.lockoutRemaining = prefs::lockoutRemainingMs
            input.reset()
        }
        showPadFor(prefs.lockType)
        lockScreen.visibility = View.VISIBLE
        content.visibility = View.INVISIBLE
    }

    /** First run: the user must create a PIN or pattern before seeing the settings. */
    private fun showSetup() {
        setupTypeToggle.visibility = View.VISIBLE
        btnForgot.visibility = View.GONE
        lockScreen.visibility = View.VISIBLE
        content.visibility = View.INVISIBLE
        startSetup(
            if (setupTypeToggle.checkedButtonId == R.id.setupTypePattern) Prefs.LOCK_PATTERN
            else Prefs.LOCK_PIN
        )
    }

    private fun startSetup(type: String) {
        if (prefs.hasLock) return
        showPadFor(type)
        val input: SecretInput = if (type == Prefs.LOCK_PATTERN) lockPattern else lockPad
        SecretSetup(
            this, prefs, type,
            onStep = { title, message, firstStep ->
                lockTitle.text = title
                lockSubtitle.text = if (firstStep) getString(R.string.setup_intro) + "\n" + message else message
            },
            onSaved = {
                unlocked = true
                Toast.makeText(this, if (type == Prefs.LOCK_PATTERN) R.string.pattern_saved else R.string.pin_saved, Toast.LENGTH_SHORT).show()
                showContent()
            },
        ).attach(input)
    }

    private fun showPadFor(type: String) {
        val usePattern = type == Prefs.LOCK_PATTERN
        lockPad.visibility = if (usePattern) View.GONE else View.VISIBLE
        lockPattern.visibility = if (usePattern) View.VISIBLE else View.GONE
    }

    private fun showContent() {
        lockScreen.visibility = View.GONE
        content.visibility = View.VISIBLE
        updateStatus()
        if (!prefs.hasRecoveryCode && sensitiveDialogs.isEmpty()) showRecoveryCode(RecoveryCode.generate())
    }

    /**
     * Shows a new recovery code once. It's only stored after the user confirms
     * they saved it; if the dialog is closed any other way (e.g. leaving the
     * app), nothing is stored and a new code is offered next time.
     */
    private fun showRecoveryCode(code: String) {
        val codeView = TextView(this).apply {
            text = code
            textSize = 26f
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.08f
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
            setPadding(0, 32, 0, 8)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recovery_title)
            .setMessage(R.string.recovery_msg)
            .setView(codeView)
            .setCancelable(false)
            .setPositiveButton(R.string.recovery_saved_button) { _, _ ->
                prefs.saveRecoveryCode(code)
                Toast.makeText(this, R.string.recovery_saved_toast, Toast.LENGTH_SHORT).show()
            }
            .setOnDismissListener { sensitiveDialogs.removeAll { d -> !d.isShowing } }
            .show()
        sensitiveDialogs += dialog
    }

    /** "Forgot your PIN or pattern?": checks the recovery code, then asks for a new secret. */
    private fun showRecoverDialog() {
        val field = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            typeface = Typeface.MONOSPACE
        }
        val layout = TextInputLayout(this).apply {
            hint = getString(R.string.recover_hint)
            setPadding(48, 16, 48, 0)
            addView(field)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recover_title)
            .setMessage(R.string.recover_msg)
            .setView(layout)
            .setPositiveButton(R.string.recover_button, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        sensitiveDialogs += dialog
        // Handle the click ourselves so a wrong code doesn't close the dialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val remaining = prefs.lockoutRemainingMs()
            when {
                remaining > 0 -> layout.error = getString(
                    R.string.lockout_message, "%d:%02d".format(remaining / 60_000, remaining / 1000 % 60)
                )
                prefs.attemptRecovery(field.text?.toString().orEmpty()) -> {
                    dialog.dismiss()
                    Toast.makeText(this, R.string.recover_ok, Toast.LENGTH_LONG).show()
                    showSetup()
                }
                else -> {
                    layout.error = getString(R.string.recover_wrong)
                    IntruderCapture.onFailedAttempt(this, prefs)
                }
            }
        }
    }

    private fun saveBlocked() {
        prefs.blockedApps = blocked
        adapter.notifyDataSetChanged()
        updateStatus()
    }

    private fun filter(query: String) {
        visibleApps = if (query.isBlank()) apps
        else apps.filter { it.label.contains(query.trim(), ignoreCase = true) }
        adapter.notifyDataSetChanged()
    }

    /** Turns off "Block all" and clears the hand-picked list, after confirming. */
    private fun confirmUnblockAll() {
        if (blocked.isEmpty() && !prefs.blockAll) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.confirm_unblock_title)
            .setMessage(getString(R.string.confirm_unblock_msg, blocked.size))
            .setPositiveButton(R.string.unblock_all) { _, _ ->
                prefs.blockAll = false
                blocked.clear()
                saveBlocked()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateStatus() {
        val serviceOn = isBlockingRunning()
        val count = blocked.size
        val blockAll = prefs.blockAll
        findViewById<MaterialButton>(R.id.btnBlockAll).apply {
            setText(if (blockAll) R.string.use_my_list else R.string.block_all)
            setIconResource(if (blockAll) R.drawable.ic_lock_open else R.drawable.ic_lock)
        }
        val (icon, colorAttr, title, subtitle) = when {
            !serviceOn -> Status(
                R.drawable.ic_warning, M.attr.colorError, getString(R.string.status_permission_title),
                getString(R.string.status_permission_desc)
            )
            !prefs.enabled -> Status(
                R.drawable.ic_shield, M.attr.colorOnSurfaceVariant, getString(R.string.status_paused_title),
                getString(R.string.status_paused_desc)
            )
            else -> Status(
                R.drawable.ic_shield_check, M.attr.colorPrimary, getString(R.string.status_active_title),
                when {
                    blockAll -> getString(R.string.status_all_blocked)
                    count == 0 -> getString(R.string.status_none_selected)
                    else -> resources.getQuantityString(R.plurals.apps_blocked, count, count)
                }
            )
        }
        findViewById<ImageView>(R.id.statusIcon).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(MaterialColors.getColor(this, colorAttr))
        }
        findViewById<TextView>(R.id.statusTitle).text = title
        findViewById<TextView>(R.id.statusSubtitle).text = subtitle
        findViewById<MaterialButton>(R.id.btnPermissions).apply {
            visibility = if (serviceOn) View.GONE else View.VISIBLE
            setText(if (!BlockingWatch.hasUsageAccess(this@MainActivity)) R.string.grant_usage_access else R.string.grant_overlay)
        }

        val notifAccess = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        val hideOn = prefs.hideNotifications
        findViewById<View>(R.id.btnNotifAccess).visibility =
            if (hideOn && !notifAccess) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.countLabel).text =
            if (blockAll) getString(R.string.count_block_all, count)
            else getString(R.string.count_blocked, count, apps.size)
    }

    private data class Status(val icon: Int, val colorAttr: Int, val title: String, val subtitle: String)

    /** Opens the system screen where notification access is granted to App Blocker. */
    private fun openNotificationAccess() {
        val component = ComponentName(this, NotificationGuardService::class.java).flattenToString()
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
        if (Build.VERSION.SDK_INT < 30 || runCatching { startActivity(detail) }.isFailure) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    private fun isBlockingRunning() = BlockingWatch.isBlockerEnabled(this)

    /** Opens the Settings screen for the first permission blocking still needs. */
    private fun openMissingPermission() {
        val appUri = Uri.parse("package:$packageName")
        val intent = if (!BlockingWatch.hasUsageAccess(this)) {
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, appUri)
        } else {
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, appUri)
        }
        // Some phones don't support opening the page for a single app
        runCatching { startActivity(intent) }.onFailure { startActivity(Intent(intent.action)) }
    }

    private fun loadLaunchableApps(): List<AppEntry> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != packageName }
            .map { AppEntry(it.packageName, pm.getApplicationLabel(it).toString(), pm.getApplicationIcon(it)) }
            .sortedBy { it.label.lowercase() }
    }

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            // Settings that don't need to take space on the main screen
            menu.add(R.string.hide_notifs_title)
                .setCheckable(true)
                .setChecked(prefs.hideNotifications)
                .setOnMenuItemClickListener {
                    prefs.hideNotifications = !prefs.hideNotifications
                    val hasAccess = NotificationManagerCompat.getEnabledListenerPackages(this@MainActivity)
                        .contains(packageName)
                    if (prefs.hideNotifications && !hasAccess) openNotificationAccess()
                    updateStatus()
                    true
                }
            menu.add(R.string.unblock_all)
                .setOnMenuItemClickListener { confirmUnblockAll(); true }
            menu.add(R.string.menu_change_lock)
                .setOnMenuItemClickListener { chooseLockType(); true }
            menu.add(R.string.menu_intruders)
                .setOnMenuItemClickListener { showIntruders(); true }
            menu.add(R.string.menu_telegram)
                .setOnMenuItemClickListener { showTelegram(); true }
            menu.add(R.string.menu_new_recovery)
                .setOnMenuItemClickListener { showRecoveryCode(RecoveryCode.generate()); true }
            menu.add(R.string.menu_disguise)
                .setOnMenuItemClickListener { showDisguiseDialog(); true }
            show()
        }
    }

    private fun chooseLockType() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.choose_lock_title)
            .setItems(arrayOf(getString(R.string.lock_type_pin), getString(R.string.lock_type_pattern))) { _, which ->
                showSetLockDialog(if (which == 0) Prefs.LOCK_PIN else Prefs.LOCK_PATTERN)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Secrets created before the 6-digit/6-dot rule still unlock; after a
     * successful unlock with one, offer to replace it with a stronger one.
     */
    private fun suggestStrongerSecretIfShort(secret: String) {
        val isPattern = prefs.lockType == Prefs.LOCK_PATTERN
        val min = if (isPattern) PatternPadView.MIN_POINTS else PinPadView.MIN_LENGTH
        if (secret.length >= min) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.weak_secret_title)
            .setMessage(getString(R.string.weak_secret_msg, min))
            .setPositiveButton(R.string.update) { _, _ ->
                showSetLockDialog(prefs.lockType)
            }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    /** Changes the PIN or pattern in two steps: enter and confirm. */
    private fun showSetLockDialog(type: String) {
        val isPattern = type == Prefs.LOCK_PATTERN
        val view = if (isPattern) PatternPadView(this) else PinPadView(this)
        view.setPadding(0, 48, 0, 0)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(" ")
            .setMessage(" ")
            .setView(view)
            .setNegativeButton(R.string.cancel, null)
            .show()
        SecretSetup(
            this, prefs, type,
            onStep = { title, message, _ ->
                dialog.setTitle(title)
                dialog.setMessage(message)
            },
            onSaved = {
                unlocked = true
                dialog.dismiss()
                updateStatus()
                Toast.makeText(this, if (isPattern) R.string.pattern_saved else R.string.pin_saved, Toast.LENGTH_SHORT).show()
            },
        ).attach(view as SecretInput)
    }

    private fun showDisguiseDialog() {
        val options = Disguise.entries
        val current = Disguise.current(this)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_disguise)
            .setSingleChoiceItems(options.map { it.optionLabel(this) }.toTypedArray(), options.indexOf(current)) { d, which ->
                d.dismiss()
                if (options[which] != current) applyDisguise(options[which])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyDisguise(target: Disguise) {
        Disguise.apply(this, target)
        Toast.makeText(this, getString(R.string.disguise_applied, target.launcherName(this)), Toast.LENGTH_LONG).show()
    }

    // ---- Telegram alerts ----------------------------------------------------

    /** Menu entry: connect a Telegram bot, or show its status. */
    private fun showTelegram() {
        if (prefs.telegram() == null) showTelegramSetup() else showTelegramStatus()
    }

    private fun showTelegramStatus() {
        var message = getString(R.string.tg_status_msg, prefs.telegramBot ?: "bot", Prefs.ATTEMPTS_PER_CYCLE)
        if (!prefs.intruderDetection) message += "\n\n" + getString(R.string.tg_needs_intruder)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_telegram)
            .setMessage(message)
            .setPositiveButton(R.string.tg_send_test) { _, _ ->
                val telegram = prefs.telegram() ?: return@setPositiveButton
                Thread {
                    val ok = telegram.sendMessage(getString(R.string.tg_test_message))
                    runOnUiThread {
                        Toast.makeText(this, if (ok) R.string.tg_test_sent else R.string.tg_network_error, Toast.LENGTH_LONG).show()
                    }
                }.start()
            }
            .setNeutralButton(R.string.tg_disconnect) { _, _ ->
                prefs.telegramToken = null
                prefs.telegramChatId = null
                prefs.telegramBot = null
            }
            .setNegativeButton(R.string.close, null)
            .show()
        sensitiveDialogs += dialog
    }

    private fun showTelegramSetup() {
        val field = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
        }
        val layout = TextInputLayout(this).apply {
            hint = getString(R.string.tg_token_hint)
            setPadding(48, 16, 48, 0)
            addView(field)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_telegram)
            .setMessage(R.string.tg_setup_msg)
            .setView(layout)
            .setPositiveButton(R.string.tg_connect, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        sensitiveDialogs += dialog
        val connect = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        // Handle the click ourselves so errors keep the dialog open
        connect.setOnClickListener {
            val token = field.text?.toString()?.trim().orEmpty()
            if (token.isEmpty()) return@setOnClickListener
            connect.isEnabled = false
            layout.error = null
            layout.helperText = getString(R.string.tg_connecting)
            Thread {
                val result = runCatching {
                    val bot = Telegram.botUsername(token) ?: return@runCatching getString(R.string.tg_invalid_token) to null
                    val chat = Telegram.findChatId(token) ?: return@runCatching getString(R.string.tg_no_chat, bot) to null
                    if (!Telegram(token, chat).sendMessage(getString(R.string.tg_test_message))) {
                        return@runCatching getString(R.string.tg_network_error) to null
                    }
                    null to Triple(token, chat, bot)
                }.getOrElse { getString(R.string.tg_network_error) to null }
                runOnUiThread {
                    connect.isEnabled = true
                    layout.helperText = null
                    val (error, ok) = result
                    if (ok == null) {
                        layout.error = error
                        return@runOnUiThread
                    }
                    // Records from before connecting aren't sent
                    IntruderLog.markAllAlerted(this)
                    prefs.telegramToken = ok.first
                    prefs.telegramChatId = ok.second
                    prefs.telegramBot = ok.third
                    dialog.dismiss()
                    Toast.makeText(this, R.string.tg_connected_toast, Toast.LENGTH_LONG).show()
                }
            }.start()
        }
    }

    // ---- Intruder detection -------------------------------------------------

    /** Menu entry: explains and turns on intruder detection, or shows the log. */
    private fun showIntruders() {
        if (!prefs.intruderDetection) {
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.menu_intruders)
                .setMessage(getString(R.string.intruder_intro_msg, Prefs.ATTEMPTS_PER_CYCLE))
                .setPositiveButton(R.string.turn_on) { _, _ ->
                    intruderPermissions.launch(
                        arrayOf(
                            Manifest.permission.CAMERA,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        )
                    )
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            sensitiveDialogs += dialog
            return
        }
        val records = IntruderLog.all(this)
        val list = ListView(this).apply {
            adapter = IntruderAdapter(records)
            setOnItemClickListener { _, _, pos, _ -> showIntruderRecord(records[pos]) }
        }
        val empty = TextView(this).apply {
            text = getString(R.string.intruder_log_empty, Prefs.ATTEMPTS_PER_CYCLE)
            setPadding(64, 32, 64, 0)
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.intruder_log_title, records.size))
            .setView(if (records.isEmpty()) empty else list)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.turn_off) { _, _ -> prefs.intruderDetection = false }
        if (records.isNotEmpty()) {
            builder.setNegativeButton(R.string.delete_all) { _, _ -> IntruderLog.deleteAll(this) }
        }
        sensitiveDialogs += builder.show()
    }

    private fun showIntruderRecord(record: IntruderRecord) {
        val file = IntruderLog.photoFile(this, record)
        val photo = file?.let { loadPhoto(it, 1080) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            if (photo != null) {
                addView(ImageView(context).apply {
                    adjustViewBounds = true
                    setImageBitmap(photo)
                })
            }
            // Copying out of the app only ever happens on an explicit tap
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_HORIZONTAL
                if (file != null) {
                    addView(textButton(R.string.save_to_gallery, R.drawable.ic_download) { saveToGallery(record, file) })
                }
                addView(textButton(R.string.share, R.drawable.ic_share) { shareRecord(record, file) })
            })
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(formatTime(record.time))
            .setMessage(describeLocation(record) + if (photo == null) "\n" + getString(R.string.intruder_no_photo) else "")
            .setView(content)
            .setNegativeButton(R.string.delete) { _, _ -> IntruderLog.delete(this, record) }
            .setNeutralButton(R.string.close, null)
        if (record.lat != null && record.lon != null) {
            builder.setPositiveButton(R.string.open_map) { _, _ ->
                val uri = Uri.parse("geo:${record.lat},${record.lon}?q=${record.lat},${record.lon}")
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            }
        }
        sensitiveDialogs += builder.show()
    }

    private fun textButton(text: Int, icon: Int, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(text)
            setIconResource(icon)
            setOnClickListener { onClick() }
        }

    /** Copies the photo to Pictures/App Blocker, where the gallery (and its cloud backup, if on) sees it. */
    private fun saveToGallery(record: IntruderRecord, file: File) {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "intruder_${record.time}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, record.time)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/App Blocker")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val ok = runCatching {
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }.isSuccess
        Toast.makeText(this, if (ok) R.string.saved_to_gallery else R.string.save_failed, Toast.LENGTH_LONG).show()
    }

    /** Opens the share sheet with the photo (if any), time and a map link. */
    private fun shareRecord(record: IntruderRecord, file: File?) {
        val mapLink = if (record.lat != null && record.lon != null)
            "https://maps.google.com/?q=${record.lat},${record.lon}" else describeLocation(record)
        val text = getString(R.string.share_text, formatTime(record.time), mapLink)
        val intent = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_TEXT, text)
            if (file != null) {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                type = "text/plain"
            }
        }
        startActivity(Intent.createChooser(intent, getString(R.string.share)))
    }

    private fun formatTime(time: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

    private fun describeLocation(r: IntruderRecord): String =
        when {
            r.lat != null && r.lon != null ->
                getString(R.string.intruder_location, r.lat, r.lon, (r.accuracyMeters ?: 0f).toInt())
            r.locationOff -> getString(R.string.intruder_location_was_off)
            else -> getString(R.string.intruder_no_location)
        }

    /** Decodes a photo scaled to about [maxSize] px, upright according to its EXIF data. */
    private fun loadPhoto(file: File, maxSize: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSize) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return@runCatching null
        val degrees = ExifInterface(file.path).rotationDegrees
        if (degrees == 0) bitmap
        else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
    }.getOrNull()

    private inner class IntruderAdapter(private val records: List<IntruderRecord>) : BaseAdapter() {
        override fun getCount() = records.size
        override fun getItem(position: Int) = records[position]
        override fun getItemId(position: Int) = records[position].time

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val r = records[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(56, 20, 56, 20)
                addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, LinearLayout.LayoutParams(144, 144))
                addView(TextView(context).apply { setPadding(36, 0, 0, 0) })
            }
            val thumb = IntruderLog.photoFile(this@MainActivity, r)?.let { loadPhoto(it, 200) }
            (row.getChildAt(0) as ImageView).apply {
                if (thumb != null) setImageBitmap(thumb) else setImageResource(R.drawable.ic_warning)
            }
            (row.getChildAt(1) as TextView).text = formatTime(r.time) + "\n" + describeLocation(r)
            return row
        }
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount() = visibleApps.size
        override fun getItem(position: Int) = visibleApps[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(R.layout.item_app, parent, false)
            val app = visibleApps[position]
            val inList = app.pkg in blocked
            val blockAll = prefs.blockAll
            view.findViewById<ImageView>(R.id.icon).setImageDrawable(app.icon)
            view.findViewById<TextView>(R.id.name).text = app.label
            view.findViewById<TextView>(R.id.status).apply {
                setText(
                    when {
                        inList -> R.string.app_status_blocked
                        blockAll -> R.string.app_status_blocked_all
                        else -> R.string.app_status_allowed
                    }
                )
                setTextColor(
                    MaterialColors.getColor(
                        this, if (inList || blockAll) M.attr.colorError else M.attr.colorOnSurfaceVariant
                    )
                )
            }
            // The switch always shows the hand-picked list, so it can be edited while
            // "Block all" is on and is kept as-is when it's turned off
            val isBlocked = inList
            view.findViewById<MaterialSwitch>(R.id.check).isChecked = isBlocked
            return view
        }
    }
}
