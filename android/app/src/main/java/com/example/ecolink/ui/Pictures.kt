package com.example.ecolink.ui

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.example.ecolink.R
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Pictures that were shown lately, so that scrolling back does not load them again. */
private val recent = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount
}

/** Rows that scrolled away give up their place, so the visible ones come first. */
private val places = Semaphore(8)

/** Loads a picture in the background. Null until then, without a [key], and if there is none. */
@Composable
fun rememberPicture(key: String?, load: suspend () -> Bitmap?): ImageBitmap? {
    val picture by produceState(key?.let(recent::get), key) {
        value = key?.let(recent::get)
        if (key == null || value != null) return@produceState
        value = places.withPermit { withContext(Dispatchers.IO) { load() } }?.asImageBitmap()
            ?.also { recent.put(key, it) }
    }
    return picture
}

/** The preview of a photo, video or song, or an icon. */
@Composable
fun Preview(picture: ImageBitmap?, size: Dp = 48.dp, icon: @Composable () -> Unit) {
    if (picture == null) return icon()
    Image(
        picture, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(size).clip(MaterialTheme.shapes.small),
    )
}

/** The icon of an app on this device. */
@Composable
fun InstalledAppIcon(packageName: String, @DrawableRes fallback: Int = R.drawable.ic_apps) {
    val context = LocalContext.current
    val picture = rememberPicture("app/$packageName") { appIcon(context, packageName) }
    Preview(picture, 44.dp) { IconBadge(fallback) }
}

private fun appIcon(context: Context, packageName: String): Bitmap? = try {
    context.packageManager.getApplicationIcon(packageName).toBitmap(ICON_PIXELS, ICON_PIXELS)
} catch (_: PackageManager.NameNotFoundException) {
    null // Removed since.
}

/** What Android shows for a file on this device, or null for files without a picture. */
fun ContentResolver.preview(uri: Uri): Bitmap? = try {
    loadThumbnail(uri, Size(PREVIEW_PIXELS, PREVIEW_PIXELS), null)
} catch (_: IOException) {
    null
} catch (_: RuntimeException) {
    null // The file is gone or no longer readable, or its app is broken.
}

private const val ICON_PIXELS = 144
private const val PREVIEW_PIXELS = 160
