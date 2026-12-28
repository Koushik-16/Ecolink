package com.example.ecolink.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.example.ecolink.NotificationRule
import com.example.ecolink.Settings
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.NotificationButton
import com.example.ecolink.core.NotificationInfo
import com.example.ecolink.core.NotificationInput
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.backgroundScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Shows this device's notifications on the PC and runs what the user chooses there. */
@Singleton
class NotificationCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val settings: Settings,
    private val images: SmallImages,
) : Feature {
    // One thread keeps "posted" and "removed" in order and off the main thread.
    private val scope = backgroundScope(Dispatchers.IO.limitedParallelism(1), "NotificationCenter")

    @Volatile
    private var listener: NotificationListenerService? = null

    /** What was last sent, so that progress updates do not flood the PC. */
    private val sent = mutableMapOf<String, NotificationInfo>()

    override val abilities: Set<String>
        get() = if (isAllowed) setOf("notifications", "player") else emptySet()

    val isAllowed: Boolean
        get() = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.Message -> {
                val input = (event.message as? FeatureMessage.NotificationInput)?.v1 ?: return
                scope.launch { react(input) }
            }
            else -> Unit
        }
    }

    override fun onConnected(deviceId: String) {
        if (link.isPc(deviceId)) scope.launch { sendAll(deviceId) }
    }

    fun attach(service: NotificationListenerService) {
        listener = service
        link.refreshAbilities()
        scope.launch { link.connectedPcs().forEach(::sendAll) }
    }

    fun detach() {
        listener = null
        link.refreshAbilities()
    }

    fun posted(notification: StatusBarNotification) {
        scope.launch {
            val previous = sent[notification.key]
            val info = describe(notification, previous) ?: return@launch
            // The same content again, for example a refreshed time.
            if (previous?.copy(alerting = info.alerting, postedAtMs = info.postedAtMs) == info) return@launch
            sent[notification.key] = info
            link.connectedPcs().forEach { link.send(it, FeatureMessage.NotificationPosted(info)) }
        }
    }

    fun removed(key: String) {
        scope.launch {
            if (sent.remove(key) == null) return@launch
            link.connectedPcs().forEach { link.send(it, FeatureMessage.NotificationRemoved(key)) }
        }
    }

    private fun active(): List<StatusBarNotification> = try {
        listener?.activeNotifications.orEmpty().filterNotNull()
    } catch (_: SecurityException) {
        emptyList() // The user has just withdrawn the permission.
    }

    /** Who calls, as the phone app writes it. Empty without access to notifications. */
    fun callerTitle(): String = active().firstOrNull {
        it.packageName != context.packageName && it.notification.category == Notification.CATEGORY_CALL
    }?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()

    private fun sendAll(deviceId: String) {
        for (notification in active()) {
            val info = describe(notification, null)?.copy(alerting = false) ?: continue
            sent[notification.key] = info
            link.send(deviceId, FeatureMessage.NotificationPosted(info))
        }
    }

    private fun describe(posted: StatusBarNotification, previous: NotificationInfo?): NotificationInfo? {
        val notification = posted.notification
        val ongoing = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        if (posted.packageName == context.packageName ||
            notification.flags and (ongoing or Notification.FLAG_GROUP_SUMMARY) != 0 ||
            notification.category == Notification.CATEGORY_TRANSPORT // Shown by [Player].
        ) return null
        val appName = appName(posted)
        val rule = settings.values.value.notificationRules[posted.packageName] ?: NotificationRule.Show
        settings.update { it.copy(notifyingApps = it.notifyingApps + (posted.packageName to appName)) }
        if (rule == NotificationRule.Block) return null

        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val hidden = rule == NotificationRule.HideContent
        val icon = if (hidden) null else notification.getLargeIcon()?.let { images.png(it) }
        val ranking = NotificationListenerService.Ranking()
        val known = listener?.currentRanking?.getRanking(posted.key, ranking) == true
        val quiet = known && ranking.importance < NotificationManagerCompat.IMPORTANCE_DEFAULT ||
            previous != null && notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        return NotificationInfo(
            key = posted.key,
            appId = posted.packageName,
            appName = appName,
            title = title.take(MAX_TITLE),
            text = if (hidden) "" else text.take(MAX_TEXT),
            postedAtMs = posted.postTime,
            iconPng = icon ?: images.appIcon(posted.packageName),
            buttons = if (hidden) emptyList() else notification.actions.orEmpty().map { action ->
                NotificationButton(action.title?.toString().orEmpty(), action.freeTextInput != null)
            },
            alerting = !quiet,
        )
    }

    private val Notification.Action.freeTextInput: RemoteInput?
        get() = remoteInputs?.find { it.allowFreeFormInput }

    private fun appName(posted: StatusBarNotification): String = try {
        val packages = context.packageManager
        packages.getApplicationLabel(packages.getApplicationInfo(posted.packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        posted.packageName
    }

    private fun react(input: NotificationInput) {
        val button = input.button?.toInt()
        if (button == null) {
            listener?.cancelNotification(input.key)
            return
        }
        val action = active().find { it.key == input.key }?.notification?.actions?.getOrNull(button) ?: return
        val fillIn = Intent()
        val field = action.freeTextInput
        if (field != null) {
            val results = Bundle().apply { putCharSequence(field.resultKey, input.text) }
            RemoteInput.addResultsToIntent(arrayOf(field), fillIn, results)
        }
        try {
            action.actionIntent.send(context, 0, fillIn)
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "The notification's action is no longer valid", e)
        }
    }

    private companion object {
        const val TAG = "NotificationCenter"
        const val MAX_TITLE = 300
        const val MAX_TEXT = 4000
    }
}
