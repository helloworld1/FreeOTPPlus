package org.fedorahosted.freeotp.util

import io.github.kamilkrzywanski.barleader.QrCode
import io.github.kamilkrzywanski.barleader.QrErrorCorrection
import io.github.kamilkrzywanski.barleader.QrOptions

/**
 * Renders [contents] as a QR code into a [width] x [height] pixel mask, row by row, `true` for a
 * dark pixel. Laid out as ZXing's QRCodeWriter did: error correction level L, a quiet zone of four
 * modules, the largest whole number of pixels per module that fits, centred.
 */
internal fun renderQrCode(contents: String, width: Int, height: Int): BooleanArray {
    val qr = QrCode.encode(contents, QrOptions.defaults().errorCorrection(QrErrorCorrection.L))
    val modules = qr.size()
    val withQuietZone = modules + 2 * QrCode.QUIET_ZONE
    val scale = maxOf(1, minOf(width / withQuietZone, height / withQuietZone))
    val left = (width - modules * scale) / 2
    val top = (height - modules * scale) / 2
    val mask = BooleanArray(width * height)
    for (my in 0 until modules) {
        for (mx in 0 until modules) {
            if (!qr.isDark(mx, my)) continue
            for (y in top + my * scale until top + (my + 1) * scale) {
                if (y !in 0 until height) continue
                for (x in left + mx * scale until left + (mx + 1) * scale) {
                    if (x in 0 until width) mask[y * width + x] = true
                }
            }
        }
    }
    return mask
}
