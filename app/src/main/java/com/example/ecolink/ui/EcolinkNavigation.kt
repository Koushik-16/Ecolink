package com.example.ecolink.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ecolink.R
import com.example.ecolink.ui.browse.BrowseScreen
import com.example.ecolink.ui.calls.RemoteCallsScreen
import com.example.ecolink.ui.device.DevicePages
import com.example.ecolink.ui.device.DeviceScreen
import com.example.ecolink.ui.devices.DevicesScreen
import com.example.ecolink.ui.history.ActivityScreen
import com.example.ecolink.ui.history.ClipboardScreen
import com.example.ecolink.ui.pairing.ScanScreen
import com.example.ecolink.ui.pairing.ShowCodeScreen
import com.example.ecolink.ui.settings.SettingsScreen
import com.example.ecolink.ui.transfers.TransfersScreen

private const val DEVICES = "devices"
private const val DEVICE = "device/"
private const val BROWSE = "browse/"
private const val CALLS = "calls/"
private const val SCAN = "scan"
private const val SHOW = "show"

/** Pages that are not about one device. */
enum class Page(@param:StringRes val title: Int) {
    Transfers(R.string.transfers_title),
    Clipboard(R.string.clipboard_title),
    Activity(R.string.activity_title),
    Settings(R.string.settings_title),
}

@Composable
fun EcolinkNavigation() {
    val navigation = rememberNavController()
    // Also correct when "back" and "paired" happen at the same moment.
    val toDevices: () -> Unit = { navigation.popBackStack(DEVICES, inclusive = false) }
    val pages = DevicePages(
        onBrowse = { navigation.navigate(BROWSE + it) { launchSingleTop = true } },
        onCalls = { navigation.navigate(CALLS + it) { launchSingleTop = true } },
        onTransfers = { navigation.navigate(Page.Transfers.name) { launchSingleTop = true } },
    )
    val back: () -> Unit = { if (!navigation.popBackStack()) toDevices() }
    NavHost(navigation, startDestination = DEVICES) {
        composable(DEVICES) {
            DevicesScreen(
                onScan = { navigation.navigate(SCAN) { launchSingleTop = true } },
                onShowCode = { navigation.navigate(SHOW) { launchSingleTop = true } },
                onOpen = { navigation.navigate(it.name) { launchSingleTop = true } },
                pages = pages,
                onDevice = { navigation.navigate(DEVICE + it) { launchSingleTop = true } },
            )
        }
        composable(SCAN) { ScanScreen(onClose = toDevices) }
        composable(SHOW) { ShowCodeScreen(onClose = toDevices) }
        composable("$DEVICE{id}") { entry ->
            DeviceScreen(checkNotNull(entry.arguments?.getString("id")), pages, onClose = toDevices)
        }
        composable("$BROWSE{id}") { BrowseScreen(onClose = back) }
        composable("$CALLS{id}") { RemoteCallsScreen(onClose = back) }
        composable(Page.Transfers.name) { TransfersScreen(onClose = toDevices) }
        composable(Page.Clipboard.name) { ClipboardScreen(onClose = toDevices) }
        composable(Page.Activity.name) { ActivityScreen(onClose = toDevices) }
        composable(Page.Settings.name) { SettingsScreen(onClose = toDevices) }
    }
}
