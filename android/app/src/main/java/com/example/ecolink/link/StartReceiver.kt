package com.example.ecolink.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.ecolink.calls.CallReminders
import com.example.ecolink.ui.setup.canUseLocalNetwork
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Reconnects after a reboot or an app update, once something has been paired. */
@AndroidEntryPoint
class StartReceiver : BroadcastReceiver() {
    @Inject lateinit var store: DeviceStore
    @Inject lateinit var reminders: CallReminders

    override fun onReceive(context: Context, intent: Intent) {
        val expected = intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (expected) reminders.restore()
        if (expected && store.hasPeers && context.canUseLocalNetwork()) {
            LinkService.start(context)
        }
    }
}
