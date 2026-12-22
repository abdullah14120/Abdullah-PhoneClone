package com.abdullah.phoneclone.core.qr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

object QrCodeGenerator {

    /**
     * يولّد رمز QR أنيقاً بنقاط مستديرة ناعمة وتباين عالٍ لسرعة القراءة.
     */
    fun generate(
        content: String,
        sizePx: Int = 720,
        foregroundColor: Int = Color.parseColor("#0F172A"),
        backgroundColor: Int = Color.WHITE
    ): Bitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H,
                EncodeHintType.MARGIN to 1
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
            val matrixWidth = matrix.width
            val matrixHeight = matrix.height

            val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(backgroundColor)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = foregroundColor
                style = Paint.Style.FILL
            }

            val cellSize = sizePx.toFloat() / matrixWidth.toFloat()
            val radius = cellSize * 0.35f
            val rect = RectF()

            for (y in 0 until matrixHeight) {
                for (x in 0 until matrixWidth) {
                    if (matrix.get(x, y)) {
                        val left = x * cellSize
                        val top = y * cellSize
                        rect.set(left, top, left + cellSize, top + cellSize)
                        canvas.drawRoundRect(rect, radius, radius, paint)
                    }
                }
            }
            bitmap
        } catch (_: Exception) {
            null
        }
    }
}
