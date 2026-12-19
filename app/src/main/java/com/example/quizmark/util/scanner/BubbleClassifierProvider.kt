package com.example.quizmark.util.scanner

import android.content.Context
import android.util.Log

/**
 * Quản lý nạp lười (Lazy Load) model ONNX phân loại ô tô 3 lớp (empty / filled / erased).
 * Tự động ưu tiên `bubble_classifier_v2.onnx` (train trên ảnh chuẩn hóa sáng + bút chì nhạt + ô vuông),
 * fallback `bubble_classifier_v1.onnx` nếu chưa có v2.
 *
 * Chỉ dùng riêng cho đề số 6 (templateId = 6 - Phiếu chấm AI Hybrid);
 * 5 mẫu chuẩn 1..5 KHÔNG gọi vào đây và giữ nguyên hình học 4 góc + ngưỡng 50%.
 */
object BubbleClassifierProvider {
    private const val TAG = "BubbleClassifier"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var isOpenCvReady: Boolean = false

    @Volatile
    private var bubbleModel: OnnxBubbleClassifier? = null

    @Volatile
    private var bubbleLoadAttempted: Boolean = false

    /** Chỉ lưu ngữ cảnh & trạng thái OpenCV lúc mở app; KHÔNG nạp ONNX khi chưa dùng mẫu 6. */
    fun init(context: Context, openCvReady: Boolean) {
        appContext = context.applicationContext
        isOpenCvReady = openCvReady
    }

    /** Nạp lười model phân loại ô tô 3 lớp lần đầu khi người dùng chấm đề số 6. */
    @Synchronized
    fun onnxForAiTemplate(): OnnxBubbleClassifier? {
        val existing = bubbleModel
        if (existing != null) {
            return existing.takeIf { it.isAvailable }
        }
        if (bubbleLoadAttempted || !isOpenCvReady) return null
        val ctx = appContext ?: return null

        bubbleLoadAttempted = true
        return try {
            val loaded = OnnxBubbleClassifier.load(ctx)
            bubbleModel = loaded
            Log.i(TAG, "Bubble classifier ONNX loaded lazily for template 6 (v2=${loaded.isV2NormalizedModel})")
            loaded
        } catch (e: Exception) {
            Log.e(TAG, "Could not load bubble ONNX model for template 6; falling back to AI API answers", e)
            null
        }
    }
}
