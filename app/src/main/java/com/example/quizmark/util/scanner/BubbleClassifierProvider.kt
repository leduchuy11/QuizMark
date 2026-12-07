package com.example.quizmark.util.scanner

import android.content.Context
import android.util.Log

/**
 * Quản lý nạp lười (Lazy Load) model ONNX phân loại ô tô 3 lớp (empty / filled / erased).
 * Chỉ dùng riêng cho đề số 6 (templateId = 6 - Phiếu chấm AI); 5 mẫu chuẩn 1..5 không gọi vào đây.
 */
object BubbleClassifierProvider {
    private const val TAG = "BubbleClassifier"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var isOpenCvReady: Boolean = false

    @Volatile
    private var model: OnnxBubbleClassifier? = null

    @Volatile
    private var loadAttempted: Boolean = false

    /** Chỉ lưu ngữ cảnh & trạng thái OpenCV lúc mở app; KHÔNG nạp ONNX khi chưa dùng mẫu 6. */
    fun init(context: Context, openCvReady: Boolean) {
        appContext = context.applicationContext
        isOpenCvReady = openCvReady
    }

    /**
     * Nạp lười (Lazy Load) model ONNX lần đầu tiên khi người dùng chấm đề số 6.
     */
    @Synchronized
    fun onnxForAiTemplate(): OnnxBubbleClassifier? {
        val existing = model
        if (existing != null) {
            return existing.takeIf { it.isAvailable }
        }
        if (loadAttempted || !isOpenCvReady) return null
        val ctx = appContext ?: return null

        loadAttempted = true
        return try {
            val loaded = OnnxBubbleClassifier.load(ctx)
            model = loaded
            Log.i(TAG, "Bubble classifier ONNX loaded lazily for template 6")
            loaded
        } catch (e: Exception) {
            Log.e(TAG, "Could not load bubble ONNX model for template 6; falling back to Gemini", e)
            null
        }
    }
}
