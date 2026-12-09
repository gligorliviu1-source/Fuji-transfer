package dev.fujitransfer.feature

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.fujitransfer.core.protocol.metadata.FujiMakerNoteParser

internal object OrientedBitmapDecoder {
    fun decode(bytes: ByteArray, fallbackOrientation: Int = 1): ImageBitmap? {
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val embedded = FujiMakerNoteParser.parseExifOrientation(bytes)
        val orientation = if (embedded != 1) embedded else fallbackOrientation
        val oriented = applyOrientation(raw, orientation)
        if (oriented !== raw) raw.recycle()
        return oriented.asImageBitmap()
    }

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            5 -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            6 -> matrix.setRotate(90f)
            7 -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            8 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
