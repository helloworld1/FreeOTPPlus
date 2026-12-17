package org.fedorahosted.freeotp.util

import android.graphics.Bitmap
import androidx.annotation.VisibleForTesting
import androidx.camera.core.ImageProxy
import com.google.zxing.Binarizer
import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.DecodeHintType
import com.google.zxing.FormatException
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.Reader
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

@Singleton
class TokenQRCodeDecoder @VisibleForTesting internal constructor(
    private val qrCodeReader: Reader,
) {
    @Inject
    constructor(qrCodeReader: QRCodeReader) : this(qrCodeReader as Reader)

    private val decodeLock = Any()
    private var luminanceBuffer = ByteArray(0)
    private val stillImageDecodeHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.CHARACTER_SET to StandardCharsets.UTF_8.name(),
        DecodeHintType.TRY_HARDER to true,
    )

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

    private fun decodeStillLuminance(luminance: ByteArray, width: Int, height: Int): String? {
        val fullSource = PlanarYUVLuminanceSource(
            luminance,
            width,
            height,
            0,
            0,
            width,
            height,
            false,
        )
        tryDecodeSource(fullSource)?.let { return it }

        if (max(width, height) >= 600) {
            tryScreenshotSubRegions(fullSource, width, height)?.let { return it }
        }

        if (min(width, height) >= 700) {
            val halfW = width / 2
            val halfH = height / 2
            if (halfW > 0 && halfH > 0) {
                val halfLum = downsampleLuminance2x(luminance, width, halfW, halfH)
                val halfSource = PlanarYUVLuminanceSource(
                    halfLum,
                    halfW,
                    halfH,
                    0,
                    0,
                    halfW,
                    halfH,
                    false,
                )
                tryDecodeSource(halfSource)?.let { return it }
                if (max(halfW, halfH) >= 600) {
                    tryScreenshotSubRegions(halfSource, halfW, halfH)?.let { return it }
                }
            }
        }

        return null
    }

    private fun tryScreenshotSubRegions(source: LuminanceSource, width: Int, height: Int): String? {
        // Center 75%
        val centerW = (width * 3) / 4
        val centerH = (height * 3) / 4
        if (centerW > 0 && centerH > 0) {
            tryDecodeSource(source.crop(width / 8, height / 8, centerW, centerH))?.let { return it }
        }

        if (height > width * 12 / 10) {
            val bandH = (height * 60) / 100
            if (bandH > 0) {
                tryDecodeSource(source.crop(0, 0, width, bandH))?.let { return it }
                tryDecodeSource(source.crop(0, (height * 20) / 100, width, bandH))?.let { return it }
                tryDecodeSource(source.crop(0, (height * 40) / 100, width, bandH))?.let { return it }
            }
        } else if (width > height * 12 / 10) {
            val bandW = (width * 60) / 100
            if (bandW > 0) {
                tryDecodeSource(source.crop(0, 0, bandW, height))?.let { return it }
                tryDecodeSource(source.crop((width * 20) / 100, 0, bandW, height))?.let { return it }
                tryDecodeSource(source.crop((width * 40) / 100, 0, bandW, height))?.let { return it }
            }
        }

        return null
    }

    private fun downsampleLuminance2x(src: ByteArray, srcWidth: Int, dstWidth: Int, dstHeight: Int): ByteArray {
        val dst = ByteArray(dstWidth * dstHeight)
        for (row in 0 until dstHeight) {
            val srcRow0 = (row shl 1) * srcWidth
            val srcRow1 = srcRow0 + srcWidth
            val dstRowOffset = row * dstWidth
            for (col in 0 until dstWidth) {
                val srcCol = col shl 1
                val p00 = src[srcRow0 + srcCol].toInt() and 0xFF
                val p01 = src[srcRow0 + srcCol + 1].toInt() and 0xFF
                val p10 = src[srcRow1 + srcCol].toInt() and 0xFF
                val p11 = src[srcRow1 + srcCol + 1].toInt() and 0xFF
                dst[dstRowOffset + col] = ((p00 + p01 + p10 + p11) ushr 2).toByte()
            }
        }
        return dst
    }

    private fun tryDecodeSource(source: LuminanceSource): String? {
        decodeWithBinarizer(HybridBinarizer(source))?.let { return it }
        decodeWithBinarizer(GlobalHistogramBinarizer(source))?.let { return it }
        val inverted = source.invert()
        decodeWithBinarizer(HybridBinarizer(inverted))?.let { return it }
        return decodeWithBinarizer(GlobalHistogramBinarizer(inverted))
    }

    private fun decodeWithBinarizer(binarizer: Binarizer): String? {
        return synchronized(decodeLock) {
            try {
                qrCodeReader.decode(BinaryBitmap(binarizer), stillImageDecodeHints).text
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

    companion object {
        private const val MAX_FRAME_PIXELS = 64L * 1024L * 1024L
    }
}
