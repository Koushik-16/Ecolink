package com.example.ecolink.calls

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.edit
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.CallRoute
import com.example.ecolink.core.CallsInfo
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.Node
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.core.SimInfo
import com.example.ecolink.history.ActivityKind
import com.example.ecolink.history.ActivityLog
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkState
import com.example.ecolink.link.backgroundScope
import com.example.ecolink.notifications.NotificationCenter
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

val NO_CALLS = CallsInfo(emptyList(), false, emptyList(), false, "")

/** Somebody talks or is being called, so it does not only ring. */
val CallsInfo.isTalking: Boolean get() = calls.any { it.state != "ringing" }

fun callInput(action: String, callId: String = "", value: String = "", deviceId: String = "") =
    CallInput(action, callId, value, deviceId)

/** What Android reports about a call without the phone app role. Null means that the number is not known. */
fun basicCall(isRinging: Boolean, number: String?, before: CallInfo?, now: Long): CallInfo {
    val since = when {
        isRinging -> 0
        before?.state == "active" -> before.connectedAtMs
        else -> now
    }
    // Android reports each change twice, with and without the number, and in no certain order.
    val known = number?.ifEmpty { null } ?: before?.number.orEmpty()
    val name = if (known == before?.number) before.name else ""
    return CallInfo("call", known, name, if (isRinging) "ringing" else "active", since, false, false, emptyList())
}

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
    private val notifications: NotificationCenter,
    private val alert: RemoteCallAlert,
    private val permissionAlert: CallPermissionAlert,
) : Feature {
    private val scope = backgroundScope(Dispatchers.IO.limitedParallelism(1), "CallCenter")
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
    private val bookChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val bookObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            bookChanges.tryEmit(Unit)
        }
    }

    /** Whether contacts and recent calls are both watched. */
    private var isBookWatched = false

    /** What the connected devices have. */
    private var sentBook: PhoneBookInfo? = null

    /** What was dialled last and when. Without the phone app role, Android does not tell the number. */
    @Volatile
    private var dialled = "" to 0L

    /** The device where the call was answered; see `CallsInfo.taken_by` in the protocol. */
    @Volatile
    private var taker = ""

    private val ownId: String get() = link.current?.deviceId().orEmpty()

    /** How many windows show calls now. The floating card is not needed then. */
    val openScreens = MutableStateFlow(0)

    /** The device that is connecting as a headset to take over the call, and since when. */
    @Volatile
    private var movingTo = "" to 0L

    val isPhoneApp: Boolean
        get() = hasPhone && context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER)

    val canCall: Boolean get() = hasPhone && PERMISSIONS.all(context::isGranted)

    override val abilities: Set<String>
        get() = when {
            isPhoneApp -> setOf("calls", "dialer")
            canCall -> setOf("calls")
            // Lets other devices ask for the permission instead of hiding calls.
            hasPhone -> setOf(CALLS_OFF)
            else -> emptySet()
        }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isPhoneApp) basicState(intent)
        }
    }

    init {
        @OptIn(FlowPreview::class)
        // Synchronising an account changes many contacts one after the other.
        scope.launch {
            bookChanges.debounce(2000).collect {
                bookChanged()
            }
        }
    }

    override fun onStart(node: Node) = permissionsChanged()

    /** What the user allowed when it was last looked at. */
    @Volatile
    private var allowed = emptyList<Boolean>()

    private fun readAllowed() =
        listOf(canCall, isPhoneApp, canCheckNames) + PhoneBook.RECENT_CALLS.map(context::isGranted)

    override fun onCheck() {
        if (hasPhone && readAllowed() != allowed) permissionsChanged()
    }

    private val _ownBook = MutableStateFlow<PhoneBookInfo?>(null)

    /** Contacts and calls of this phone, after [loadOwnBook]. */
    val ownBook = _ownBook.asStateFlow()

    fun loadOwnBook() {
        if (hasPhone) scope.launch { _ownBook.value = readBook() }
    }

    private fun bookChanged() {
        val book = readBook()
        _ownBook.value = book
        if (canCall && book != sentBook) targets().forEach { sendBook(it, book) }
    }

    /** Names of callers can be looked up. */
    val canCheckNames: Boolean get() = context.isGranted(Manifest.permission.READ_CONTACTS)

    /** Call after the user allowed calls or changed the phone app. */
    fun permissionsChanged() {
        allowed = readAllowed()
        if (canCall && !isWatching) {
            isWatching = true
            context.registerReceiver(
                stateReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                Context.RECEIVER_EXPORTED,
            )
        }
        link.refreshAbilities()
        scope.launch {
            if (!isBookWatched) isBookWatched = book.watch(bookObserver)
            // Also updates the lists that are open here.
            if (_ownBook.value != null) _ownBook.value = readBook()
            targets().forEach { sendBook(it) }
        }
    }

    override fun onEvent(event: NodeEvent) {
        when (event) {
            is NodeEvent.SessionDown -> forget(event.deviceId)
            is NodeEvent.PeerRemoved -> forget(event.deviceId)
            is NodeEvent.Message -> when (val message = event.message) {
                is FeatureMessage.CallInput ->
                    when (message.v1.action) {
                        ASK -> askForPermission(event.deviceId)
                        "take" -> moveTo(event.deviceId)
                        else -> run(message.v1, from = event.deviceId)
                    }
                is FeatureMessage.Calls -> {
                    // The names need the contacts, which would hold up everything else here.
                    scope.launch { showOther(event.deviceId, message.v1) }
                }
                is FeatureMessage.PhoneBook -> _books.update { it + (event.deviceId to message.v1) }
                else -> Unit
            }
            else -> Unit
        }
    }

    override fun onConnected(deviceId: String) {
        scope.launch {
            if (deviceId !in targets()) return@launch
            sendBook(deviceId)
            // Also that there is none: it may have ended while the device was away.
            if (hasPhone) link.send(deviceId, FeatureMessage.Calls(own.value))
        }
    }

    override fun onGone(deviceId: String, gone: Set<String>) {
        if ("calls" in gone) forget(deviceId)
    }

    private fun forget(deviceId: String) {
        _books.update { it - deviceId }
        scope.launch {
            _others.update { it - deviceId }
            alert.show(deviceId, "", NO_CALLS)
        }
    }

    private fun showOther(deviceId: String, calls: CallsInfo) {
        val named = calls.copy(calls = calls.calls.map { call ->
            if (call.name.isNotEmpty() || call.number.isEmpty()) call else call.copy(name = nameAnywhere(call.number))
        })
        _others.update { it + (deviceId to named) }
        alert.show(deviceId, nameOfDevice(deviceId), named)
    }

    /** From the contacts here, or from those of any connected phone. */
    private fun nameAnywhere(number: String): String = book.nameOf(number).ifEmpty {
        val key = numberKey(number)
        books.value.values.asSequence().flatMap { it.contacts }
            .find { contact -> contact.numbers.any { numberKey(it) == key } }?.name.orEmpty()
    }

    private fun nameOfDevice(id: String) = link.state.value.devices.find { it.peer.deviceId == id }?.label.orEmpty()

    /** Connected devices that can take over a call as a headset: id to name. */
    val takers = link.shown.map { state ->
        state.devices.filter { CALL_AUDIO in it.features }.associate { it.peer.deviceId to it.label }
    }

    /** What the paired devices are called, by id. */
    val names = link.shown.map { state -> state.devices.associate { it.peer.deviceId to it.label } }

    /** Connected phones that make calls for a device that cannot do it itself: id to name. */
    val phones = link.shown.map(::phonesIn)

    private fun phonesIn(state: LinkState) =
        state.devices.filter { it.isConnected && "calls" in it.features }.associate { it.peer.deviceId to it.label }

    /** The phone to use when nobody has chosen: one with a call, or the last one used. */
    fun phoneForCalls(): String? {
        val ids = phonesIn(link.state.value).keys
        return ids.find { others.value[it]?.calls.orEmpty().isNotEmpty() } ?: ids.find { it == lastPhone } ?: ids.firstOrNull()
    }

    private val preferences = context.getSharedPreferences("calls", Context.MODE_PRIVATE)

    /** The phone the user has chosen last. */
    var lastPhone: String?
        get() = preferences.getString(LAST_PHONE, null)
        set(id) = preferences.edit { putString(LAST_PHONE, id) }

    /** Asks the user of another device to allow calls. */
    fun askToAllow(deviceId: String) = send(deviceId, callInput(ASK))

    private fun askForPermission(deviceId: String) {
        if (!hasPhone || canCall) return
        val name = link.state.value.devices.find { it.peer.deviceId == deviceId }?.label ?: return
        permissionAlert.show(name)
    }

    /** Controls a call on another device. */
    fun send(deviceId: String, input: CallInput) = link.send(deviceId, FeatureMessage.CallInput(input))

    /** Controls a call on this device. [from] is the device that wants it. */
    fun run(input: CallInput, from: String = ownId) {
        if (input.action == "dial") {
            dial(input.value, input.callId)
            return
        }
        if (input.action == "transfer") return moveTo(input.value)
        if (input.action == "voicemail") return callVoicemail()
        if (input.action in EDITS) {
            scope.launch {
                book.edit(input.action, input.value)
                bookChanged()
            }
            return
        }
        val full = service
        if (full != null) full.run(input) else basicInput(input.action)
        if (input.action == "answer") answered(input.deviceId.ifEmpty { from })
    }

    /** The one who answers wants to talk there. */
    private fun answered(deviceId: String) {
        taker = deviceId
        if (deviceId != ownId) moveTo(deviceId)
    }

    private fun setTaker(deviceId: String) {
        taker = deviceId
        update(own.value)
    }

    /**
     * Moves the sound of the call to another device. Android keeps it away from
     * apps, so the device has to be connected as a Bluetooth headset, which a PC can do.
     */
    private fun moveTo(deviceId: String) {
        if (deviceId == ownId) {
            setTaker(deviceId)
            if (!route("earpiece")) route("speaker") // A tablet has no earpiece.
            return
        }
        val device = link.state.value.devices.find { it.peer.deviceId == deviceId } ?: return
        val route = routeTo(device.peer.name, own.value.routes)
        if (route != null) {
            setTaker(deviceId)
            service?.run(callInput("route", value = route.id))
            return
        }
        setTaker(deviceId)
        if (CALL_AUDIO !in device.features) {
            // Android gives no app the sound of a call. The one who has answered can at least talk from there.
            speakerWhenActive = true
            useSpeaker(own.value)
            return
        }
        movingTo = device.peer.name to SystemClock.elapsedRealtime()
        send(deviceId, callInput("take_over"))
    }

    @Volatile
    private var speakerWhenActive = false

    /** Only the phone app can do this. */
    private fun useSpeaker(calls: CallsInfo) {
        if (!speakerWhenActive || calls.calls.none { it.state == "active" }) return
        // A headset is what its user wants.
        if (calls.routes.any { it.active && it.kind != "earpiece" } || route("speaker", calls)) speakerWhenActive = false
    }

    private fun route(kind: String, calls: CallsInfo = own.value): Boolean {
        val route = calls.routes.find { it.kind == kind } ?: return false
        service?.run(callInput("route", value = route.id))
        return true
    }

    /** SIM cards to choose from, when the user has not set one for all calls. */
    @SuppressLint("MissingPermission") // Checked by canCall.
    private fun simChoices(): List<Pair<PhoneAccountHandle, String>> {
        if (!canCall || telecom.getDefaultOutgoingPhoneAccount("tel") != null) return emptyList()
        return telecom.callCapablePhoneAccounts
            .map { it to labelOf(it) }
            .takeIf { it.size > 1 }.orEmpty()
    }

    @SuppressLint("MissingPermission") // Checked by canCall.
    private fun dial(number: String, simId: String) {
        if (!canCall || number.isBlank()) return
        val extras = Bundle()
        // Nobody may be at the phone to answer a question, so the first SIM card is the fallback.
        val sims = simChoices()
        val account = (sims.getOrNull(simId.toIntOrNull() ?: 0) ?: sims.firstOrNull())?.first
        if (account != null) extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, account)
        dialled = number to SystemClock.elapsedRealtime()
        try {
            // Codes such as *#06#. Android runs them only for the phone app.
            if (number.endsWith("#") && isPhoneApp && telecom.handleMmi(number)) return
            telecom.placeCall(Uri.fromParts("tel", number, null), extras)
        } catch (e: RuntimeException) {
            Log.w(TAG, "The call could not be started", e)
        }
    }

    @SuppressLint("MissingPermission") // Checked by canCall.
    private fun callVoicemail() {
        if (!canCall) return
        try {
            telecom.placeCall(Uri.fromParts("voicemail", "", null), Bundle())
        } catch (e: RuntimeException) {
            Log.w(TAG, "There is no voicemail", e)
        }
    }

    /** New state of this device's calls. */
    fun update(new: CallsInfo) {
        if (new.calls.isEmpty()) {
            taker = ""
            speakerWhenActive = false
        } else if (taker.isEmpty() && new.isTalking) {
            taker = ownId // Answered or dialled on the phone itself.
        }
        val calls = new.copy(takenBy = taker)
        val before = _own.value
        if (calls == before) return
        _own.value = calls
        useSpeaker(calls)
        val (name, at) = movingTo
        if (name.isNotEmpty() && SystemClock.elapsedRealtime() - at < MOVE_MS) {
            routeTo(name, calls.routes)?.let {
                movingTo = "" to 0
                service?.run(callInput("route", value = it.id))
            }
        }
        scope.launch {
            targets().forEach { link.send(it, FeatureMessage.Calls(calls)) }
            if (calls.calls.isEmpty() && before.calls.isNotEmpty()) {
                val since = before.calls.map { it.connectedAtMs }.filter { it > 0 }.minOrNull()
                val seconds = since?.let { (System.currentTimeMillis() - it) / 1000 } ?: 0
                targets().forEach { log.add(ActivityKind.CALL, it, seconds = seconds) }
                // The list of recent calls follows when Android reports its change.
            }
        }
    }

    fun nameOf(number: String) = book.nameOf(number)

    private fun readBook(): PhoneBookInfo = book.read(
        simChoices().mapIndexed { index, (_, name) -> SimInfo("$index", name.ifEmpty { "SIM ${index + 1}" }) },
        accountNames(),
    )

    @SuppressLint("MissingPermission") // Checked by canCall.
    private fun accountNames(): Map<String, String> = if (!canCall) emptyMap() else {
        val all = telecom.callCapablePhoneAccounts.takeIf { it.size > 1 }.orEmpty()
        all.withIndex().associate { (index, account) -> account.id to labelOf(account).ifEmpty { "SIM ${index + 1}" } }
    }

    /** Some phones want a further permission for the name of a SIM card. A number is good enough then. */
    @SuppressLint("MissingPermission")
    private fun labelOf(account: PhoneAccountHandle): String = try {
        telecom.getPhoneAccount(account)?.label?.toString().orEmpty()
    } catch (_: SecurityException) {
        ""
    }

    /** Every connected device can show and control the calls of this one. */
    private fun targets(): List<String> =
        link.state.value.devices.filter { it.isConnected }.map { it.peer.deviceId }

    private fun sendBook(deviceId: String, book: PhoneBookInfo = readBook()) {
        if (!canCall) return
        sentBook = book
        link.send(deviceId, FeatureMessage.PhoneBook(book))
    }

    // ---- Without the phone app role ----

    private fun basicState(intent: Intent) {
        val number = @Suppress("DEPRECATION") intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        val isRinging = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> true
            TelephonyManager.EXTRA_STATE_OFFHOOK -> false
            else -> null
        }
        val at = SystemClock.elapsedRealtime()
        // One after the other: what came before must be known when the next one is looked at.
        scope.launch {
            waitingForNumber?.cancel()
            if (isRinging == null) {
                update(NO_CALLS)
                return@launch
            }
            val (lastNumber, dialledAt) = dialled
            val justDialled = lastNumber.takeIf { !isRinging && at - dialledAt < DIAL_MS }
            val before = own.value.calls.firstOrNull()
            val call = basicCall(isRinging, number?.ifEmpty { null } ?: before?.number?.ifEmpty { null } ?: justDialled, before, System.currentTimeMillis())
            if (call.number.isNotEmpty() || !isRinging) return@launch showBasic(call)
            // The number follows in a moment, if Android gives it to EcoLink at all.
            waitingForNumber = scope.launch {
                delay(NUMBER_MS)
                showBasic(call)
                // The phone app writes who it is on its own notification.
                repeat(5) {
                    val title = notifications.callerTitle()
                    if (title.isNotEmpty()) return@launch showBasic(call.copy(name = title))
                    delay(NUMBER_MS)
                }
            }
        }
    }

    private var waitingForNumber: Job? = null

    private fun showBasic(call: CallInfo) {
        val named = if (call.name.isEmpty()) call.copy(name = book.nameOf(call.number)) else call
        update(CallsInfo(listOf(named), muted = false, routes = emptyList(), fullControl = false, takenBy = ""))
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
        private const val LAST_PHONE = "last_phone"
        private const val DIAL_MS = 15_000L
        private const val ASK = "ask"
        private const val NUMBER_MS = 700L
        private val EDITS = setOf("star", "unstar", "block", "unblock", "delete_call", "delete_calls_with")

        /** A device that has not appeared as a headset by then will not. */
        private const val MOVE_MS = 30_000L

        /** Announced by a device that can be the phone's Bluetooth headset. */
        const val CALL_AUDIO = "call_audio"

        /** Announced by a phone whose user has not allowed calls. */
        const val CALLS_OFF = "calls_off"

        val PERMISSIONS = listOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.CALL_PHONE,
        )
    }
}

/** The Bluetooth connection to a device, which shows up under the name of the device. */
fun routeTo(deviceName: String, routes: List<CallRoute>): CallRoute? =
    routes.find { it.kind == "bluetooth" && it.name.trim().equals(deviceName.trim(), ignoreCase = true) }
