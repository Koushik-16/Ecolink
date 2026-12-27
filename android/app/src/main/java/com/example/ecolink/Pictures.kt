package com.example.ecolink

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Reads a picture from another device. A small file can hold a picture that needs gigabytes
 * of memory, so it is made smaller while it is read: at most about twice [longest] pixels.
 */
fun decodePicture(data: ByteArray, longest: Int): Bitmap? {
    if (data.isEmpty()) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    val scale = sampleSize(options.outWidth, options.outHeight, longest) ?: return null
    return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = scale })
}

/** A power of two, as Android wants it. Null if the size is no real one. */
internal fun sampleSize(width: Int, height: Int, longest: Int): Int? {
    if (width <= 0 || height <= 0 || maxOf(width, height) > MAX_SIDE) return null
    var scale = 1
    while (maxOf(width, height) / scale > 2 * longest) scale *= 2
    return scale
}

private const val MAX_SIDE = 30_000
