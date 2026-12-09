package com.gahmed.adshield

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Carries on after a restart of the phone or an update of the app. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!context.app.store.enabled) return
        val action = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> ShieldService.ACTION_BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED, ShieldService.ACTION_WAKE -> ShieldService.ACTION_CHECK
            else -> return
        }
        ShieldService.send(context, action)
    }
}
