package com.example.quizmark.util.scanner

import com.example.quizmark.data.model.ExamProcessor

/**
 * 5 mẫu phiếu chuẩn (1..5) chạy thuần thuật toán bắt 4 góc + cắt lưới cố định
 * + ngưỡng đậm/nhạt 50% cũ (ThresholdBubbleClassifier), KHÔNG dùng model ONNX.
 */
object ExamProcessorFactory {
    fun supports(templateId: Int): Boolean = templateId in 1..5

    fun create(templateId: Int, classifier: BubbleClassifier = ThresholdBubbleClassifier): ExamProcessor? =
        when (templateId) {
            1 -> ExamThptProcessor(classifier)
            2 -> Exam20Processor(classifier)
            3 -> Exam40Processor(classifier)
            4 -> Exam50Processor(classifier)
            5 -> Exam120Processor(classifier)
            else -> null
        }
}
