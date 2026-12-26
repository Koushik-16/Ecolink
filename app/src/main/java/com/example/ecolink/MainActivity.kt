package com.example.ecolink

import android.content.Context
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
import com.example.ecolink.ui.EcolinkNavigation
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            EcolinkTheme {
                if (ready) EcolinkNavigation() else SetupScreen(onBattery = { background.ask(this) }, onDone = ::finishSetup)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The local network permission can be withdrawn at any time.
        ready = preferences.getBoolean(SETUP_DONE, false) && canUseLocalNetwork()
        if (ready) LinkService.start(this)
    }

    private fun finishSetup() {
        preferences.edit { putBoolean(SETUP_DONE, true) }
        ready = true
        LinkService.start(this)
    }

    private companion object {
        const val SETUP_DONE = "setup_done"
    }
}
