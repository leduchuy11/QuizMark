package com.example.quizmark.data.model

import com.example.quizmark.util.scanner.BubbleState
import com.example.quizmark.util.scanner.ExamProcessorFactory

const val AI_TEMPLATE_ID = 6
const val AI_GALLERY_MAX_ITEMS = 50
const val AI_SHEET_STYLE_BUBBLE_GRID = "bubble_grid"
const val AI_SHEET_STYLE_FREEFORM = "freeform_text"

/**
 * Kiểm tra mẫu phiếu được hỗ trợ chấm trong app:
 * - Mẫu 1..5: Quét offline bằng OpenCV 4 góc + ngưỡng 50%
 * - Mẫu 6: Chấm 100% offline bằng YOLO11n Layout + OpenCV Grid + BubbleNet ONNX + ML Kit OCR
 */
fun isSupportedGradingTemplate(templateId: Int): Boolean =
    ExamProcessorFactory.supports(templateId) || templateId == AI_TEMPLATE_ID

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
