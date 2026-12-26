package com.example.ecolink.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.PersistableBundle
import android.util.Log
import androidx.core.content.FileProvider
import com.example.ecolink.R
import com.example.ecolink.Settings
import com.example.ecolink.core.ClipboardItem
import com.example.ecolink.core.FeatureMessage
import com.example.ecolink.core.NodeEvent
import com.example.ecolink.link.Feature
import com.example.ecolink.link.LinkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Copies between devices. Android lets an app read the clipboard only while it is visible. */
@Singleton
class ClipboardSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: LinkManager,
    private val history: ClipHistory,
    private val settings: Settings,
) : Feature {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    override val abilities = setOf("clipboard")

    override fun onEvent(event: NodeEvent) {
        val item = ((event as? NodeEvent.Message)?.message as? FeatureMessage.Clipboard)?.v1 ?: return
        if (!settings.values.value.receiveClipboard) return
        val sender = link.state.value.devices.find { it.peer.deviceId == event.deviceId }?.peer?.name
        scope.launch {
            try {
                write(item)
                if (!item.sensitive) history.add(sender.orEmpty(), item.text, item.html)
            } catch (e: Exception) {
                Log.w(TAG, "A received clipboard item could not be used", e)
            }
        }
    }

    /** Puts an earlier text back on this device's clipboard. */
    fun copy(clip: Clip) = write(ClipboardItem(clip.text, clip.html, ByteArray(0), false))

    /** Sends to one device, or to all connected ones. Returns how many got it. */
    fun send(item: ClipboardItem, deviceId: String? = null): Int {
        val targets = link.state.value.devices.filter {
            it.isConnected && (it.peer.deviceId == deviceId || deviceId == null && "clipboard" in it.features)
        }
        val sent = targets.count { link.send(it.peer.deviceId, FeatureMessage.Clipboard(item)) }
        if (sent > 0 && !item.sensitive) history.add("", item.text, item.html)
        return sent
    }

    /** Reads the clipboard. Returns null when it is empty. Call only from a focused window. */
    suspend fun read(): ClipboardItem? {
        val clip = clipboard.primaryClip ?: return null
        val sensitive =
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        val item = (0 until clip.itemCount).map(clip::getItemAt).firstOrNull() ?: return null
        val image = item.uri?.takeIf { clip.description.hasMimeType("image/*") }
        return withContext(Dispatchers.IO) {
            val png = image?.let(::readImage) ?: ByteArray(0)
            val text = if (png.isEmpty()) item.coerceToText(context).toString() else ""
            ClipboardItem(text, item.htmlText.orEmpty(), png, sensitive)
                .takeIf { text.isNotEmpty() || png.isNotEmpty() }
        }
    }

    private fun readImage(uri: Uri): ByteArray? = try {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val pixels = info.size.width.toDouble() * info.size.height
            if (pixels > MAX_PIXELS) {
                val scale = sqrt(MAX_PIXELS / pixels)
                decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            }
        }
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            .toByteArray().takeIf { it.size <= MAX_IMAGE_BYTES }
    } catch (e: IOException) {
        Log.w(TAG, "The copied image could not be read", e)
        null
    }

    private fun write(item: ClipboardItem) {
        val label = context.getString(R.string.app_name)
        val clip = when {
            item.imagePng.isNotEmpty() -> {
                val folder = File(context.cacheDir, "clipboard").apply { mkdirs() }
                // A new name each time: apps may cache the previous image by its address.
                folder.listFiles()?.forEach(File::delete)
                val file = File(folder, "${System.currentTimeMillis()}.png")
                file.writeBytes(item.imagePng)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                ClipData.newUri(context.contentResolver, label, uri)
            }
            item.html.isNotEmpty() -> ClipData.newHtmlText(label, item.text, item.html)
            else -> ClipData.newPlainText(label, item.text)
        }
        if (item.sensitive) {
            clip.description.extras =
                PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        clipboard.setPrimaryClip(clip)
    }

    private companion object {
        const val TAG = "ClipboardSync"
        const val MAX_PIXELS = 12_000_000.0
        const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
    }
}
