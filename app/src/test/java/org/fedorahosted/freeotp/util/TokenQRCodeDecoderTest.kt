package org.fedorahosted.freeotp.util

import androidx.camera.core.ImageProxy
import com.google.common.truth.Truth.assertThat
import io.github.kamilkrzywanski.barleader.BarcodeReader
import io.github.kamilkrzywanski.barleader.ReadOptions
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TokenQRCodeDecoderTest {

    private val sampleUriA =
        "otpauth://totp/GitHub:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub"
    private val sampleUriB =
        "otpauth://hotp/Example:bob@example.com?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&counter=7"

    @Test
    fun decodesTightStrideFrameAndPreservesPlaneBufferPosition() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())
        val width = 240
        val height = 240
        val tightY = renderQrLuminance(sampleUriA, width, height)

        // Offset the valid Y-plane window inside a larger ByteBuffer to verify position preservation
        val prefixOffset = 19
        val backing = ByteArray(prefixOffset + tightY.size)
        System.arraycopy(tightY, 0, backing, prefixOffset, tightY.size)
        val buffer = ByteBuffer.wrap(backing).apply { position(prefixOffset) }

        val proxy = fakeImageProxy(
            width = width,
            height = height,
            planes = arrayOf(fakePlaneProxy(buffer = buffer, rowStride = width, pixelStride = 1)),
        )

        assertThat(decoder.parseQRCode(proxy)).isEqualTo(sampleUriA)
        assertThat(buffer.position()).isEqualTo(prefixOffset)
        // Re-reading the same ImageProxy still succeeds because the original buffer cursor is intact
        assertThat(decoder.parseQRCode(proxy)).isEqualTo(sampleUriA)
    }

    @Test
    fun decodesPaddedRowStrideWhenFinalRowOmitsTrailingPadding() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())
        val width = 240
        val height = 240
        val rowStride = 320 // > width (hardware-aligned camera stride)
        val tightY = renderQrLuminance(sampleUriA, width, height)

        // Exact Android YUV_420_888 layout where final row omits trailing (rowStride - width) padding:
        // ySize == (height - 1) * rowStride + width < height * rowStride
        val exactHardwareSize = (height - 1) * rowStride + width
        val padded = ByteArray(exactHardwareSize) { idx ->
            // Fill right-edge stride padding with alternating 0x00 / 0xFF noise
            if (idx % 2 == 0) 0x00.toByte() else 0xFF.toByte()
        }
        for (row in 0 until height) {
            System.arraycopy(tightY, row * width, padded, row * rowStride, width)
        }

        val proxy = fakeImageProxy(
            width = width,
            height = height,
            planes = arrayOf(
                fakePlaneProxy(
                    buffer = ByteBuffer.wrap(padded),
                    rowStride = rowStride,
                    pixelStride = 1,
                )
            ),
        )

        assertThat(decoder.parseQRCode(proxy)).isEqualTo(sampleUriA)
    }

    @Test
    fun decodesInterleavedPixelStrideAndHandlesResolutionChanges() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())

        // 1. Larger interleaved frame (320x320, pixelStride = 2, rowStride = 672, last row unpadded)
        val largeSize = 320
        val largePixelStride = 2
        val largeRowStride = 672
        val largeTight = renderQrLuminance(sampleUriA, largeSize, largeSize)
        val largeBufferLen = (largeSize - 1) * largeRowStride + (largeSize - 1) * largePixelStride + 1
        val largeInterleaved = ByteArray(largeBufferLen) { 0x55.toByte() }
        for (row in 0 until largeSize) {
            for (col in 0 until largeSize) {
                largeInterleaved[row * largeRowStride + col * largePixelStride] =
                    largeTight[row * largeSize + col]
            }
        }
        val largeProxy = fakeImageProxy(
            width = largeSize,
            height = largeSize,
            planes = arrayOf(
                fakePlaneProxy(
                    buffer = ByteBuffer.wrap(largeInterleaved),
                    rowStride = largeRowStride,
                    pixelStride = largePixelStride,
                )
            ),
        )
        assertThat(decoder.parseQRCode(largeProxy)).isEqualTo(sampleUriA)

        // 2. Smaller padded frame (200x200, rowStride = 256) reusing the same singleton decoder
        val smallSize = 200
        val smallRowStride = 256
        val smallTight = renderQrLuminance(sampleUriB, smallSize, smallSize)
        val smallPadded = ByteArray((smallSize - 1) * smallRowStride + smallSize)
        for (row in 0 until smallSize) {
            System.arraycopy(smallTight, row * smallSize, smallPadded, row * smallRowStride, smallSize)
        }
        val smallProxy = fakeImageProxy(
            width = smallSize,
            height = smallSize,
            planes = arrayOf(
                fakePlaneProxy(
                    buffer = ByteBuffer.wrap(smallPadded),
                    rowStride = smallRowStride,
                    pixelStride = 1,
                )
            ),
        )
        assertThat(decoder.parseQRCode(smallProxy)).isEqualTo(sampleUriB)
    }

    @Test
    fun returnsNullSafelyForEmptyBlankOrMalformedFrames() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())

        // Empty planes
        assertThat(decoder.parseQRCode(fakeImageProxy(240, 240, emptyArray()))).isNull()

        // Non-positive dimensions or strides
        val dummyPlane = fakePlaneProxy(ByteBuffer.allocate(1024), rowStride = 240, pixelStride = 1)
        assertThat(decoder.parseQRCode(fakeImageProxy(0, 240, arrayOf(dummyPlane)))).isNull()
        assertThat(decoder.parseQRCode(fakeImageProxy(240, -1, arrayOf(dummyPlane)))).isNull()
        assertThat(
            decoder.parseQRCode(
                fakeImageProxy(
                    240,
                    240,
                    arrayOf(fakePlaneProxy(ByteBuffer.allocate(1024), rowStride = 0, pixelStride = 1)),
                )
            )
        ).isNull()

        // rowStride smaller than width
        assertThat(
            decoder.parseQRCode(
                fakeImageProxy(
                    240,
                    240,
                    arrayOf(fakePlaneProxy(ByteBuffer.allocate(240 * 240), rowStride = 200, pixelStride = 1)),
                )
            )
        ).isNull()

        // Truncated buffer (1 byte short of minRequiredBytes)
        val width = 120
        val height = 120
        val rowStride = 160
        val minRequired = (height - 1) * rowStride + width
        assertThat(
            decoder.parseQRCode(
                fakeImageProxy(
                    width,
                    height,
                    arrayOf(
                        fakePlaneProxy(
                            buffer = ByteBuffer.allocate(minRequired - 1),
                            rowStride = rowStride,
                            pixelStride = 1,
                        )
                    ),
                )
            )
        ).isNull()

        // Blank white frame (NotFoundException path)
        val blankWhite = ByteArray(width * height) { 0xFF.toByte() }
        assertThat(
            decoder.parseQRCode(
                fakeImageProxy(
                    width,
                    height,
                    arrayOf(fakePlaneProxy(ByteBuffer.wrap(blankWhite), rowStride = width, pixelStride = 1)),
                )
            )
        ).isNull()
    }

    @Test
    fun enforcesMutualExclusionAcrossFourThreadPoolDuringBufferReallocations() {
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        val reader = BarcodeReader()
        val instrumented: (ByteArray, Int, Int) -> String? = { luminance, width, height ->
            val active = inFlight.incrementAndGet()
            maxConcurrent.accumulateAndGet(active, ::maxOf)
            try {
                Thread.yield()
                // Fails the test if another thread rewrote the shared buffer while this decode ran.
                val snapshot = luminance.copyOf()
                val text = reader.read(luminance, width, height, ReadOptions.quick()).firstOrNull()?.text()
                check(snapshot.contentEquals(luminance)) { "luminance buffer changed during decode" }
                text
            } finally {
                inFlight.decrementAndGet()
            }
        }

        val decoder = TokenQRCodeDecoder(instrumented)
        val frameA = buildPaddedFrameBytes(sampleUriA, size = 200, rowStride = 256)
        val frameB = buildPaddedFrameBytes(sampleUriB, size = 300, rowStride = 384)

        val pool = Executors.newFixedThreadPool(4)
        val startGate = CountDownLatch(1)
        try {
            val tasks = (0 until 60).map { idx ->
                Callable {
                    startGate.await(5, TimeUnit.SECONDS)
                    if (idx % 2 == 0) {
                        val proxy = fakeImageProxy(
                            width = 200,
                            height = 200,
                            planes = arrayOf(
                                fakePlaneProxy(ByteBuffer.wrap(frameA), rowStride = 256, pixelStride = 1)
                            ),
                        )
                        decoder.parseQRCode(proxy) to sampleUriA
                    } else {
                        val proxy = fakeImageProxy(
                            width = 300,
                            height = 300,
                            planes = arrayOf(
                                fakePlaneProxy(ByteBuffer.wrap(frameB), rowStride = 384, pixelStride = 1)
                            ),
                        )
                        decoder.parseQRCode(proxy) to sampleUriB
                    }
                }
            }
            val futures = tasks.map(pool::submit)
            startGate.countDown()

            for (future in futures) {
                val (decoded, expected) = future.get(15, TimeUnit.SECONDS)
                assertThat(decoded).isEqualTo(expected)
            }
            assertThat(maxConcurrent.get()).isEqualTo(1)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun parseQRCodeFromArgb_decodesStandardBlackOnWhiteQrImage() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())
        val size = 320
        val argb = renderQrArgb(sampleUriA, size, size, foreground = 0xFF000000.toInt(), background = 0xFFFFFFFF.toInt())

        assertThat(decoder.parseQRCodeFromArgb(size, size, argb)).isEqualTo(sampleUriA)
    }

    @Test
    fun parseQRCodeFromArgb_decodesBlackOnTransparentPngQrImage() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())
        val size = 320
        val argb = renderQrArgb(sampleUriA, size, size, foreground = 0xFF000000.toInt(), background = 0x00000000)

        assertThat(decoder.parseQRCodeFromArgb(size, size, argb)).isEqualTo(sampleUriA)
    }

    @Test
    fun parseQRCodeFromArgb_decodesWhiteOnTransparentPngQrImage() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())
        val size = 320
        val argb = renderQrArgb(sampleUriB, size, size, foreground = 0xFFFFFFFF.toInt(), background = 0x00000000)

        assertThat(decoder.parseQRCodeFromArgb(size, size, argb)).isEqualTo(sampleUriB)
    }

    @Test
    fun parseQRCodeFromArgb_decodesInvertedDarkModeQrWithUtf8Payload() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())
        val utf8Uri = "otpauth://totp/Caf%C3%A9%20Br%C3%BBl%C3%A9e:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Caf%C3%A9"
        val size = 320
        val argb = renderQrArgb(utf8Uri, size, size, foreground = 0xFFF0F0F0.toInt(), background = 0xFF1A1A1A.toInt())

        assertThat(decoder.parseQRCodeFromArgb(size, size, argb)).isEqualTo(utf8Uri)
    }

    @Test
    fun parseQRCodeFromArgb_decodesSmallQrEmbeddedInTallClutteredScreenshot() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())
        val width = 1080
        val height = 2200
        val argb = IntArray(width * height) { 0xFF121212.toInt() }

        // Top app bar / status bar and simulated dense UI stripes
        for (y in 0 until 260) {
            val color = if ((y / 12) % 2 == 0) 0xFFEAEAEA.toInt() else 0xFF2B2B2B.toInt()
            for (x in 0 until width) {
                argb[y * width + x] = color
            }
        }
        // Bottom action bar UI chrome
        for (y in 1960 until height) {
            val color = if ((y / 10) % 2 == 0) 0xFFDADADA.toInt() else 0xFF1F1F1F.toInt()
            for (x in 0 until width) {
                argb[y * width + x] = color
            }
        }

        // Embed a 240x240 inverted QR code in the lower portion (overlapping bottom 60% crop window)
        val qrSize = 240
        val qr = renderQrArgb(sampleUriA, qrSize, qrSize, foreground = 0xFFF5F5F5.toInt(), background = 0xFF1E1E1E.toInt())
        val offsetX = (width - qrSize) / 2
        val offsetY = 1480
        for (row in 0 until qrSize) {
            System.arraycopy(qr, row * qrSize, argb, (offsetY + row) * width + offsetX, qrSize)
        }

        assertThat(decoder.parseQRCodeFromArgb(width, height, argb)).isEqualTo(sampleUriA)
    }

    @Test
    fun parseQRCodeFromArgb_returnsNullSafelyForNonQrAndInvalidInputs() {
        val decoder = TokenQRCodeDecoder(BarcodeReader())

        assertThat(decoder.parseQRCodeFromArgb(0, 100, IntArray(100))).isNull()
        assertThat(decoder.parseQRCodeFromArgb(100, 0, IntArray(100))).isNull()
        assertThat(decoder.parseQRCodeFromArgb(100, 100, IntArray(50))).isNull()

        val solidWhite = IntArray(240 * 240) { 0xFFFFFFFF.toInt() }
        assertThat(decoder.parseQRCodeFromArgb(240, 240, solidWhite)).isNull()
    }

    @Test
    fun calculateQrInSampleSize_preservesNativePhoneScreenshotsAndDownsamplesHugePhotos() {
        assertThat(ImageUtil.calculateQrInSampleSize(500, 500)).isEqualTo(1)
        assertThat(ImageUtil.calculateQrInSampleSize(1080, 2400)).isEqualTo(1)
        assertThat(ImageUtil.calculateQrInSampleSize(1440, 3200)).isEqualTo(1)
        assertThat(ImageUtil.calculateQrInSampleSize(3840, 2160)).isEqualTo(2)
        assertThat(ImageUtil.calculateQrInSampleSize(8000, 6000)).isEqualTo(4)
        assertThat(ImageUtil.calculateQrInSampleSize(12000, 9000)).isEqualTo(8)
    }

    private fun renderQrArgb(
        contents: String,
        width: Int,
        height: Int,
        foreground: Int,
        background: Int,
    ): IntArray {
        val dark = renderQrCode(contents, width, height)
        return IntArray(width * height) { if (dark[it]) foreground else background }
    }

    private fun buildPaddedFrameBytes(contents: String, size: Int, rowStride: Int): ByteArray {
        val tight = renderQrLuminance(contents, size, size)
        val padded = ByteArray((size - 1) * rowStride + size) { 0xFF.toByte() }
        for (row in 0 until size) {
            System.arraycopy(tight, row * size, padded, row * rowStride, size)
        }
        return padded
    }

    private fun renderQrLuminance(contents: String, width: Int, height: Int): ByteArray {
        val dark = renderQrCode(contents, width, height)
        return ByteArray(width * height) { if (dark[it]) 0x00.toByte() else 0xFF.toByte() }
    }

    private fun fakePlaneProxy(
        buffer: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
    ): ImageProxy.PlaneProxy {
        return Proxy.newProxyInstance(
            ImageProxy.PlaneProxy::class.java.classLoader,
            arrayOf(ImageProxy.PlaneProxy::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getBuffer" -> buffer
                "getRowStride" -> rowStride
                "getPixelStride" -> pixelStride
                else -> throw UnsupportedOperationException("Unexpected PlaneProxy call: ${method.name}")
            }
        } as ImageProxy.PlaneProxy
    }

    private fun fakeImageProxy(
        width: Int,
        height: Int,
        planes: Array<ImageProxy.PlaneProxy>,
    ): ImageProxy {
        return Proxy.newProxyInstance(
            ImageProxy::class.java.classLoader,
            arrayOf(ImageProxy::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getWidth" -> width
                "getHeight" -> height
                "getPlanes" -> planes
                "close" -> Unit
                else -> throw UnsupportedOperationException("Unexpected ImageProxy call: ${method.name}")
            }
        } as ImageProxy
    }
}
