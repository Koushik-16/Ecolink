package com.example.ecolink.calls

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.ecolink.R
import com.example.ecolink.core.CallInput
import com.example.ecolink.core.PhoneBookInfo
import com.example.ecolink.ui.calls.CallScreen
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The phone screen of this device: running calls, or the dial pad. */
@AndroidEntryPoint
class CallActivity : ComponentActivity() {
    @Inject lateinit var center: CallCenter

    private var book by mutableStateOf<PhoneBookInfo?>(null)
    private var number by mutableStateOf("")
    private var isDialing by mutableStateOf(false)
    private var choosingSimFor by mutableStateOf<String?>(null)

    // Turns the screen off at the ear.
    private val proximity by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "EcoLink:call")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        read(intent)
        setContent {
            val calls by center.own.collectAsStateWithLifecycle()
            val atEar = calls.calls.any { it.state == "active" || it.state == "dialing" } &&
                calls.routes.any { it.active && it.kind == "earpiece" }
            LaunchedEffect(atEar) { hold(atEar) }
            LaunchedEffect(calls.calls.isEmpty(), isDialing) {
                if (calls.calls.isEmpty() && !isDialing) finish()
            }
            EcolinkTheme {
                Scaffold { insets ->
                    CallScreen(
                        calls = calls,
                        book = book,
                        initialNumber = number,
                        onInput = ::handle,
                        modifier = Modifier.fillMaxSize().padding(insets),
                    )
                }
                choosingSimFor?.let { SimDialog(it) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        read(intent)
    }

    override fun onStop() {
        super.onStop()
        hold(false)
    }

    private fun read(intent: Intent) {
        isDialing = intent.action == Intent.ACTION_DIAL || intent.action == Intent.ACTION_VIEW
        if (!isDialing) return
        number = intent.data?.schemeSpecificPart.orEmpty()
        // Names and numbers stay hidden while the phone is locked.
        setShowWhenLocked(false)
        lifecycleScope.launch { book = withContext(Dispatchers.IO) { center.ownBook() } }
    }

    private fun handle(input: CallInput) {
        if (input.action == "dial" && center.simChoices().isNotEmpty()) {
            choosingSimFor = input.value
        } else {
            center.run(input)
        }
    }

    private fun hold(near: Boolean) {
        if (near && !proximity.isHeld) proximity.acquire(4 * 60 * 60 * 1000L)
        if (!near && proximity.isHeld) proximity.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }

    @Composable
    private fun SimDialog(number: String) {
        AlertDialog(
            onDismissRequest = { choosingSimFor = null },
            title = { Text(stringResource(R.string.calls_choose_sim)) },
            text = {
                Column {
                    for ((sim, name) in center.simChoices()) {
                        ListItem(
                            headlineContent = { Text(name) },
                            modifier = Modifier.clickable {
                                choosingSimFor = null
                                center.dial(number, sim)
                            },
                        )
                    }
                }
            },
            confirmButton = {},
        )
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
