package com.example.ecolink.remote

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.example.ecolink.R
import com.example.ecolink.files.TransferCenter
import com.example.ecolink.ui.setup.isGranted
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.launch

/** Opens the camera app because another device wants a photo, and sends the photo there. */
@AndroidEntryPoint
class CaptureActivity : ComponentActivity() {
    @Inject lateinit var transfers: TransferCenter
    private var photo: File? = null

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else fail(R.string.streams_permission)
    }

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = photo
        if (!taken || file == null) return@registerForActivityResult finish()
        lifecycleScope.launch {
            // Open before the next request deletes it; an open file stays readable.
            transfers.send(device, listOf(uriOf(file))).join()
            Toast.makeText(applicationContext, R.string.device_files_queued, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private val device: String get() = intent.getStringExtra(DEVICE).orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        photo = savedInstanceState?.getString(PHOTO)?.let(::File)
        if (device.isEmpty()) return finish()
        if (savedInstanceState != null) return // The camera is already open.
        // Android demands it here, because EcoLink also uses the camera itself.
        if (isGranted(Manifest.permission.CAMERA)) openCamera() else askPermission.launch(Manifest.permission.CAMERA)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PHOTO, photo?.path)
    }

    private fun openCamera() {
        val folder = File(cacheDir, "capture").apply { mkdirs() }
        folder.listFiles().orEmpty().forEach(File::delete)
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss"))
        val file = File(folder, "Photo $time.jpg")
        photo = file
        try {
            takePicture.launch(uriOf(file))
        } catch (_: ActivityNotFoundException) {
            fail(R.string.capture_no_camera)
        }
    }

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", file)

    private fun fail(text: Int) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        private const val DEVICE = "device"
        private const val PHOTO = "photo"

        fun intent(context: Context, deviceId: String): Intent = Intent(context, CaptureActivity::class.java)
            .setAction("capture/$deviceId") // Makes each device a separate PendingIntent.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(DEVICE, deviceId)
    }
}
