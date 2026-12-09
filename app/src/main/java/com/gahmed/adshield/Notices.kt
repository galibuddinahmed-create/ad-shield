package com.gahmed.adshield

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.provider.Settings
import android.text.format.DateFormat
import java.util.Date

class StatusText(val title: String, val detail: String)

fun Context.statusText(state: State, resumesAt: Long): StatusText {
    val time = if (resumesAt > 0) DateFormat.getTimeFormat(this).format(Date(resumesAt)) else "soon"
    val mode = app.store.mode
    val loc = app.store.vpnLocation
    val vpnError = app.vpnError
    return when (state) {
        State.OFF -> StatusText("Blocking is off", "Tap Turn on to start ${mode.title.lowercase()}.")
        State.STARTING -> when (mode) {
            Mode.ADBLOCK -> StatusText("Starting", "This takes a second or two.")
            Mode.ADBLOCK_VPN -> StatusText("Connecting to $loc…", "Starting RiseupVPN with ad blocking.")
            Mode.VPN_ONLY -> StatusText("Connecting to $loc…", "Starting RiseupVPN (ad blocking off).")
        }
        State.BLOCKING -> when (mode) {
            Mode.ADBLOCK -> StatusText("Blocking ads", "Working in all apps, on Wi-Fi and mobile data.")
            Mode.ADBLOCK_VPN -> StatusText("Blocking ads + VPN ($loc)", "Traffic routed via RiseupVPN ($loc). Ads are blocked.")
            Mode.VPN_ONLY -> StatusText("VPN on ($loc)", "Traffic routed via RiseupVPN ($loc). Ad blocking is off.")
        }
        State.PRIVATE_DNS -> StatusText("Not blocking: Private DNS is on", "Set Private DNS to Off in your phone's settings.")
        State.OTHER_VPN -> StatusText("Paused: your VPN is on", "Blocking comes back by itself after you disconnect it.")
        State.WAITING -> if (vpnError != null) {
            StatusText("Retrying VPN", "Last error: $vpnError")
        } else {
            StatusText("Waiting for your VPN", "Blocking comes back by $time unless your VPN connects.")
        }
        State.PAUSED -> StatusText("Paused", "Blocking comes back at $time.")
        State.NEEDS_PERMISSION -> StatusText("Permission needed", "Open Ad Shield and tap Allow.")
    }
}

/**
 * The permanent notification. The owner can hide it, but only with Android's own switch: a channel the
 * app hides is put straight back for a foreground service. While it's hidden, a normal notification
 * says when blocking has stopped working.
 */
class Notices(private val context: Context) {
    private val manager = context.systemService<NotificationManager>()
    private var shown: String? = null
    private var alerted: State? = null

    init {
        val channel = NotificationChannel(CHANNEL, "Blocking status", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
        manager.createNotificationChannel(
            NotificationChannel(PROBLEMS, "Blocking stopped working", NotificationManager.IMPORTANCE_DEFAULT)
        )
        manager.cancel(PROBLEM_ID) // left from before a restart, and possibly out of date
    }

    fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun build(state: State, resumesAt: Long): Notification {
        shown = null // startForeground is about to replace whatever is showing
        val text = context.statusText(state, resumesAt)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(text.title)
            .setContentText(text.detail)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        when (state) {
            State.BLOCKING -> builder.addAction(action("Pause 5 min", ShieldService.ACTION_PAUSE, 1))
            State.PAUSED, State.WAITING -> builder.addAction(action("Resume now", ShieldService.ACTION_RESUME, 2))
            else -> {}
        }
        return builder.build()
    }

    fun update(state: State, resumesAt: Long) {
        val hidden = hidden(context)
        alert(if (hidden) state else null)
        // Hidden is part of the key, so switching it back on shows it again at once.
        val key = "$state/$resumesAt/$hidden"
        if (key == shown) return
        manager.notify(ID, build(state, resumesAt))
        shown = key
    }

    fun clearAlert() = alert(null)

    /** Posts once for each problem, so a swiped-away alert stays away. */
    private fun alert(state: State?) {
        val problem = state?.takeIf { it == State.PRIVATE_DNS || it == State.NEEDS_PERMISSION }
        if (problem == alerted) return
        alerted = problem
        if (problem == null) {
            manager.cancel(PROBLEM_ID)
            return
        }
        val text = context.statusText(problem, 0)
        val notification = Notification.Builder(context, PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(text.title)
            .setContentText(text.detail)
            .setStyle(Notification.BigTextStyle().bigText(text.detail))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        manager.notify(PROBLEM_ID, notification)
    }

    private fun action(label: String, action: String, request: Int): Notification.Action {
        val pending = PendingIntent.getForegroundService(
            context, request, Intent(context, ShieldService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_stat_shield), label, pending).build()
    }

    companion object {
        const val ID = 1
        private const val PROBLEM_ID = 2

        // Keep both IDs: Android stores the owner's on/off choice against them.
        private const val CHANNEL = "status"
        private const val PROBLEMS = "problems"

        fun hidden(context: Context): Boolean {
            val manager = context.systemService<NotificationManager>()
            return !manager.areNotificationsEnabled() || channelOff(manager, CHANNEL)
        }

        fun canAlert(context: Context): Boolean {
            val manager = context.systemService<NotificationManager>()
            return manager.areNotificationsEnabled() && !channelOff(manager, PROBLEMS)
        }

        private fun channelOff(manager: NotificationManager, id: String) =
            manager.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE

        /** Android's switch for the permanent notification, or for all of the app's if those are off. */
        fun openSwitch(context: Context): Boolean {
            val manager = context.systemService<NotificationManager>()
            val everything = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            if (!manager.areNotificationsEnabled()) return context.tryStart(everything)
            val justThisOne = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
            return context.tryStart(justThisOne) || context.tryStart(everything)
        }
    }
}
