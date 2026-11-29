package com.yamadayoshi.appblocker

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Use Material You colors (based on the wallpaper) when available
        DynamicColors.applyToActivitiesIfAvailable(this)
        // Any start of the app (e.g. opened after a force-stop) checks blocking is still on
        BlockingWatch.check(this)
    }
}
