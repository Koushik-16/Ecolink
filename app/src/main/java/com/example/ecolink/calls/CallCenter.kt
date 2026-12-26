package com.example.ecolink.calls

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.CallsInfo
import com.example.ecolink.core.DeviceKind
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.history.ActivityKind
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

val NO_CALLS = CallsInfo(emptyList(), false, emptyList(), false)

/**
 * Phone calls of this device and of connected phones. With the phone app role,
 * [PhoneCallService] gives full control. Without it, Android only reports that
 * there is a call, and lets EcoLink answer, end and dial.
 */
@Singleton
class CallCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val book: PhoneBook,
    private val log: ActivityLog,
    private val alert: RemoteCallAlert,
) : Feature {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val telecom = context.getSystemService(TelecomManager::class.java)
    val hasPhone =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_CALLING)

    /** Set while Android has bound the phone app service. */
    @Volatile
    var service: PhoneCallService? = null

    private val _own = MutableStateFlow(NO_CALLS)
    val own = _own.asStateFlow()

    private val _others = MutableStateFlow(emptyMap<String, CallsInfo>())

    /** Calls on connected phones, by device id. */
    val others = _others.asStateFlow()

    private val _books = MutableStateFlow(emptyMap<String, PhoneBookInfo>())

    /** Contacts and recent calls of connected phones, by device id. */
    val books = _books.asStateFlow()

    private var isWatching = false

    val isPhoneApp: Boolean
        get() = hasPhone && context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER)

    val canCall: Boolean get() = hasPhone && PERMISSIONS.all(context::isGranted)

    override val abilities: Set<String>
        get() = when {
            isPhoneApp -> setOf("calls", "dialer")
            canCall -> setOf("calls")
            else -> emptySet()
        }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isPhoneApp) basicState(intent)
        }
    }

    override fun onStart(node: Node) = permissionsChanged()

    /** Call after the user allowed calls or changed the phone app. */
    fun permissionsChanged() {
        if (canCall && !isWatching) {
            isWatching = true
            context.registerReceiver(
                stateReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                Context.RECEIVER_EXPORTED,
            )
        }
        link.refreshAbilities()
        scope.launch { targets().forEach(::sendBook) }
    }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionUp -> scope.launch {
                if (event.deviceId !in targets()) return@launch
                sendBook(event.deviceId)
                if (own.value.calls.isNotEmpty()) link.send(event.deviceId, FeatureMessage.Calls(own.value))
            }
            is NodeEvent.SessionDown -> forget(event.deviceId)
            is NodeEvent.PeerRemoved -> forget(event.deviceId)
            is NodeEvent.Message -> when (val message = event.message) {
                is FeatureMessage.CallInput -> run(message.v1)
                is FeatureMessage.Calls -> {
                    _others.update { it + (event.deviceId to message.v1) }
                    alert.show(event.deviceId, message.v1)
                }
                is FeatureMessage.PhoneBook -> _books.update { it + (event.deviceId to message.v1) }
                else -> Unit
            }
            else -> Unit
        }
    }

    private fun forget(deviceId: String) {
        _others.update { it - deviceId }
        _books.update { it - deviceId }
        alert.show(deviceId, NO_CALLS)
    }

    /** Controls a call on another device. */
    fun send(deviceId: String, input: CallInput) = link.send(deviceId, FeatureMessage.CallInput(input))

    /** Controls a call on this device. */
    fun run(input: CallInput) {
        if (input.action == "dial") {
            dial(input.value)
            return
        }
        val full = service
        if (full != null) full.run(input) else basicInput(input.action)
    }

    /** SIM cards to choose from, when the user has not set one for all calls. */
    @SuppressLint("MissingPermission") // Checked by canCall.
    fun simChoices(): List<Pair<PhoneAccountHandle, String>> {
        if (!canCall || telecom.getDefaultOutgoingPhoneAccount("tel") != null) return emptyList()
        return telecom.callCapablePhoneAccounts
            .map { it to telecom.getPhoneAccount(it)?.label?.toString().orEmpty() }
            .takeIf { it.size > 1 }.orEmpty()
    }

    @SuppressLint("MissingPermission") // Checked by canCall.
    fun dial(number: String, sim: PhoneAccountHandle? = null) {
        if (!canCall || number.isBlank()) return
        val extras = Bundle()
        // Another device cannot ask which SIM card to use.
        val account = sim ?: simChoices().firstOrNull()?.first
        if (account != null) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
        try {
            telecom.placeCall(Uri.fromParts("tel", number, null), extras)
        } catch (e: RuntimeException) {
            Log.w(TAG, "The call could not be started", e)
        }
    }

    /** New state of this device's calls. */
    fun update(calls: CallsInfo) {
        val before = _own.value
        if (calls == before) return
        _own.value = calls
        scope.launch {
            targets().forEach { link.send(it, FeatureMessage.Calls(calls)) }
            if (calls.calls.isEmpty() && before.calls.isNotEmpty()) {
                val since = before.calls.map { it.connectedAtMs }.filter { it > 0 }.minOrNull()
                val seconds = since?.let { (System.currentTimeMillis() - it) / 1000 } ?: 0
                targets().forEach { log.add(ActivityKind.CALL, it, seconds = seconds) }
                // Android adds the call to its list a moment later.
                delay(2000)
                targets().forEach(::sendBook)
            }
        }
    }

    fun nameOf(number: String) = book.nameOf(number)

    fun ownBook() = book.read()

    /** PCs and tablets show and control calls; another phone has its own. */
    private fun targets(): List<String> =
        link.state.value.devices.filter { it.isConnected && it.peer.kind != DeviceKind.PHONE }
            .map { it.peer.deviceId }

    private fun sendBook(deviceId: String) {
        if (canCall) link.send(deviceId, FeatureMessage.PhoneBook(book.read()))
    }

    // ---- Without the phone app role ----

    private fun basicState(intent: Intent) {
        val number = @Suppress("DEPRECATION") intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        val previous = own.value.calls.firstOrNull()
        val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> "ringing"
            TelephonyManager.EXTRA_STATE_OFFHOOK -> "active"
            else -> return update(NO_CALLS)
        }
        val since = when {
            state != "active" -> 0
            previous?.state == "active" -> previous.connectedAtMs
            else -> System.currentTimeMillis()
        }
        scope.launch {
            val known = number ?: previous?.number.orEmpty()
            val call = CallInfo("call", known, book.nameOf(known), state, since, canHold = false, canMerge = false)
            update(CallsInfo(listOf(call), muted = false, routes = emptyList(), fullControl = false))
        }
    }

    @SuppressLint("MissingPermission") // Checked by canCall.
    private fun basicInput(action: String) {
        if (!canCall) return
        @Suppress("DEPRECATION") // The replacement needs the phone app role.
        when (action) {
            "answer" -> telecom.acceptRingingCall()
            "reject", "hang_up" -> telecom.endCall()
        }
    }

    companion object {
        private const val TAG = "CallCenter"

        val PERMISSIONS = listOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.CALL_PHONE,
        )
    }
}
