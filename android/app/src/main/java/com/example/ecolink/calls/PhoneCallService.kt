package com.example.ecolink.calls

import android.annotation.SuppressLint
import android.os.OutcomeReceiver
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.util.Log
import com.example.ecolink.R
import com.example.ecolink.core.CallInfo
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.CallMember
import com.example.ecolink.core.CallRoute
import com.example.ecolink.core.CallsInfo
import com.example.ecolink.link.backgroundScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android binds this while there are calls and EcoLink is the phone app. Runs on the main thread. */
@AndroidEntryPoint
class PhoneCallService : InCallService() {
    @Inject lateinit var center: CallCenter
    @Inject lateinit var alert: OwnCallAlert
    @Inject lateinit var settings: DialerSettings

    private class Tracked(val id: String, val call: Call, var name: String = "") {
        var wasDialing = false
    }

    private val scope = backgroundScope(Dispatchers.Main.immediate, "PhoneCallService")
    private val tracked = mutableListOf<Tracked>()
    private var nextId = 1
    private var muted = false
    private var endpoint: CallEndpoint? = null
    private var endpoints: List<CallEndpoint> = emptyList()
    private val ring by lazy { RingHelper(this) { silence() } }

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            answered(call, state)
            publish()
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) = publish()
        override fun onConferenceableCallsChanged(call: Call, calls: MutableList<Call>) = publish()
        override fun onParentChanged(call: Call, parent: Call?) = publish()
        override fun onChildrenChanged(call: Call, children: MutableList<Call>) = publish()
    }

    override fun onCreate() {
        super.onCreate()
        center.service = this
    }

    override fun onDestroy() {
        center.service = null
        scope.cancel()
        ring.stop()
        alert.hide()
        center.update(NO_CALLS)
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        val added = Tracked("${nextId++}", call)
        tracked += added
        call.registerCallback(callback)
        if (call.details.state == Call.STATE_SELECT_PHONE_ACCOUNT) chooseSim(call)
        scope.launch {
            added.name = withContext(Dispatchers.IO) { center.nameOf(call.number) }
            publish()
            if (call.stateName == "ringing" && settings.values.value.announceCaller) {
                ring.say(getString(R.string.calls_say, added.name.ifEmpty { getString(R.string.calls_unknown) }))
            }
        }
        if (call.stateName == "ringing" && settings.values.value.flipToSilence) ring.watch()
        publish()
        // Android shows the ringing screen through the notification.
        if (call.details.state != Call.STATE_RINGING) startActivity(CallActivity.intent(this))
    }

    /** A short vibration tells that the other side has answered. */
    private fun answered(call: Call, state: Int) {
        val of = tracked.find { it.call == call } ?: return
        if (state == Call.STATE_DIALING) of.wasDialing = true
        if (state != Call.STATE_ACTIVE || !of.wasDialing) return
        of.wasDialing = false
        if (settings.values.value.vibrateOnAnswer) ring.vibrate()
    }

    @SuppressLint("MissingPermission") // The phone app may do this without one, and only it runs this service.
    private fun silence() {
        ring.stop()
        try {
            getSystemService(TelecomManager::class.java).silenceRinger()
        } catch (e: SecurityException) {
            Log.w("PhoneCallService", "Not allowed to silence the phone", e)
        }
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        tracked.removeAll { it.call == call }
        publish()
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        muted = isMuted
        publish()
    }

    override fun onCallEndpointChanged(current: CallEndpoint) {
        endpoint = current
        publish()
    }

    override fun onAvailableCallEndpointsChanged(available: MutableList<CallEndpoint>) {
        endpoints = available.toList()
        publish()
    }

    @Deprecated("Replaced by the endpoint callbacks")
    override fun onCallAudioStateChanged(state: CallAudioState?) = Unit

    /** May be called from any thread. */
    fun run(input: CallInput) {
        scope.launch {
            val visible = visible()
            val target = visible.find { it.id == input.callId }
                // Somebody in a conference.
                ?: tracked.find { it.id == input.callId }
                ?: visible.find { it.call.stateName == "ringing" && input.action in listOf("answer", "reject") }
                ?: visible.firstOrNull()
            val call = target?.call
            when (input.action) {
                "answer" -> call?.answer(VideoProfile.STATE_AUDIO_ONLY)
                "reject" -> call?.reject(Call.REJECT_REASON_DECLINED)
                "reject_text" -> call?.reject(true, input.value)
                "silence" -> silence()
                "split" -> call?.splitFromConference()
                "hang_up" -> if (call?.stateName == "ringing") {
                    call.reject(Call.REJECT_REASON_DECLINED)
                } else {
                    call?.disconnect()
                }
                "hold" -> call?.hold()
                "resume" -> call?.unhold()
                "mute" -> setMuted(true)
                "unmute" -> setMuted(false)
                "tone" -> input.value.firstOrNull { it in "0123456789*#" }?.let { digit ->
                    call?.playDtmfTone(digit)
                    delay(150)
                    call?.stopDtmfTone()
                }
                "merge" -> if (call != null) merge(call)
                "swap" -> swap(visible)
                "route" -> endpoints.find { it.identifier.toString() == input.value }?.let(::route)
            }
        }
    }

    private fun merge(call: Call) {
        val other = call.conferenceableCalls.firstOrNull()
        if (other != null) call.conference(other) else call.mergeConference()
    }

    private fun swap(visible: List<Tracked>) {
        val conference = visible.find { it.call.details.can(Call.Details.CAPABILITY_SWAP_CONFERENCE) }
        if (conference != null) {
            conference.call.swapConference()
        } else {
            // Android puts the active call on hold by itself.
            visible.find { it.call.stateName == "holding" }?.call?.unhold()
        }
    }

    private fun route(target: CallEndpoint) = requestCallEndpointChange(
        target, mainExecutor,
        object : OutcomeReceiver<Void, CallEndpointException> {
            override fun onResult(result: Void?) = Unit
            override fun onError(error: CallEndpointException) {
                Log.w(TAG, "The audio could not be moved", error)
            }
        },
    )

    /** The app that placed the call did not choose a SIM card and there is no default. */
    private fun chooseSim(call: Call) {
        val account = getSystemService(TelecomManager::class.java).let {
            try {
                it.callCapablePhoneAccounts.firstOrNull()
            } catch (_: SecurityException) {
                null
            }
        }
        if (account != null) call.phoneAccountSelected(account, false) else call.disconnect()
    }

    /** Calls inside a conference are represented by the conference. */
    private fun visible() = tracked.filter { it.call.parent == null && it.call.stateName != null }

    private fun publish() {
        if (tracked.none { it.call.stateName == "ringing" }) ring.stop()
        val calls = visible().map {
            val details = it.call.details
            CallInfo(
                id = it.id,
                number = it.call.number,
                name = when {
                    details.hasProperty(Call.Details.PROPERTY_CONFERENCE) ->
                        getString(R.string.calls_conference)
                    else -> it.name.ifEmpty { details.callerDisplayName.orEmpty() }
                },
                state = checkNotNull(it.call.stateName),
                connectedAtMs = details.connectTimeMillis.coerceAtLeast(0),
                canHold = details.can(Call.Details.CAPABILITY_HOLD),
                canMerge = it.call.conferenceableCalls.isNotEmpty() ||
                    details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE),
                members = it.call.children.mapNotNull { child ->
                    tracked.find { one -> one.call == child }?.let { one -> CallMember(one.id, one.name, child.number) }
                },
            )
        }
        val routes = endpoints.map {
            val kind = when (it.endpointType) {
                CallEndpoint.TYPE_EARPIECE -> "earpiece"
                CallEndpoint.TYPE_SPEAKER -> "speaker"
                CallEndpoint.TYPE_BLUETOOTH -> "bluetooth"
                CallEndpoint.TYPE_WIRED_HEADSET -> "wired"
                else -> "other"
            }
            CallRoute(it.identifier.toString(), it.endpointName.toString(), kind, it.identifier == endpoint?.identifier)
        }
        val info = CallsInfo(calls, muted, routes, fullControl = true, takenBy = "")
        center.update(info)
        alert.show(info)
    }

    private val Call.number: String get() = details.handle?.schemeSpecificPart.orEmpty()

    /** Null for calls that are over. */
    private val Call.stateName: String?
        get() = when (details.state) {
            Call.STATE_RINGING, Call.STATE_SIMULATED_RINGING -> "ringing"
            Call.STATE_NEW, Call.STATE_CONNECTING, Call.STATE_DIALING, Call.STATE_PULLING_CALL,
            Call.STATE_SELECT_PHONE_ACCOUNT -> "dialing"
            Call.STATE_ACTIVE -> "active"
            Call.STATE_HOLDING -> "holding"
            else -> null
        }

    private companion object {
        const val TAG = "PhoneCallService"
    }
}
