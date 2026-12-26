package com.example.ecolink.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ecolink.ui.devices.DevicesScreen
import com.example.ecolink.ui.pairing.ScanScreen
import com.example.ecolink.ui.pairing.ShowCodeScreen

private const val DEVICES = "devices"
private const val SCAN = "scan"
private const val SHOW = "show"

@Composable
fun EcolinkNavigation() {
    val navigation = rememberNavController()
    // Also correct when "back" and "paired" happen at the same moment.
    val toDevices: () -> Unit = { navigation.popBackStack(DEVICES, inclusive = false) }
    NavHost(navigation, startDestination = DEVICES) {
        composable(DEVICES) {
            DevicesScreen(
                onScan = { navigation.navigate(SCAN) { launchSingleTop = true } },
                onShowCode = { navigation.navigate(SHOW) { launchSingleTop = true } },
            )
        }
        composable(SCAN) { ScanScreen(onClose = toDevices) }
        composable(SHOW) { ShowCodeScreen(onClose = toDevices) }
    }
}
