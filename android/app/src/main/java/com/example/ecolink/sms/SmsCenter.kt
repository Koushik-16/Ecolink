package com.example.ecolink.sms

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.provider.Telephony.MmsSms
import android.provider.Telephony.Sms
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import com.example.ecolink.R
import com.example.ecolink.calls.PhoneBook
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.SimInfo
import com.example.ecolink.core.SmsPage
import com.example.ecolink.core.SmsRequest
import com.example.ecolink.core.SmsResult
import com.example.ecolink.core.SmsSend
import com.example.ecolink.core.SmsThread
import com.example.ecolink.core.SmsThreads
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.backgroundScope
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Shares this phone's text messages with paired devices, and shows the ones of connected phones. */
@Singleton
class SmsCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val store: SmsStore,
    private val book: PhoneBook,
    private val alert: SmsAlert,
) : Feature {
    private val scope = backgroundScope(Dispatchers.IO.limitedParallelism(1), "SmsCenter")
    private val changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 1)
    private var isWatching = false

    /** Parts of messages on their way that Android has not reported yet, by message. */
    private val waiting = mutableMapOf<String, Waiting>()

    private class Waiting(val deviceId: String, val sendId: String, var parts: Int, var failed: Boolean = false)

    /** Whether this device itself can send text messages. */
    val canText: Boolean
        get() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING)

    /** False in the edition for Google Play, whose rules do not allow the permissions. */
    val isOffered: Boolean =
        canText &&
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
        scope.launch { changes.debounce(500).collect { sendThreads(link.connectedDevices()) } }
    }

    override fun onStart(node: Node) = permissionsChanged()

    override fun onCheck() {
        if (isAllowed && !isWatching) permissionsChanged()
    }

    /** Call after the user answered the permission question. */
    fun permissionsChanged() {
        link.refreshAbilities()
        if (!isAllowed) return
        if (!isWatching) {
            isWatching = true
            context.contentResolver.registerContentObserver(Sms.CONTENT_URI, true, observer)
            context.contentResolver.registerContentObserver(MmsSms.CONTENT_URI, true, observer)
            context.registerReceiver(sentReceiver, IntentFilter(ACTION_SENT), Context.RECEIVER_NOT_EXPORTED)
        }
        changes.tryEmit(Unit)
    }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionDown -> forget(event.deviceId)
            is NodeEvent.PeerRemoved -> forget(event.deviceId)
            is NodeEvent.Message -> when (val message = event.message) {
                is FeatureMessage.SmsRequest -> scope.launch {
                    if (!isAllowed) return@launch
                    link.send(event.deviceId, FeatureMessage.SmsPage(store.page(message.v1)))
                }
                is FeatureMessage.SmsSend -> scope.launch { send(event.deviceId, message.v1) }
                is FeatureMessage.SmsThreads -> received(event.deviceId, message.v1)
                is FeatureMessage.SmsPage -> _pages.tryEmit(event.deviceId to message.v1)
                is FeatureMessage.SmsResult -> _results.tryEmit(message.v1)
                else -> Unit
            }
            else -> Unit
        }
    }

    override fun onConnected(deviceId: String) {
        scope.launch { sendThreads(listOf(deviceId)) }
    }

    override fun onGone(deviceId: String, gone: Set<String>) {
        if ("sms" in gone) forget(deviceId)
    }

    // ---- Messages of connected phones ----

    private val _others = MutableStateFlow(emptyMap<String, List<SmsThread>>())

    /** Conversations of connected phones, by device id. */
    val others = _others.asStateFlow()

    private val _pages = MutableSharedFlow<Pair<String, SmsPage>>(extraBufferCapacity = 16)

    /** Answers to [load], with the device they come from. */
    val pages = _pages.asSharedFlow()

    private val _results = MutableSharedFlow<SmsResult>(extraBufferCapacity = 16)

    /** What became of messages from [sendThrough]. */
    val results = _results.asSharedFlow()

    private val _sims = MutableStateFlow(emptyMap<String, List<SimInfo>>())

    /** SIM cards of connected phones that have several, by device id. */
    val sims = _sims.asStateFlow()

    private fun received(deviceId: String, list: SmsThreads) {
        // Lists on the screen need different ids, whatever another device sends.
        val threads = list.threads.distinctBy { it.id }
        _sims.update { it + (deviceId to list.sims) }
        val before = others.value[deviceId]
        _others.update { it + (deviceId to threads) }
        // The first list only shows what was there before.
        if (before != null) newMessage(before, threads)?.let { thread ->
            val name = link.state.value.devices.find { it.peer.deviceId == deviceId }?.label.orEmpty()
            alert.show(deviceId, name, thread)
        }
    }

    private fun forget(deviceId: String) {
        _others.update { it - deviceId }
        _sims.update { it - deviceId }
    }

    /** Asks for older messages of a conversation, or for the latest. */
    fun load(deviceId: String, threadId: String, beforeMs: Long) = link.send(
        deviceId, FeatureMessage.SmsRequest(SmsRequest(threadId, beforeMs, PAGE, markRead = beforeMs == 0L)),
    )

    /** Lets a connected phone send a message. Returns the id that comes back with the result, or null. */
    fun sendThrough(deviceId: String, number: String, text: String, simId: String): String? {
        val id = UUID.randomUUID().toString()
        return id.takeIf { link.send(deviceId, FeatureMessage.SmsSend(SmsSend(id, number, text, simId))) }
    }

    // ---- Messages of this phone ----

    private fun sendThreads(devices: List<String>) {
        if (devices.isEmpty() || !isAllowed) return
        val threads = try {
            store.threads(book::nameOf)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not read the messages", e)
            return
        }
        devices.forEach { link.send(it, FeatureMessage.SmsThreads(SmsThreads(threads, ownSims()))) }
    }

    /** The SIM cards of this phone, if there are several and Android tells. */
    @SuppressLint("MissingPermission")
    private fun ownSims(): List<SimInfo> {
        if (!context.isGranted(Manifest.permission.READ_PHONE_STATE)) return emptyList()
        val active = context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty()
        return if (active.size < 2) emptyList()
        else active.map { SimInfo("${it.subscriptionId}", it.displayName?.toString().orEmpty()) }
    }

    private fun send(deviceId: String, message: SmsSend) {
        val number = message.number.filter { it.isDigit() || it in "+*#" }
        if (!isAllowed || number.isEmpty() || message.text.isEmpty()) {
            return answer(deviceId, message.sendId, sent = false)
        }
        val id = UUID.randomUUID().toString()
        try {
            val usual = context.getSystemService(SmsManager::class.java)
            val sim = ownSims().find { it.id == message.simId }?.id?.toInt()
            val manager = if (sim == null) usual else usual.createForSubscriptionId(sim)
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
        private val PAGE = 50u

        val PERMISSIONS = listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)
    }
}
