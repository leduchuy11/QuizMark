package com.example.quizmark.data.model

import com.example.quizmark.util.scanner.ExamProcessorFactory

const val AI_TEMPLATE_ID = 6
const val AI_GALLERY_MAX_ITEMS = 10

/**
 * Kiểm tra mẫu phiếu được hỗ trợ chấm trong app:
 * - Mẫu 1..5: Quét offline bằng OpenCV + ONNX
 * - Mẫu 6: Chấm bằng Gemini AI qua AWS Lambda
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

data class AiGradeResponse(
    val modelUsed: String? = null,
    val sbd: String? = null,
    val studentName: String? = null,
    val examCode: String? = null,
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
