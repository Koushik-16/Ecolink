package com.example.ecolink.calls

import android.telecom.Call
import android.telecom.CallScreeningService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.concurrent.thread

/** Android asks this before the phone rings, while EcoLink is the phone app. */
@AndroidEntryPoint
class UnknownCallerService : CallScreeningService() {
    @Inject lateinit var settings: DialerSettings
    @Inject lateinit var center: CallCenter

    override fun onScreenCall(details: Call.Details) {
        thread(name = "caller check") {
            val rule = settings.values.value.unknownCallers
            val number = details.handle?.schemeSpecificPart.orEmpty()
            val applies = rule != UnknownCallers.Ring && details.callDirection == Call.Details.DIRECTION_INCOMING &&
                center.canCheckNames && center.nameOf(number).isEmpty()
            val answer = CallResponse.Builder()
            if (applies && rule == UnknownCallers.Silence) answer.setSilenceCall(true)
            // It still shows up in the list of calls.
            if (applies && rule == UnknownCallers.Decline) answer.setDisallowCall(true).setRejectCall(true)
            respondToCall(details, answer.build())
        }
    }
}
