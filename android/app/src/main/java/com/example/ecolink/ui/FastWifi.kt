package com.example.ecolink.ui

import android.net.wifi.WifiManager
import android.view.InputDevice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * For screens that control another device. Otherwise Wi-Fi sleeps between two packets,
 * which is felt as stutter. With [unbuffered], touches do not wait for the next picture either.
 */
@Composable
internal fun FastWifi(unbuffered: Boolean = false) {
    val view = LocalView.current
    DisposableEffect(view, unbuffered) {
        val lock = view.context.applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "EcoLink control")
        lock?.setReferenceCounted(false)
        lock?.acquire()
        if (unbuffered) view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER)
        onDispose {
            lock?.release()
            if (unbuffered) view.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE)
        }
    }
}
