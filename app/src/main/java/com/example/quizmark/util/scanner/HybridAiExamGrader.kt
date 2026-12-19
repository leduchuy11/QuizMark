package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import com.example.quizmark.data.model.ClassroomModel
import com.example.quizmark.data.model.ExamModel
import com.example.quizmark.data.model.RosterModel
import com.example.quizmark.data.remote.AiGradingApiClient
import com.example.quizmark.util.AiEvaluatedSheet
import com.example.quizmark.util.AiGradingEvaluator
import com.example.quizmark.util.MissingStudentIdException
import com.example.quizmark.util.StudentIdErrorReason
import com.example.quizmark.util.requireStudentId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Bộ điều phối chấm Mẫu 6 (Phiếu khác - AI) theo kiến trúc Hybrid:
 * 1. Gọi AWS Lambda (Gemini Free Tier -> Groq qwen/qwen3.8-27b) đọc Mã đề, SBD, Họ tên & đáp án dự phòng
 *    (hỗ trợ cả đề chữ khoanh bút bi `freeform_text`).
 * 2. Chạy song song/nối tiếp OpenCV chuẩn hóa ánh sáng nền giấy + Auto-Grid + `bubble_classifier_v2.onnx`
 *    ngay trên ảnh gốc độ phân giải cao để chấm chính xác các phiếu tô ô tròn/ô vuông (kể cả bút chì nhạt
 *    khi Gemini timeout trượt sang Groq).
 * 3. Hợp nhất SBD & Mã đề + kiểm tra bắt buộc nghiêm ngặt (thiếu SBD / tô thiếu hoặc đúp cột SBD /
 *    thiếu hoặc lệch Mã đề -> báo lỗi ngay).
 */
object HybridAiExamGrader {

    suspend fun grade(
        exam: ExamModel,
        sourceBitmap: Bitmap,
        apiClient: AiGradingApiClient,
        roster: RosterModel? = null,
        classrooms: List<ClassroomModel> = emptyList()
    ): AiEvaluatedSheet {
        val aiResponse = apiClient.gradeExamSheet(exam, sourceBitmap)

        val extracted = withContext(Dispatchers.Default) {
            val classifier = BubbleClassifierProvider.onnxForAiTemplate()
            AiBubbleGridExtractor.extractHybrid(
                sourceBitmap = sourceBitmap,
                questionCount = exam.questionCount,
                geminiBlocks = aiResponse.answerBlocks,
                classifier = classifier
            )
        }

        val resolvedSbd = resolveHybridStudentId(extracted.sbdGrid, aiResponse.sbd)
        val resolvedExamCode = resolveHybridExamCode(
            examCodeGrid = extracted.examCodeGrid,
            apiExamCode = aiResponse.examCode,
            availableCodes = exam.codes.map { it.code }
        )

        val mergedResponse = aiResponse.copy(
            sbd = resolvedSbd,
            examCode = resolvedExamCode
        )

        return AiGradingEvaluator.evaluate(
            exam = exam,
            response = mergedResponse,
            roster = roster,
            classrooms = classrooms,
            onnxOverrides = extracted.questions
        )
    }

    /**
     * Ưu tiên SBD đọc từ lưới tô 0-9 (tránh lỗi Groq đọc nhầm "000" trên phiếu chụp xa);
     * nếu lưới tô 0-9 bỏ trống hoặc tô đúp cột -> báo lỗi ngay;
     * nếu phiếu không có lưới tô 0-9 -> lấy SBD từ Gemini/Groq và bắt buộc không được rỗng!
     */
    internal fun resolveHybridStudentId(
        sbdGrid: HybridDigitGridResult?,
        apiSbd: String?
    ): String {
        if (sbdGrid != null) {
            if (sbdGrid.hasDuplicateColumn) {
                throw MissingStudentIdException(StudentIdErrorReason.DUPLICATE_MARK_IN_COLUMN)
            }
            if (sbdGrid.hasBlankColumn || sbdGrid.digits.isNullOrBlank()) {
                throw MissingStudentIdException(StudentIdErrorReason.INCOMPLETE_GRID)
            }
            return requireStudentId(sbdGrid.digits)
        }
        return requireStudentId(apiSbd)
    }

    /**
     * Ưu tiên Mã đề từ lưới tô 0-9 nếu đọc đủ cột và khớp 1 mã trong đề thi;
     * ngược lại dùng Mã đề từ Gemini/Groq (sau đó `AiGradingEvaluator` sẽ kiểm tra nghiêm ngặt bằng `requireAnswerKey`).
     */
    internal fun resolveHybridExamCode(
        examCodeGrid: HybridDigitGridResult?,
        apiExamCode: String?,
        availableCodes: List<String>
    ): String? {
        val gridDigits = examCodeGrid?.digits?.trim()
        if (!gridDigits.isNullOrEmpty() && gridDigits in availableCodes) {
            return gridDigits
        }
        val cleanedApi = apiExamCode?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
        return cleanedApi ?: gridDigits
    }
}
