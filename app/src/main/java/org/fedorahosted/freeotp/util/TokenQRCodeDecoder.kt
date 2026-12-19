package org.fedorahosted.freeotp.util

import android.graphics.Bitmap
import androidx.annotation.VisibleForTesting
import androidx.camera.core.ImageProxy
import io.github.kamilkrzywanski.barleader.BarcodeReader
import io.github.kamilkrzywanski.barleader.ReadOptions
import io.github.kamilkrzywanski.barleader.Symbology
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

@Singleton
class TokenQRCodeDecoder @VisibleForTesting internal constructor(
    private val decodeLuminance: (luminance: ByteArray, width: Int, height: Int) -> String?,
    private val decodeStillLuminance: (luminance: ByteArray, width: Int, height: Int) -> String? = decodeLuminance,
) {
    @Inject
    constructor(reader: BarcodeReader) : this(
        { luminance, width, height -> reader.read(luminance, width, height, QR_OPTIONS).firstOrNull()?.text() },
        { luminance, width, height -> reader.read(luminance, width, height, STILL_IMAGE_OPTIONS).firstOrNull()?.text() },
    )

    private val decodeLock = Any()
    private var luminanceBuffer = ByteArray(0)

    fun parseQRCode(image: ImageProxy): String? {
        val planes = image.planes
        if (planes.isEmpty()) {
            return null
        }
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) {
            return null
        }

        val yPlane = planes[0]
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        if (rowStride <= 0 || pixelStride <= 0) {
            return null
        }

        return synchronized(decodeLock) {
            val packed = extractTightLuminance(
                yBuffer = yPlane.buffer.duplicate(),
                width = width,
                height = height,
                rowStride = rowStride,
                pixelStride = pixelStride,
            ) ?: return@synchronized null

            decodeLuminance(packed, width, height)
        }
    }

    private fun extractTightLuminance(
        yBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): ByteArray? {
        val targetSizeLong = width.toLong() * height.toLong()
        if (targetSizeLong <= 0L || targetSizeLong > MAX_FRAME_PIXELS) {
            return null
        }
        val rowSpanBytes = (width - 1).toLong() * pixelStride.toLong() + 1L
        if (rowStride.toLong() < rowSpanBytes) {
            return null
        }
        val minRequiredBytes = (height - 1).toLong() * rowStride.toLong() + rowSpanBytes
        if (yBuffer.remaining().toLong() < minRequiredBytes) {
            return null
        }

        val targetSize = targetSizeLong.toInt()
        if (luminanceBuffer.size != targetSize) {
            luminanceBuffer = ByteArray(targetSize)
        }
        val dst = luminanceBuffer
        val basePosition = yBuffer.position()

        if (pixelStride == 1 && rowStride == width) {
            yBuffer.get(dst, 0, targetSize)
        } else if (pixelStride == 1) {
            for (row in 0 until height) {
                yBuffer.position(basePosition + row * rowStride)
                yBuffer.get(dst, row * width, width)
            }
        } else {
            var dstOffset = 0
            for (row in 0 until height) {
                var srcIndex = basePosition + row * rowStride
                for (col in 0 until width) {
                    dst[dstOffset++] = yBuffer.get(srcIndex)
                    srcIndex += pixelStride
                }
            }
        }
        return dst
    }

    fun parseQRCode(bitmap: Bitmap): String? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return null
        }
        return parseQRCodeFromRows(bitmap.width, bitmap.height) { startRow, rowCount, dstArgb ->
            bitmap.getPixels(dstArgb, 0, bitmap.width, 0, startRow, bitmap.width, rowCount)
        }
    }

    @VisibleForTesting
    internal fun parseQRCodeFromArgb(width: Int, height: Int, argbPixels: IntArray): String? {
        if (width <= 0 || height <= 0) {
            return null
        }
        val totalPixelsLong = width.toLong() * height.toLong()
        if (totalPixelsLong <= 0L || totalPixelsLong > MAX_FRAME_PIXELS || argbPixels.size.toLong() < totalPixelsLong) {
            return null
        }
        return parseQRCodeFromRows(width, height) { startRow, rowCount, dstArgb ->
            System.arraycopy(argbPixels, startRow * width, dstArgb, 0, rowCount * width)
        }
    }

    internal fun parseQRCodeFromRows(
        width: Int,
        height: Int,
        readRows: (startRow: Int, rowCount: Int, dstArgb: IntArray) -> Unit,
    ): String? {
        if (width <= 0 || height <= 0) {
            return null
        }
        val totalPixelsLong = width.toLong() * height.toLong()
        if (totalPixelsLong <= 0L || totalPixelsLong > MAX_FRAME_PIXELS) {
            return null
        }

        val stripRows = min(64, height)
        val stripArgb = IntArray(width * stripRows)
        val luminance = ByteArray(totalPixelsLong.toInt())

        val hasTransparency = fillLuminanceFromRows(
            width = width,
            height = height,
            stripRows = stripRows,
            stripArgb = stripArgb,
            luminance = luminance,
            compositeOnBlack = false,
            readRows = readRows,
        )

        decodeStillLuminance(luminance, width, height)?.let { return it }

        if (hasTransparency) {
            fillLuminanceFromRows(
                width = width,
                height = height,
                stripRows = stripRows,
                stripArgb = stripArgb,
                luminance = luminance,
                compositeOnBlack = true,
                readRows = readRows,
            )
            decodeStillLuminance(luminance, width, height)?.let { return it }
        }

        return null
    }

    private fun fillLuminanceFromRows(
        width: Int,
        height: Int,
        stripRows: Int,
        stripArgb: IntArray,
        luminance: ByteArray,
        compositeOnBlack: Boolean,
        readRows: (startRow: Int, rowCount: Int, dstArgb: IntArray) -> Unit,
    ): Boolean {
        var hasTransparency = false
        var dstIndex = 0
        var startRow = 0
        while (startRow < height) {
            val rowCount = min(stripRows, height - startRow)
            readRows(startRow, rowCount, stripArgb)
            val pixelCount = rowCount * width
            for (i in 0 until pixelCount) {
                val pixel = stripArgb[i]
                val a = (pixel ushr 24) and 0xFF
                val r = (pixel ushr 16) and 0xFF
                val g = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF
                val y = if (a == 255) {
                    (r + (g shl 1) + b) shr 2
                } else {
                    hasTransparency = true
                    if (compositeOnBlack) {
                        val rB = (r * a) / 255
                        val gB = (g * a) / 255
                        val bB = (b * a) / 255
                        (rB + (gB shl 1) + bB) shr 2
                    } else {
                        val invA = 255 - a
                        val rW = (r * a + 255 * invA) / 255
                        val gW = (g * a + 255 * invA) / 255
                        val bW = (b * a + 255 * invA) / 255
                        (rW + (gW shl 1) + bW) shr 2
                    }
                }
                luminance[dstIndex++] = y.toByte()
            }
            startRow += rowCount
        }
        return hasTransparency
    }

    companion object {
        private const val MAX_FRAME_PIXELS = 64L * 1024L * 1024L

        // quick() with two attempts: a camera stream is mostly frames without a code and the
        // next frame is a few ms away, so a frame costs about what ZXing's single pass did
        // (2.3 ms vs 1.7 ms on a frame without a code), while reading as much as quick() does.
        private val QR_OPTIONS: ReadOptions =
            ReadOptions.quick().maxAttempts(2).symbologies(Symbology.QR_CODE)

        // A picked image is read once, so it gets the full fast ladder: inverted (dark mode)
        // codes and a small code in a large screenshot are read without cropping it first.
        private val STILL_IMAGE_OPTIONS: ReadOptions =
            ReadOptions.fast().symbologies(Symbology.QR_CODE)
    }
}
