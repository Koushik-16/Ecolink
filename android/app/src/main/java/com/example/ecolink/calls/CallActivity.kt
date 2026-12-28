package com.example.ecolink.calls

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ecolink.MainActivity
import com.example.ecolink.R
import com.example.ecolink.core.CallInput
import com.example.ecolink.ui.BesideCutout
import com.example.ecolink.ui.calls.CallScreen
import com.example.ecolink.ui.calls.dialerTools
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.update

/**
 * The phone screen: running calls, or the dial pad. A tablet uses its connected
 * phone, so numbers in other apps can be called from there too.
 */
@AndroidEntryPoint
class CallActivity : ComponentActivity() {
    @Inject lateinit var center: CallCenter
    @Inject lateinit var settings: DialerSettings
    @Inject lateinit var reminders: CallReminders

    private var number by mutableStateOf("")

    /** The connected phone that makes the calls, if this device cannot. */
    private var phone by mutableStateOf<String?>(null)
    private var isDialing by mutableStateOf(false)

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
            val book by center.ownBook.collectAsStateWithLifecycle()
            val personal by settings.values.collectAsStateWithLifecycle()
            val own by center.own.collectAsStateWithLifecycle()
            val others by center.others.collectAsStateWithLifecycle()
            val books by center.books.collectAsStateWithLifecycle()
            val takers by center.takers.collectAsStateWithLifecycle(emptyMap())
            val phones by center.phones.collectAsStateWithLifecycle(emptyMap())
            val through = phone
            val calls = if (through == null) own else others[through] ?: NO_CALLS
            val atEar = calls.calls.any { it.state == "active" || it.state == "dialing" } &&
                through == null && calls.routes.any { it.active && it.kind == "earpiece" }
            LaunchedEffect(atEar) { hold(atEar) }
            LaunchedEffect(calls.calls.isEmpty(), isDialing) {
                if (calls.calls.isEmpty() && !isDialing) finish()
            }
            EcolinkTheme {
                BesideCutout {
                    Scaffold { insets ->
                        if (!center.hasPhone && through == null) {
                            Text(stringResource(R.string.calls_no_phone), Modifier.padding(insets).padding(24.dp))
                            return@Scaffold
                        }
                        CallScreen(
                            calls = calls,
                            book = if (through == null) book else books[through],
                            initialNumber = number,
                            onInput = ::handle,
                            modifier = Modifier.fillMaxSize().padding(insets),
                            takers = takers,
                            tools = dialerTools(personal, settings, reminders, ::message),
                            phones = if (through == null) emptyMap() else phones,
                            phone = through,
                            onPhone = {
                                phone = it
                                center.lastPhone = it
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        read(intent)
    }

    override fun onStart() {
        super.onStart()
        center.openScreens.update { it + 1 }
    }

    override fun onStop() {
        super.onStop()
        center.openScreens.update { it - 1 }
        hold(false)
    }

    private fun read(intent: Intent) {
        phone = if (center.hasPhone) null else center.phoneForCalls()
        isDialing = intent.action == Intent.ACTION_DIAL || intent.action == Intent.ACTION_VIEW
        if (!isDialing) return
        number = intent.data?.schemeSpecificPart.orEmpty()
        // Names and numbers stay hidden while the phone is locked.
        setShowWhenLocked(false)
        center.loadOwnBook()
    }

    private fun message(name: String, number: String) {
        val through = phone
        val intent = if (through == null) {
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
        } else {
            MainActivity.messages(this, through, name, number)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // A phone without an app for text messages.
        }
    }

    private fun handle(input: CallInput) {
        val through = phone
        if (through != null) center.send(through, input) else center.run(input)
    }

    private fun hold(near: Boolean) {
        if (near && !proximity.isHeld) proximity.acquire(4 * 60 * 60 * 1000L)
        if (!near && proximity.isHeld) proximity.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
    }

    companion object {
        /** The dial pad with recent calls and contacts. */
        fun dialer(context: Context): Intent = intent(context).setAction(Intent.ACTION_DIAL)

        fun intent(context: Context): Intent =
            Intent(context, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
