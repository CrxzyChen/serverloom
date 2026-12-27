package dev.serverloom.android

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanQrTest {
    @Test
    fun readsLandscapeAndPortraitLuminanceWithoutNetworkOrCamera() {
        val codec = Base64.getUrlEncoder().withoutPadding()
        val key = codec.encodeToString(ByteArray(51) { it.toByte() })
        val token = codec.encodeToString(ByteArray(32) { (60 + it).toByte() })
        val offer = "nodetern-migration-v1:192.168.1.10:52430:$key:$token"
        val w = 640
        val h = 480
        val matrix = QRCodeWriter().encode(offer, BarcodeFormat.QR_CODE, w, h)
        val luma = ByteArray(w * h) { if (matrix[it % w, it / w]) 8 else 225.toByte() }
        val rotated = ByteArray(w * h) { luma[(h - 1 - it % h) * w + it / h] }
        assertEquals(offer, decodeMigrationQr(luma, w, h))
        assertEquals(offer, decodeMigrationQr(rotated, h, w))
        assertNull(decodeMigrationQr(ByteArray(w * h), w, h))
    }
}
