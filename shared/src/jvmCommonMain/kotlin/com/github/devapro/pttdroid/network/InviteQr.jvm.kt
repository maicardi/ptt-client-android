package com.github.devapro.pttdroid.network

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter

actual object InviteQr {
    actual fun encode(code: String): InviteQrMatrix? {
        if (!validInviteCode(code)) return null
        val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 0, 0)
        return InviteQrMatrix(matrix.width, List(matrix.width * matrix.height) { i -> matrix[i % matrix.width, i / matrix.width] })
    }
    actual fun decode(argb: IntArray, width: Int, height: Int): String? {
        if (width !in 1..4096 || height !in 1..4096 || argb.size != width * height) return null
        return runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, argb)))).text }
            .getOrNull()?.takeIf(::validInviteCode)
    }
}
