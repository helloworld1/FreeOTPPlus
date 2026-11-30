package org.fedorahosted.freeotp.util

import androidx.annotation.VisibleForTesting
import androidx.camera.core.ImageProxy
import io.github.kamilkrzywanski.barleader.BarcodeReader
import io.github.kamilkrzywanski.barleader.ReadOptions
import io.github.kamilkrzywanski.barleader.Symbology
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TokenQRCodeDecoder @VisibleForTesting internal constructor(
    private val decodeLuminance: (luminance: ByteArray, width: Int, height: Int) -> String?,
) {
    @Inject
    constructor(reader: BarcodeReader) : this({ luminance, width, height ->
        reader.read(luminance, width, height, QR_OPTIONS).firstOrNull()?.text()
    })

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

    companion object {
        private const val MAX_FRAME_PIXELS = 64L * 1024L * 1024L

        // quick() with two attempts: a camera stream is mostly frames without a code and the
        // next frame is a few ms away, so a frame costs about what ZXing's single pass did
        // (2.3 ms vs 1.7 ms on a frame without a code), while reading as much as quick() does.
        private val QR_OPTIONS: ReadOptions =
            ReadOptions.quick().maxAttempts(2).symbologies(Symbology.QR_CODE)
    }
}
