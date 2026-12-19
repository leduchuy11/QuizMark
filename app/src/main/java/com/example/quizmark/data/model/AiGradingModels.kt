package com.example.quizmark.data.model

import com.example.quizmark.util.scanner.BubbleState
import com.example.quizmark.util.scanner.ExamProcessorFactory

const val AI_TEMPLATE_ID = 6
const val AI_GALLERY_MAX_ITEMS = 10
const val AI_SHEET_STYLE_BUBBLE_GRID = "bubble_grid"
const val AI_SHEET_STYLE_FREEFORM = "freeform_text"

/**
 * Kiểm tra mẫu phiếu được hỗ trợ chấm trong app:
 * - Mẫu 1..5: Quét offline bằng OpenCV 4 góc + ngưỡng 50%
 * - Mẫu 6: Chấm Hybrid bằng API Gemini/Groq (AWS Lambda) kết hợp OpenCV chuẩn hóa sáng + BubbleNet v2 ONNX
 */
fun isSupportedGradingTemplate(templateId: Int): Boolean =
    ExamProcessorFactory.supports(templateId) || templateId == AI_TEMPLATE_ID

/**
 * Kiểm tra độ dài mã đề theo loại phiếu:
 * - Mẫu 1 (THPT 2025): đúng 4 chữ số
 * - Mẫu 2..5 (cố định): đúng 3 chữ số
 * - Mẫu 6 (Phiếu khác - AI): linh hoạt 1..6 chữ số (vd: 01, 102, 0001, 123456)
 */
fun isValidExamCodeForTemplate(templateId: Int, rawCode: String): Boolean {
    val trimmed = rawCode.trim()
    if (trimmed.isEmpty() || !trimmed.all { it.isDigit() }) return false
    return when (templateId) {
        1 -> trimmed.length == 4
        AI_TEMPLATE_ID -> trimmed.length in 1..6
        else -> trimmed.length == 3
    }
}

data class AiGradeRequest(
    val exam: AiExamPayload,
    val imageBase64: String,
    val mimeType: String = "image/jpeg"
)

data class AiExamPayload(
    val name: String,
    val questionCount: Int,
    val codes: List<AiExamCodePayload>
)

data class AiExamCodePayload(
    val code: String,
    val answers: Map<String, String>
)

data class AiAnswerBlock(
    val startQuestion: Int = 0,
    val endQuestion: Int = 0,
    val box2d: List<Int>? = emptyList() // [ymin, xmin, ymax, xmax] theo thang chuẩn hóa 0..1000
)

data class AiGradeResponse(
    val modelUsed: String? = null,
    val sbd: String? = null,
    val studentName: String? = null,
    val examCode: String? = null,
    val sheetStyle: String? = null,
    val answerBlocks: List<AiAnswerBlock>? = emptyList(),
    val answers: List<AiQuestionEvaluation>? = emptyList()
)

data class AiQuestionEvaluation(
    val questionNumber: Int = 0,
    val selectedAnswer: String? = null,
    val correctAnswer: String? = null,
    val isCorrect: Boolean = false,
    val isError: Boolean = false
)

data class AiErrorPayload(
    val message: String? = null
)

data class DetectedAiBubble(
    val questionNumber: Int,
    val choice: String, // "A", "B", "C", "D"
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val state: BubbleState
)

data class AiExtractedQuestion(
    val questionNumber: Int,
    val selectedAnswer: String?,
    val isError: Boolean,
    val bubbles: List<DetectedAiBubble>
)
