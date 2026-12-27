package com.example.ecolink.ui.share

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.ecolink.R
import com.example.ecolink.apps.AppCenter
import com.example.ecolink.clipboard.ClipboardSync
import com.example.ecolink.core.ClipboardItem
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.link.LinkManager
import com.example.ecolink.link.LinkService
import com.example.ecolink.link.LinkedDevice
import com.example.ecolink.ui.Item
import com.example.ecolink.ui.icon
import com.example.ecolink.ui.setup.canUseLocalNetwork
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch

/** Receives files and texts from the share sheet and asks which device should get them. */
@AndroidEntryPoint
class ShareActivity : ComponentActivity() {
    @Inject lateinit var link: LinkManager
    @Inject lateinit var transfers: TransferCenter
    @Inject lateinit var clipboard: ClipboardSync
    @Inject lateinit var apps: AppCenter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val files = intent.sharedFiles()
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        if (files.isEmpty() && text.isEmpty() || !canUseLocalNetwork()) {
            finish()
            return
        }
        LinkService.start(this)
        setContent {
            val state by link.state.collectAsStateWithLifecycle()
            // A text cannot wait for a device; files can.
            val devices = state.devices.filter {
                if (files.isNotEmpty()) it.takesFiles else "clipboard" in it.features || "links" in it.features
            }
            EcolinkTheme {
                AlertDialog(
                    onDismissRequest = ::finish,
                    title = { Text(stringResource(R.string.share_title)) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            if (devices.isEmpty()) Text(stringResource(R.string.share_nobody))
                            for (device in devices) {
                                Item(
                                    device.label, icon = device.peer.kind.icon,
                                    text = if (device.isConnected) null else stringResource(R.string.share_later),
                                    onClick = { send(device, files, text) },
                                )
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { TextButton(onClick = ::finish) { Text(stringResource(R.string.cancel)) } },
                )
            }
        }
    }

    private fun send(device: LinkedDevice, files: List<Uri>, text: String) {
        lifecycleScope.launch {
            val url = text.trim()
            if (files.isEmpty() && LINK.matches(url) && "links" in device.features) {
                apps.openLink(device.peer.deviceId, url)
                toast(R.string.links_sent)
            } else if (files.isEmpty()) {
                clipboard.send(ClipboardItem(text, "", ByteArray(0), false), device.peer.deviceId)
                toast(R.string.clipboard_sent)
            } else {
                toast(R.string.device_files_queued)
                // The other app's permission ends with this window, so open the files first.
                window.decorView.alpha = 0f
                transfers.send(device.peer.deviceId, files).join()
            }
            finish()
        }
    }

    private fun toast(text: Int) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    private fun Intent.sharedFiles(): List<Uri> = if (action == Intent.ACTION_SEND_MULTIPLE) {
        getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    } else {
        listOfNotNull(getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
    }.filter {
        // Never this app's own private files.
        it.scheme == "content" && it.authority.orEmpty().substringAfterLast('@') != "$packageName.files"
    }

    private companion object {
        /** A shared web page. Text with more than the address goes to the clipboard. */
        val LINK = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    }
}
