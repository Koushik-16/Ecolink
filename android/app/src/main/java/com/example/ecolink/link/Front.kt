package com.example.ecolink.link

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import android.provider.Settings
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Whether a window may open now. Android allows it only for some apps in the background. */
class Front @Inject constructor(@ApplicationContext private val context: Context) {
    /** The user allows "display over other apps", so windows can open at any time. */
    val isAllowed: Boolean get() = Settings.canDrawOverlays(context)

    val canOpen: Boolean
        get() {
            if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
            val state = RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
            return isAllowed || state.importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }

    companion object {
        /** Android's page for the permission. */
        fun settings(context: Context) = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null),
        )
    }
}
