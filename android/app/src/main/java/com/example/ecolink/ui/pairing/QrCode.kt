package com.example.ecolink.ui.pairing

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter

/** Draws [text] with one pixel per module; scale it up without smoothing. */
fun qrMatrix(text: String): BitMatrix =
    QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))

fun BitMatrix.toBitmap(): Bitmap {
    val pixels = IntArray(width * height) { i ->
        if (get(i % width, i / width)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/** Finds a QR code in the brightness plane of a camera image. Not thread-safe. */
class QrReader {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                // Dark terminals and apps show white modules on black.
                DecodeHintType.ALSO_INVERTED to true,
            )
        )
    }

    fun read(luminance: ByteArray, rowStride: Int, width: Int, height: Int): String? {
        val rows = luminance.size / rowStride
        // The last row of a camera image may be shorter than the row stride.
        val source = if (rows >= height) {
            PlanarYUVLuminanceSource(luminance, rowStride, rows, 0, 0, width, height, false)
        } else {
            PlanarYUVLuminanceSource(
                luminance.copyOf(rowStride * height), rowStride, height, 0, 0, width, height, false,
            )
        }
        return try {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: NotFoundException) {
            null
        } finally {
            reader.reset()
        }
    }
}
