package org.fedorahosted.freeotp.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

@Singleton
class ImageUtil @Inject constructor(@param:ApplicationContext val context: Context) {

    suspend fun saveImageUriToFile(uri: Uri): Uri = withContext(Dispatchers.IO) {
        val bitmap = decodeUriToBitmap(uri)
        saveBitmapToFile(bitmap)
    }

    suspend fun decodeBitmapForQrScan(uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        decodeUriToBitmapInternal(
            uri = uri,
            svgSizePx = SvgUtil.MAX_RENDER_SIZE_PX,
            maxRasterDimensionPx = MAX_QR_SCAN_DIMENSION_PX,
            maxHeaderDimensionPx = MAX_IMAGE_HEADER_DIMENSION_PX,
            preferredConfig = Bitmap.Config.ARGB_8888,
            disableDensityScaling = true,
            sampleSizeCalculator = { w, h -> calculateQrInSampleSize(w, h) },
        )
    }

    private fun saveBitmapToFile(bitmap: Bitmap): Uri {
        val outputFile = File(context.filesDir, "image_${UUID.randomUUID()}.png")

        outputFile.outputStream().use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IOException("Failed to compress bitmap to PNG")
            }
        }

        return outputFile.toUri()
    }

    @Throws(IOException::class)
    private fun decodeUriToBitmap(uri: Uri): Bitmap {
        return decodeUriToBitmapInternal(
            uri = uri,
            svgSizePx = MAX_SAVED_ICON_PX,
            maxRasterDimensionPx = MAX_SAVED_ICON_PX,
            maxHeaderDimensionPx = null,
            preferredConfig = null,
            disableDensityScaling = false,
            sampleSizeCalculator = { w, h ->
                calculateInSampleSize(
                    width = w,
                    height = h,
                    reqWidth = MAX_SAVED_ICON_PX,
                    reqHeight = MAX_SAVED_ICON_PX,
                )
            },
        )
    }

    @Throws(IOException::class)
    private fun decodeUriToBitmapInternal(
        uri: Uri,
        svgSizePx: Int,
        maxRasterDimensionPx: Int,
        maxHeaderDimensionPx: Int?,
        preferredConfig: Bitmap.Config?,
        disableDensityScaling: Boolean,
        sampleSizeCalculator: (Int, Int) -> Int,
    ): Bitmap {
        val mimeType = context.contentResolver.getType(uri)?.lowercase(Locale.ROOT)
        val pathLower = uri.lastPathSegment?.lowercase(Locale.ROOT).orEmpty()
        val isExplicitSvg = mimeType == "image/svg+xml" ||
            pathLower.endsWith(".svg") ||
            pathLower.endsWith(".svgz")

        if (isExplicitSvg) {
            openStreamOrThrow(uri).use { stream ->
                return SvgUtil.renderSvgToBitmap(
                    source = stream,
                    requestedWidth = svgSizePx,
                    requestedHeight = svgSizePx,
                )
            }
        }

        // Sniff stream first in case a file provider returns application/octet-stream for an .svg
        val sniffedSvg = openStreamOrThrow(uri).use { raw ->
            val buffered = BufferedInputStream(raw, 16 * 1024)
            if (SvgUtil.looksLikeSvg(buffered)) {
                SvgUtil.renderSvgToBitmap(
                    source = buffered,
                    requestedWidth = svgSizePx,
                    requestedHeight = svgSizePx,
                )
            } else {
                null
            }
        }
        if (sniffedSvg != null) {
            return sniffedSvg
        }

        // Two-pass raster decode with downsampling so large images never exhaust memory
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStreamOrThrow(uri).use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        if (
            boundsOpts.outWidth <= 0 ||
            boundsOpts.outHeight <= 0 ||
            (maxHeaderDimensionPx != null &&
                (boundsOpts.outWidth > maxHeaderDimensionPx || boundsOpts.outHeight > maxHeaderDimensionPx))
        ) {
            throw IOException("Unsupported or corrupt image at $uri")
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeCalculator(boundsOpts.outWidth, boundsOpts.outHeight)
            if (preferredConfig != null) {
                inPreferredConfig = preferredConfig
            }
            if (disableDensityScaling) {
                inScaled = false
            }
        }
        val decoded = openStreamOrThrow(uri).use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: throw IOException("Failed to decode raster image at $uri")

        val scaled = scaleDownIfNeeded(decoded, maxRasterDimensionPx)
        if (scaled !== decoded) {
            decoded.recycle()
        }
        return scaled
    }

    @Throws(IOException::class)
    private fun openStreamOrThrow(uri: Uri) =
        context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open input stream for $uri")

    private fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val largestSide = max(bitmap.width, bitmap.height)
        if (largestSide <= maxDimension) {
            return bitmap
        }
        val scale = maxDimension.toFloat() / largestSide.toFloat()
        val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    companion object {
        internal const val MAX_SAVED_ICON_PX = 512
        internal const val MAX_QR_SCAN_DIMENSION_PX = 3200
        internal const val MAX_QR_SCAN_RAW_PIXELS = 6_000_000L
        private const val MAX_IMAGE_HEADER_DIMENSION_PX = 32_768

        @VisibleForTesting
        internal fun calculateQrInSampleSize(
            width: Int,
            height: Int,
            maxDimension: Int = MAX_QR_SCAN_DIMENSION_PX,
            maxPixels: Long = MAX_QR_SCAN_RAW_PIXELS,
        ): Int {
            var sample = 1
            while (
                (width / sample) > maxDimension * 2 ||
                (height / sample) > maxDimension * 2 ||
                (width / sample).toLong() * (height / sample).toLong() > maxPixels
            ) {
                sample *= 2
            }
            return sample
        }
    }
}
