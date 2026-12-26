package com.example.ecolink.sms

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.Telephony.Sms
import android.telephony.SmsManager
import android.util.Log
import com.example.ecolink.R
import com.example.ecolink.calls.PhoneBook
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.SmsResult
import com.example.ecolink.core.SmsSend
import com.example.ecolink.core.SmsThreads
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/** Shows this phone's text messages on the PC and sends the ones written there. */
@Singleton
class SmsCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val store: SmsStore,
    private val book: PhoneBook,
) : Feature {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1)
    private var isWatching = false

    /** Parts of messages on their way that Android has not reported yet, by message. */
    private val waiting = mutableMapOf<String, Waiting>()

    private class Waiting(val deviceId: String, val sendId: String, var parts: Int, var failed: Boolean = false)

    /** False in the edition for Google Play, whose rules do not allow the permissions. */
    val isOffered: Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING) &&
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty().toList().containsAll(PERMISSIONS)

    val isAllowed: Boolean get() = isOffered && PERMISSIONS.all(context::isGranted)

    override val abilities: Set<String> get() = if (isAllowed) setOf("sms") else emptySet()

    private val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            changes.tryEmit(Unit)
        }
    }

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getStringExtra(MESSAGE) ?: return
            val sent = resultCode == Activity.RESULT_OK
            scope.launch { partSent(id, sent) }
        }
    }

    init {
        @OptIn(FlowPreview::class)
        // One new message changes the store several times.
        scope.launch { changes.debounce(500).collect { sendThreads(link.connectedPcs()) } }
    }

    override fun onStart(node: Node) = permissionsChanged()

    /** Call after the user answered the permission question. */
    fun permissionsChanged() {
        link.refreshAbilities()
        if (!isAllowed) return
        if (!isWatching) {
            isWatching = true
            context.contentResolver.registerContentObserver(Sms.CONTENT_URI, true, observer)
            context.registerReceiver(sentReceiver, IntentFilter(ACTION_SENT), Context.RECEIVER_NOT_EXPORTED)
        }
        changes.tryEmit(Unit)
    }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionUp ->
                if (link.isPc(event.deviceId)) scope.launch { sendThreads(listOf(event.deviceId)) }
            is NodeEvent.Message -> {
                // Text messages are only for the PC.
                if (!link.isPc(event.deviceId)) return
                when (val message = event.message) {
                    is FeatureMessage.SmsRequest -> scope.launch {
                        if (!isAllowed) return@launch
                        link.send(event.deviceId, FeatureMessage.SmsPage(store.page(message.v1)))
                    }
                    is FeatureMessage.SmsSend -> scope.launch { send(event.deviceId, message.v1) }
                    else -> Unit
                }
            }
            else -> Unit
        }
    }

    private fun sendThreads(devices: List<String>) {
        if (devices.isEmpty() || !isAllowed) return
        val threads = try {
            store.threads(book::nameOf)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not read the messages", e)
            return
        }
        devices.forEach { link.send(it, FeatureMessage.SmsThreads(SmsThreads(threads))) }
    }

    private fun send(deviceId: String, message: SmsSend) {
        val number = message.number.filter { it.isDigit() || it in "+*#" }
        if (!isAllowed || number.isEmpty() || message.text.isEmpty()) {
            return answer(deviceId, message.sendId, sent = false)
        }
        val id = UUID.randomUUID().toString()
        try {
            val manager = context.getSystemService(SmsManager::class.java)
            val parts = manager.divideMessage(message.text)
            val reports = parts.indices.map { part ->
                val intent = Intent(ACTION_SENT).setPackage(context.packageName)
                    .setIdentifier("$id/$part").putExtra(MESSAGE, id)
                PendingIntent.getBroadcast(
                    context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                )
            }
            waiting[id] = Waiting(deviceId, message.sendId, parts.size)
            // Android also stores the message, so the SMS app shows it.
            manager.sendMultipartTextMessage(number, null, parts, ArrayList(reports), null)
        } catch (e: RuntimeException) {
            Log.w(TAG, "The message could not be sent", e)
            waiting.remove(id)
            answer(deviceId, message.sendId, sent = false)
        }
    }

    private fun partSent(id: String, sent: Boolean) {
        val message = waiting[id] ?: return
        message.parts--
        if (!sent) message.failed = true
        if (message.parts > 0) return
        waiting.remove(id)
        answer(message.deviceId, message.sendId, sent = !message.failed)
        changes.tryEmit(Unit)
    }

    private fun answer(deviceId: String, sendId: String, sent: Boolean) {
        val error = if (sent) "" else context.getString(R.string.sms_failed)
        link.send(deviceId, FeatureMessage.SmsResult(SmsResult(sendId, sent, error)))
    }

    companion object {
        private const val TAG = "SmsCenter"
        private const val ACTION_SENT = "com.example.ecolink.SMS_SENT"
        private const val MESSAGE = "message"

        val PERMISSIONS = listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
    }
}
