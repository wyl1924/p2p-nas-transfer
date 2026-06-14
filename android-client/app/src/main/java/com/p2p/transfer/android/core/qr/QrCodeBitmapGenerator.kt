package com.p2p.transfer.android.core.qr

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

object QrCodeBitmapGenerator {
  fun render(
    value: String,
    sizePx: Int = 720,
    darkColor: Int = Color.parseColor("#4E3821"),
    lightColor: Int = Color.WHITE,
  ): Bitmap {
    require(value.isNotBlank()) { "QR content cannot be blank" }
    require(sizePx > 0) { "sizePx must be positive" }

    val hints = hashMapOf(
      EncodeHintType.MARGIN to 1,
      EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
      EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    val bitMatrix = MultiFormatWriter().encode(
      value,
      BarcodeFormat.QR_CODE,
      sizePx,
      sizePx,
      hints,
    )

    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    for (x in 0 until sizePx) {
      for (y in 0 until sizePx) {
        bitmap.setPixel(x, y, if (bitMatrix.get(x, y)) darkColor else lightColor)
      }
    }

    return bitmap
  }
}
