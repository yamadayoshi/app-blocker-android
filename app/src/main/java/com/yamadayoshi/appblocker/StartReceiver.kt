package com.yamadayoshi.appblocker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts blocking after the phone boots and after App Blocker is updated. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        BlockingWatch.check(context)
    }
}
