package com.example.ecolink.streams

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.example.ecolink.R
import com.example.ecolink.core.StreamKind
import com.example.ecolink.ui.setup.isGranted
import com.example.ecolink.ui.theme.EcolinkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Asks the user before this device's screen, camera or sound is shared. */
@AndroidEntryPoint
class StreamRequestActivity : ComponentActivity() {
    @Inject lateinit var center: StreamCenter
    private lateinit var key: StreamKey
    private var answered = false

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // A camera also works without the microphone; its videos then have no sound.
        if (needed?.let(::isGranted) != false) {
            allowed()
        } else {
            Toast.makeText(this, R.string.streams_permission, Toast.LENGTH_LONG).show()
            decline()
        }
    }

    private val needed: String?
        get() = when (key.kind) {
            StreamKind.CAMERA -> Manifest.permission.CAMERA
            StreamKind.MICROPHONE, StreamKind.SYSTEM_AUDIO -> Manifest.permission.RECORD_AUDIO
            StreamKind.SCREEN -> null
        }

    private val askProjection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val data = it.data
        if (it.resultCode == Activity.RESULT_OK && data != null) start(data) else decline()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kind = StreamKind.entries.getOrNull(intent.getIntExtra(KIND, -1))
        val device = intent.getStringExtra(DEVICE)
        if (kind == null || device == null || StreamKey(device, kind) in center.running.value) {
            answered = true
            finish()
            return
        }
        key = StreamKey(device, kind)
        if (intent.getBooleanExtra(INCOMING, false)) {
            // Sound that already arrives. From a window, Android lets it play.
            answered = true
            StreamService.start(this, key.copy(incoming = true), null)
            finish()
            return
        }
        if (savedInstanceState != null) return // A system dialog is already open.
        if (needsAndroidConsent) {
            allowed() // Android shows its own question.
        } else {
            setContent { EcolinkTheme { Question() } }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !answered) center.declined(key)
    }

    private val needsAndroidConsent: Boolean
        get() = (key.kind == StreamKind.SCREEN || key.kind == StreamKind.SYSTEM_AUDIO) &&
            center.service?.canReuseConsent(key.kind) != true

    @Composable
    private fun Question() {
        AlertDialog(
            onDismissRequest = ::decline,
            title = { Text(stringResource(key.kind.question, center.deviceName(key.deviceId))) },
            text = {
                val isCamera = key.kind == StreamKind.CAMERA
                Text(stringResource(if (isCamera) R.string.streams_explain_camera else R.string.streams_explain))
            },
            confirmButton = { Button(onClick = ::allowed) { Text(stringResource(R.string.setup_allow)) } },
            dismissButton = { TextButton(onClick = ::decline) { Text(stringResource(R.string.streams_decline)) } },
        )
    }

    private fun allowed() {
        val permission = needed
        val isCamera = key.kind == StreamKind.CAMERA
        when {
            permission != null && !isGranted(permission) -> askPermission.launch(
                if (isCamera) arrayOf(permission, Manifest.permission.RECORD_AUDIO) else arrayOf(permission)
            )
            needsAndroidConsent -> {
                val manager = getSystemService(MediaProjectionManager::class.java)
                askProjection.launch(
                    manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                )
            }
            else -> start(null)
        }
    }

    // While this window is visible, Android allows starting a camera or microphone service.
    private fun start(projection: Intent?) {
        answered = true
        StreamService.start(this, key, projection)
        finish()
    }

    private fun decline() {
        answered = true
        center.declined(key)
        finish()
    }

    companion object {
        private const val DEVICE = "device"
        private const val KIND = "kind"
        private const val INCOMING = "incoming"

        fun intent(context: Context, key: StreamKey): Intent =
            Intent(context, StreamRequestActivity::class.java)
                .setAction("${key.deviceId}/${key.kind}/${key.incoming}") // Makes each request a separate PendingIntent.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra(DEVICE, key.deviceId)
                .putExtra(KIND, key.kind.ordinal).putExtra(INCOMING, key.incoming)
    }
}
