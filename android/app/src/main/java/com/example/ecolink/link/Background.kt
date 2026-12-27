package com.example.ecolink.link

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Some brands freeze apps shortly after the screen goes off, even with a running
 * foreground service. Other devices then see this one as offline. Only the user's
 * permission to ignore battery optimisation prevents that.
 */
@Singleton
class Background @Inject constructor(@ApplicationContext private val context: Context) {
    private val _wasFrozen = MutableStateFlow(false)

    /** True once this app was stopped for a while although it should have been running. */
    val wasFrozen = _wasFrozen.asStateFlow()

    val isAllowed: Boolean
        get() = context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)

    /** Calls [onThawed] whenever the app continues after being frozen. Runs until cancelled. */
    suspend fun watch(onThawed: () -> Unit) {
        // This clock stands still while the device sleeps, so a normal sleep does not count.
        var last = SystemClock.uptimeMillis()
        while (true) {
            delay(CHECK_MS)
            val now = SystemClock.uptimeMillis()
            if (now - last > CHECK_MS + FROZEN_MS) {
                _wasFrozen.value = true
                onThawed()
            }
            last = now
        }
    }

    /** Opens Android's question, or its list of apps where Google Play forbids the question. */
    @SuppressLint("BatteryLife") // Only the edition outside Google Play has the permission.
    fun ask(from: Context) {
        val app = Uri.fromParts("package", context.packageName, null)
        val canAsk = context.checkSelfPermission(
            Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        ) == PackageManager.PERMISSION_GRANTED
        val pages = listOfNotNull(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app).takeIf { canAsk && !isAllowed },
            // Allowed already but frozen all the same: the brand has its own switch there.
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app).takeIf { isAllowed },
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app),
        )
        for (page in pages) {
            try {
                from.startActivity(page)
                return
            } catch (_: ActivityNotFoundException) {
                // Not every brand has every page.
            }
        }
    }

    private companion object {
        const val CHECK_MS = 5_000L
        const val FROZEN_MS = 8_000L
    }
}
