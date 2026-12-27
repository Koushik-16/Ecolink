package com.example.ecolink.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Android starts this once the user has allowed EcoLink to read notifications. */
@AndroidEntryPoint
class NotificationMirror : NotificationListenerService() {
    @Inject lateinit var center: NotificationCenter
    @Inject lateinit var player: Player

    override fun onListenerConnected() {
        center.attach(this)
        player.attach()
    }

    override fun onListenerDisconnected() {
        center.detach()
        player.detach()
    }

    override fun onNotificationPosted(notification: StatusBarNotification) = center.posted(notification)

    override fun onNotificationRemoved(notification: StatusBarNotification) =
        center.removed(notification.key)
}
