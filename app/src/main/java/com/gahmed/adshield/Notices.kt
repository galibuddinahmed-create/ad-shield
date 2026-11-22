package com.gahmed.adshield

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.text.format.DateFormat
import java.util.Date

class StatusText(val title: String, val detail: String)

fun Context.statusText(state: State, resumesAt: Long): StatusText {
    val time = if (resumesAt > 0) DateFormat.getTimeFormat(this).format(Date(resumesAt)) else "soon"
    return when (state) {
        State.OFF -> StatusText("Blocking is off", "Tap Turn on to block ads in all apps.")
        State.STARTING -> StatusText("Starting", "This takes a second or two.")
        State.BLOCKING -> StatusText("Blocking ads", "Working in all apps, on Wi-Fi and mobile data.")
        State.PRIVATE_DNS -> StatusText("Not blocking: Private DNS is on", "Set Private DNS to Off in your phone's settings.")
        State.OTHER_VPN -> StatusText("Paused: your VPN is on", "Blocking comes back by itself after you disconnect it.")
        State.WAITING -> StatusText("Waiting for your VPN", "Blocking comes back by $time unless your VPN connects.")
        State.PAUSED -> StatusText("Paused", "Blocking comes back at $time.")
        State.NEEDS_PERMISSION -> StatusText("Permission needed", "Open Ad Shield and tap Allow.")
    }
}

class Notices(private val context: Context) {
    private val manager = context.systemService<NotificationManager>()
    private var shown: String? = null

    init {
        val channel = NotificationChannel(CHANNEL, "Blocking status", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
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
        val key = "$state/$resumesAt"
        if (key == shown) return
        manager.notify(ID, build(state, resumesAt))
        shown = key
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
        private const val CHANNEL = "status"
    }
}
