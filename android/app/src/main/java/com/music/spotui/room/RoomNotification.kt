/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Join-request notification pattern adapted from Metrolist
 * (https://github.com/MetrolistGroup/Metrolist/blob/37b42e293d/app/src/main/kotlin/com/metrolist/music/listentogether/ListenTogetherNotifications.kt),
 * Copyright (C) 2026 Metrolist Project, GNU General Public License version 3
 * (licenses/metrolist/LICENSE.txt).
 */

package com.music.spotui.room

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.music.spotui.MainActivity
import com.music.spotui.R

/**
 * Posts and cancels manual join-request notifications for the host on a dedicated channel.
 * Auto-approved open-door guests never trigger a notification.
 */
object RoomNotification {
    const val CHANNEL_ID = "spotishit_room_join"
    const val ACTION_ACCEPT = "com.music.spotui.room.ACTION_ACCEPT"
    const val ACTION_DECLINE = "com.music.spotui.room.ACTION_DECLINE"
    const val EXTRA_USER_ID = "user_id"
    const val EXTRA_OPEN_ROOM = "com.music.spotui.OPEN_ROOM"

    private const val NOTIFICATION_BASE_ID = 0x524D00

    /** The requests that are shown now. */
    private val shown = HashSet<String>()

    private fun notificationId(userId: String): Int =
        NOTIFICATION_BASE_ID + (userId.hashCode() and 0x7FFF)

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            RoomWords.title(),
            NotificationManager.IMPORTANCE_HIGH,
        )
        nm.createNotificationChannel(channel)
    }

    /** Posts a join-request notification with Accept and Decline actions. */
    fun showJoinRequest(context: Context, request: RoomJoinRequest) {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(app)
        val id = notificationId(request.userId)
        val shortName = RoomWords.shortName(request.username)
        val title = RoomWords.wants(shortName, request.removedBefore)

        val openIntent = Intent(app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_ROOM, true)
        }
        val openPending = PendingIntent.getActivity(
            app,
            id,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val acceptIntent = Intent(app, RoomNotificationReceiver::class.java).apply {
            action = ACTION_ACCEPT
            putExtra(EXTRA_USER_ID, request.userId)
        }
        val acceptPending = PendingIntent.getBroadcast(
            app,
            id * 2,
            acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val declineIntent = Intent(app, RoomNotificationReceiver::class.java).apply {
            action = ACTION_DECLINE
            putExtra(EXTRA_USER_ID, request.userId)
        }
        val declinePending = PendingIntent.getBroadcast(
            app,
            id * 2 + 1,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_jam)
            .setContentTitle(RoomWords.title())
            .setContentText(title)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, RoomWords.accept(), acceptPending)
            .addAction(0, RoomWords.decline(), declinePending)
            .build()

        shown.add(request.userId)
        runCatching { NotificationManagerCompat.from(app).notify(id, notification) }
    }

    /** Cancels the notification for one join request once it is answered or expires. */
    fun cancelJoinRequest(context: Context, userId: String) {
        shown.remove(userId)
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(notificationId(userId)) }
    }

    /** Cancels the notifications of everybody who is not [waiting] any more. */
    fun keepOnly(context: Context, waiting: Collection<String>) {
        for (id in shown.filterNot { it in waiting }) cancelJoinRequest(context, id)
    }
}

/** Handles Accept and Decline action taps from join-request notifications. */
class RoomNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val userId = intent.getStringExtra(RoomNotification.EXTRA_USER_ID).orEmpty()
        if (userId.isEmpty()) return
        RoomNotification.cancelJoinRequest(context, userId)
        val session = RoomSession.peek() ?: return
        when (intent.action) {
            RoomNotification.ACTION_ACCEPT -> session.approveJoin(userId)
            RoomNotification.ACTION_DECLINE -> session.rejectJoin(userId)
        }
    }
}
