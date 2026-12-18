package com.example.quizmark.util.scanner

import android.content.Context
import android.util.Log

/**
 * Quản lý nạp lười (Lazy Load) các model AI offline cho đề số 6 (templateId = 6):
 * - OnnxBubbleClassifier (bubble_classifier_v2.onnx hoặc fallback v1)
 * - OfflineLayoutDetector (omr_layout_v1.onnx - YOLO11n qua ONNX Runtime)
 *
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

    @Volatile
    private var layoutDetector: OfflineLayoutDetector? = null

    @Volatile
    private var layoutLoadAttempted: Boolean = false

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
            Log.e(TAG, "Could not load bubble ONNX model for template 6", e)
            null
        }
    }

    /**
     * Nạp lười model YOLO11n định vị 4 vùng phiếu (omr_layout_v1.onnx) bằng ONNX Runtime.
     * Trả về null nhẹ nhàng nếu người dùng chưa chép omr_layout_v1.onnx vào assets/models/
     * (khi đó app tự chuyển sang chế độ OpenCV Auto-Grid fallback).
     */
    @Synchronized
    fun layoutDetectorForAiTemplate(): OfflineLayoutDetector? {
        val existing = layoutDetector
        if (existing != null) return existing
        if (layoutLoadAttempted) return null
        val ctx = appContext ?: return null

        layoutLoadAttempted = true
        return try {
            val loaded = OfflineLayoutDetector.loadIfPresent(ctx)
            layoutDetector = loaded
            if (loaded != null) {
                Log.i(TAG, "YOLO layout detector ONNX loaded lazily for template 6")
            } else {
                Log.i(TAG, "omr_layout_v1.onnx not bundled yet; template 6 will use OpenCV Auto-Grid fallback")
            }
            loaded
        } catch (e: Exception) {
            Log.w(TAG, "Could not load omr_layout_v1.onnx; using OpenCV Auto-Grid fallback", e)
            null
        }
    }
}
