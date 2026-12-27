package com.example.ecolink.clipboard

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.example.ecolink.R
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkService
import com.example.ecolink.ui.setup.canUseLocalNetwork
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** An invisible window: Android shows the clipboard only to the app that has the focus. */
@AndroidEntryPoint
class SendClipboardActivity : ComponentActivity() {
    @Inject lateinit var clipboard: ClipboardSync
    @Inject lateinit var link: LinkManager
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (canUseLocalNetwork()) LinkService.start(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || started) return
        started = true
        lifecycleScope.launch {
            val item = clipboard.read()
            // The link may just have been started by this tap.
            if (item != null) withTimeoutOrNull(CONNECT_MS) { link.state.first { it.connectedCount > 0 } }
            val message = when {
                item == null -> R.string.clipboard_empty
                clipboard.send(item) > 0 -> R.string.clipboard_sent
                else -> R.string.clipboard_nobody
            }
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private companion object {
        const val CONNECT_MS = 4_000L
    }
}
