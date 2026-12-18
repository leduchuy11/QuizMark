package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlin.math.roundToInt

/**
 * Đọc phần thông tin đầu phiếu (SBD, Mã đề, Họ tên) 100% offline bằng Google ML Kit Text Recognition
 * cho các phiếu không thiết kế lưới tô 0-9 mà ghi/in chữ trực tiếp.
 */
object OfflineHeaderOcrReader {
    private const val TAG = "OfflineHeaderOcrReader"

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun readHeader(bitmap: Bitmap): OfflineHeaderOcrResult {
        if (bitmap.width <= 0 || bitmap.height <= 0) return OfflineHeaderOcrResult()

        // Quét trước 52% phần đầu ảnh để nhanh và tránh nhiễu từ hàng chữ A B C D ở dưới
        val headerHeight = (bitmap.height * 0.52f).roundToInt().coerceIn(1, bitmap.height)
        val headerCrop = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, headerHeight)
        val firstPass = try {
            runOcrOnBitmap(headerCrop)
        } finally {
            if (headerCrop !== bitmap) headerCrop.recycle()
        }

        if (!firstPass.sbd.isNullOrBlank() && !firstPass.examCode.isNullOrBlank()) {
            return firstPass
        }

        // Nếu phiếu in SBD/Mã đề ở nửa dưới (hiếm) → quét toàn ảnh để chắc chắn không bỏ sót
        val fullPass = runOcrOnBitmap(bitmap)
        return OfflineHeaderOcrResult(
            sbd = firstPass.sbd ?: fullPass.sbd,
            examCode = firstPass.examCode ?: fullPass.examCode,
            studentName = firstPass.studentName ?: fullPass.studentName
        )
    }

    private suspend fun runOcrOnBitmap(bitmap: Bitmap): OfflineHeaderOcrResult {
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val visionText = recognizer.process(image).await()
            val lines = ArrayList<String>()
            for (block in visionText.textBlocks) {
                for (line in block.lines) {
                    val t = line.text.trim()
                    if (t.isNotEmpty()) lines.add(t)
                }
            }
            OfflineHeaderOcrParser.parse(lines)
        } catch (e: Exception) {
            Log.w(TAG, "ML Kit offline OCR failed", e)
            OfflineHeaderOcrResult()
        }
    }
}
