package org.fedorahosted.freeotp.util

import androidx.annotation.VisibleForTesting
import androidx.camera.core.ImageProxy
import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.FormatException
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.Reader
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TokenQRCodeDecoder @VisibleForTesting internal constructor(
    private val qrCodeReader: Reader,
) {
    @Inject
    constructor(qrCodeReader: QRCodeReader) : this(qrCodeReader as Reader)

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

            val luminanceSource = PlanarYUVLuminanceSource(
                packed,
                width,
                height,
                0,
                0,
                width,
                height,
                false,
            )

            try {
                qrCodeReader.decode(BinaryBitmap(HybridBinarizer(luminanceSource))).text
            } catch (_: NotFoundException) {
                null
            } catch (_: ChecksumException) {
                null
            } catch (_: FormatException) {
                null
            } finally {
                qrCodeReader.reset()
            }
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
    }
}
