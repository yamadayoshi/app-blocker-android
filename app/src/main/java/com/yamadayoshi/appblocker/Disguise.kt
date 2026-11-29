package com.yamadayoshi.appblocker

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Icon and name the app shows in the launcher. Each option is an
 * <activity-alias> in the AndroidManifest; only one is enabled at a time.
 * [HIDDEN] (none enabled) is only reported, not offered: since the app asks for
 * camera/location permissions, Android would show a synthetic icon anyway.
 */
enum class Disguise(private val alias: String?, private val nameRes: Int?) {
    DEFAULT("LauncherDefault", R.string.app_name),
    CALCULATOR("LauncherCalculator", R.string.disguise_calculator),
    NOTES("LauncherNotes", R.string.disguise_notes),
    WEATHER("LauncherWeather", R.string.disguise_weather),
    HIDDEN(null, null);

    /** Name shown in the launcher, in the device's language. */
    fun launcherName(ctx: Context): String? = nameRes?.let(ctx::getString)

    /** Label for this option in the disguise list. */
    fun optionLabel(ctx: Context): String = when (this) {
        DEFAULT -> ctx.getString(R.string.disguise_default_option, launcherName(ctx))
        HIDDEN -> ""
        else -> launcherName(ctx)!!
    }

    companion object {
        fun current(ctx: Context): Disguise =
            entries.firstOrNull { it.alias != null && isEnabled(ctx, it) } ?: HIDDEN

        fun apply(ctx: Context, target: Disguise) {
            val pm = ctx.packageManager
            // Enable the new alias before disabling the others, so the app never
            // ends up without an icon by accident
            val aliases = entries.filter { it.alias != null }.sortedBy { it != target }
            aliases.forEach {
                pm.setComponentEnabledSetting(
                    component(ctx, it),
                    if (it == target) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }

        private fun isEnabled(ctx: Context, d: Disguise): Boolean =
            when (ctx.packageManager.getComponentEnabledSetting(component(ctx, d))) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> d == DEFAULT
                else -> false
            }

        private fun component(ctx: Context, d: Disguise) =
            ComponentName(ctx, "${MainActivity::class.java.`package`!!.name}.${d.alias}")
    }
}
