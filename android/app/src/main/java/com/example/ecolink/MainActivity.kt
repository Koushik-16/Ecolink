package com.example.ecolink

import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.example.ecolink.link.Background
import com.example.ecolink.link.LinkService
import com.example.ecolink.ui.BesideCutout
import com.example.ecolink.ui.EcolinkNavigation
import com.example.ecolink.ui.OpenPage
import com.example.ecolink.ui.setup.SetupScreen
import com.example.ecolink.ui.setup.canUseLocalNetwork
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val preferences by lazy { getSharedPreferences("app", Context.MODE_PRIVATE) }
    @Inject lateinit var background: Background
    private var ready by mutableStateOf(false)
    private var openPage by mutableStateOf<OpenPage?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // After a rotation the page is already open.
        if (savedInstanceState == null) openPage = read(intent)
        setContent {
            EcolinkTheme {
                BesideCutout {
                    if (ready) {
                        EcolinkNavigation(openPage, onOpened = { openPage = null })
                    } else {
                        SetupScreen(onBattery = { background.ask(this) }, onDone = ::finishSetup)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openPage = read(intent)
    }

    private fun read(intent: Intent): OpenPage? {
        if (intent.getBooleanExtra(SETTINGS, false)) return OpenPage.Settings
        // Other apps can start this activity too, so only a real device id counts.
        fun device(name: String) =
            intent.getStringExtra(name)?.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
        return device(CALLS)?.let(OpenPage::Calls) ?: device(MESSAGES)?.let {
            OpenPage.Messages(it, intent.getStringExtra(NAME).orEmpty(), intent.getStringExtra(NUMBER).orEmpty())
        }
    }

    /** Otherwise Wi-Fi sleeps between packets, which delays each one by up to a fifth of a second. */
    private val fastWifi by lazy {
        getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "EcoLink open")
            .apply { setReferenceCounted(false) }
    }

    override fun onStop() {
        fastWifi.release()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        fastWifi.acquire()
        // The local network permission can be withdrawn at any time.
        ready = preferences.getBoolean(SETUP_DONE, false) && canUseLocalNetwork()
        if (ready) LinkService.start(this)
    }

    private fun finishSetup() {
        preferences.edit { putBoolean(SETUP_DONE, true) }
        ready = true
        LinkService.start(this)
    }

    companion object {
        private const val SETUP_DONE = "setup_done"
        private const val SETTINGS = "settings"
        private const val CALLS = "calls"
        private const val MESSAGES = "messages"
        private const val NAME = "name"
        private const val NUMBER = "number"

        /** Opens the settings page. */
        fun settings(context: Context): Intent = Intent(context, MainActivity::class.java).putExtra(SETTINGS, true)

        /** Opens the calls of a connected phone. */
        fun calls(context: Context, deviceId: String): Intent =
            page(context, "calls/$deviceId").putExtra(CALLS, deviceId)

        /** Opens the text messages of a connected phone. */
        fun messages(context: Context, deviceId: String, name: String = "", number: String = ""): Intent =
            page(context, "messages/$deviceId/$number").putExtra(MESSAGES, deviceId)
                .putExtra(NAME, name).putExtra(NUMBER, number)

        /** Without an own action, notifications of different phones would all open the same one. */
        private fun page(context: Context, action: String) =
            Intent(context, MainActivity::class.java).setAction(action)
    }
}
