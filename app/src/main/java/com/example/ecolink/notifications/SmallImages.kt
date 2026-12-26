package com.example.ecolink.notifications

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.scale
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/** Pictures small enough to travel with every message. */
@Singleton
class SmallImages @Inject constructor(@ApplicationContext private val context: Context) {
    private val appIcons = LruCache<String, ByteArray>(100)

    fun png(icon: Icon): ByteArray? = try {
        icon.loadDrawable(context)?.let(::png)
    } catch (_: RuntimeException) {
        null // Another app's picture can be broken or gone.
    }

    fun appIcon(packageName: String): ByteArray = appIcons[packageName] ?: try {
        png(context.packageManager.getApplicationIcon(packageName)).also { appIcons.put(packageName, it) }
    } catch (_: PackageManager.NameNotFoundException) {
        ByteArray(0)
    }

    fun artwork(picture: Bitmap): ByteArray {
        val factor = max(picture.width, picture.height) / ARTWORK_SIZE.toFloat()
        val small = if (factor <= 1) {
            picture
        } else {
            picture.scale(
                (picture.width / factor).toInt().coerceAtLeast(1),
                (picture.height / factor).toInt().coerceAtLeast(1),
            )
        }
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private fun png(drawable: Drawable): ByteArray = ByteArrayOutputStream().also {
        drawable.toBitmap(ICON_SIZE, ICON_SIZE).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private companion object {
        const val ICON_SIZE = 96
        const val ARTWORK_SIZE = 320
    }
}
