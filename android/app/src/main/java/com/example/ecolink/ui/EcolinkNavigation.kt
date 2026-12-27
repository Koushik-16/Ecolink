package com.example.ecolink.ui

import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ecolink.R
import com.example.ecolink.ui.apps.AppsScreen
import com.example.ecolink.ui.browse.BrowseScreen
import com.example.ecolink.ui.calls.RemoteCallsScreen
import com.example.ecolink.ui.device.DevicePages
import com.example.ecolink.ui.device.DeviceScreen
import com.example.ecolink.ui.devices.DevicesScreen
import com.example.ecolink.ui.history.ActivityScreen
import com.example.ecolink.ui.history.ClipboardScreen
import com.example.ecolink.ui.messages.MessagesScreen
import com.example.ecolink.ui.pairing.ScanScreen
import com.example.ecolink.ui.pairing.ShowCodeScreen
import com.example.ecolink.ui.remote.RemoteScreen
import com.example.ecolink.ui.settings.PartsScreen
import com.example.ecolink.ui.settings.SettingsScreen
import com.example.ecolink.ui.transfers.TransfersScreen

private const val DEVICES = "devices"
private const val DEVICE = "device/"
private const val BROWSE = "browse/"
private const val CALLS = "calls/"
private const val MESSAGES = "messages/"
private const val APPS = "apps/"
private const val REMOTE = "remote/"
private const val SCAN = "scan"
private const val SHOW = "show"
private const val PARTS = "parts"
private const val PAGE_MS = 220

/** Pages that are not about one device. */
enum class Page(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    Transfers(R.string.transfers_title, R.drawable.ic_transfers),
    Clipboard(R.string.clipboard_title, R.drawable.ic_clipboard),
    Activity(R.string.activity_title, R.drawable.ic_history),
    Settings(R.string.settings_title, R.drawable.ic_settings),
}

/** A page that a notification opens. */
sealed interface OpenPage {
    data object Settings : OpenPage
    data class Calls(val deviceId: String) : OpenPage
    data class Messages(val deviceId: String, val name: String = "", val number: String = "") : OpenPage
}

@Composable
fun EcolinkNavigation(openPage: OpenPage?, onOpened: () -> Unit) {
    val navigation = rememberNavController()
    LaunchedEffect(openPage) {
        val route = when (openPage) {
            null -> return@LaunchedEffect
            OpenPage.Settings -> Page.Settings.name
            is OpenPage.Calls -> CALLS + openPage.deviceId
            is OpenPage.Messages -> conversation(openPage.deviceId, openPage.name, openPage.number)
        }
        navigation.navigate(route) { launchSingleTop = true }
        onOpened()
    }
    // Also correct when "back" and "paired" happen at the same moment.
    val toDevices: () -> Unit = { navigation.popBackStack(DEVICES, inclusive = false) }
    val pages = DevicePages(
        onBrowse = { navigation.navigate(BROWSE + it) { launchSingleTop = true } },
        onCalls = { navigation.navigate(CALLS + it) { launchSingleTop = true } },
        onMessages = { navigation.navigate(MESSAGES + it) { launchSingleTop = true } },
        onApps = { navigation.navigate(APPS + it) { launchSingleTop = true } },
        onRemote = { navigation.navigate(REMOTE + it) { launchSingleTop = true } },
        onTransfers = { navigation.navigate(Page.Transfers.name) { launchSingleTop = true } },
    )
    val back: () -> Unit = { if (!navigation.popBackStack()) toDevices() }
    NavHost(
        navigation, startDestination = DEVICES,
        // Short, and in the direction of the way through the app.
        enterTransition = { slideInHorizontally(tween(PAGE_MS)) { it / 8 } + fadeIn(tween(PAGE_MS)) },
        exitTransition = { fadeOut(tween(PAGE_MS)) },
        popEnterTransition = { fadeIn(tween(PAGE_MS)) },
        popExitTransition = { slideOutHorizontally(tween(PAGE_MS)) { it / 8 } + fadeOut(tween(PAGE_MS)) },
    ) {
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
        composable("$CALLS{id}") { 
            RemoteCallsScreen(
                onClose = back,
                onMessage = { id, name, number -> navigation.navigate(conversation(id, name, number)) },
            )
        }
        composable("$MESSAGES{id}?name={name}&number={number}") { MessagesScreen(onClose = back) }
        composable("$APPS{id}") { entry ->
            AppsScreen(checkNotNull(entry.arguments?.getString("id")), onClose = back)
        }
        composable("$REMOTE{id}") { entry ->
            RemoteScreen(checkNotNull(entry.arguments?.getString("id")), onClose = back)
        }
        composable(Page.Transfers.name) { TransfersScreen(onClose = toDevices) }
        composable(Page.Clipboard.name) { ClipboardScreen(onClose = toDevices) }
        composable(Page.Activity.name) { ActivityScreen(onClose = toDevices) }
        composable(Page.Settings.name) {
            SettingsScreen(onClose = toDevices, onParts = { navigation.navigate(PARTS) { launchSingleTop = true } })
        }
        composable(PARTS) { PartsScreen(onClose = back) }
    }
}

/** The messages of a phone, or directly those with one person. */
private fun conversation(deviceId: String, name: String, number: String): String =
    if (number.isEmpty()) MESSAGES + deviceId
    else "$MESSAGES$deviceId?name=${Uri.encode(name)}&number=${Uri.encode(number)}"
