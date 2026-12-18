package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import com.example.quizmark.data.model.AI_SHEET_STYLE_BUBBLE_GRID
import com.example.quizmark.data.model.AiGradeResponse
import com.example.quizmark.data.model.ClassroomModel
import com.example.quizmark.data.model.ExamModel
import com.example.quizmark.data.model.RosterModel
import com.example.quizmark.util.AiEvaluatedSheet
import com.example.quizmark.util.AiGradingEvaluator
import com.example.quizmark.util.AnswerKeyMismatchException
import com.example.quizmark.util.MissingStudentIdException
import com.example.quizmark.util.StudentIdErrorReason
import com.example.quizmark.util.requireAnswerKey
import com.example.quizmark.util.requireStudentId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Bộ điều phối chấm Mẫu 6 (Phiếu khác - AI) 100% OFFLINE trên điện thoại:
 * 1. YOLO11n (`omr_layout_v1.onnx`) định vị vùng phiếu, khối đáp án, lưới SBD, lưới Mã đề
 *    (tự động chuyển sang OpenCV Auto-Grid nếu chưa chép file YOLO vào APK).
 * 2. OpenCV chuẩn hóa ánh sáng nền giấy + bắt lưới ô tròn/bầu dục/vuông + BubbleNet v2/v1.
 * 3. Google ML Kit OCR offline đọc chữ/số SBD, Mã đề, Họ tên khi phiếu không có lưới tô 0-9.
 * 4. Kiểm tra bắt buộc nghiêm ngặt: thiếu SBD / tô thiếu cột SBD / thiếu hoặc lệch Mã đề -> báo lỗi ngay!
 */
object OfflineAiExamGrader {

    suspend fun grade(
        exam: ExamModel,
        sourceBitmap: Bitmap,
        roster: RosterModel? = null,
        classrooms: List<ClassroomModel> = emptyList()
    ): AiEvaluatedSheet {
        val availableCodes = exam.codes.map { it.code }
        if (availableCodes.isEmpty()) {
            throw AnswerKeyMismatchException(null, emptyList())
        }

        val extraction = withContext(Dispatchers.Default) {
            val layoutDetector = BubbleClassifierProvider.layoutDetectorForAiTemplate()
            val layoutBoxes = layoutDetector?.detect(sourceBitmap).orEmpty()
            val bubbleClassifier = BubbleClassifierProvider.onnxForAiTemplate()

            OfflineBubbleGridExtractor.extract(
                sourceBitmap = sourceBitmap,
                questionCount = exam.questionCount,
                layoutBoxes = layoutBoxes,
                classifier = bubbleClassifier
            )
        }

        // Chỉ gọi ML Kit OCR offline khi phiếu không có lưới tô 0-9 cho SBD/Mã đề (hoặc lấy thêm Họ tên viết tay)
        val needOcr = extraction.sbdGrid == null || extraction.examCodeGrid == null
        val ocrResult = if (needOcr) {
            OfflineHeaderOcrReader.readHeader(sourceBitmap)
        } else {
            null
        }

        // 1. Kiểm tra BẮT BUỘC Số báo danh (SBD)
        val finalSbd = resolveStrictStudentId(extraction.sbdGrid, ocrResult)

        // 2. Kiểm tra BẮT BUỘC Mã đề (ưu tiên lưới tô 0-9; nếu có lưới mà bỏ trống/tô đúp -> báo lỗi ngay!)
        val finalExamCode = resolveStrictExamCode(extraction.examCodeGrid, ocrResult, availableCodes)
        requireAnswerKey(finalExamCode, exam.codes) { it.code }

        // 3. Bắt buộc phải tách được lưới đáp án trên ảnh
        if (extraction.questions.isEmpty()) {
            throw IllegalStateException(
                "Không nhận diện được bảng ô tô đáp án trên phiếu. Hãy chụp thẳng góc, đủ sáng và thấy rõ toàn bộ phiếu."
            )
        }

        val offlineResponse = AiGradeResponse(
            modelUsed = if (extraction.usedYoloLayout) "offline-yolo11n-bubblenet" else "offline-autogrid-bubblenet",
            sbd = finalSbd,
            studentName = ocrResult?.studentName,
            examCode = finalExamCode,
            sheetStyle = AI_SHEET_STYLE_BUBBLE_GRID,
            answerBlocks = emptyList(),
            answers = emptyList()
        )

        return AiGradingEvaluator.evaluate(
            exam = exam,
            response = offlineResponse,
            roster = roster,
            classrooms = classrooms,
            onnxOverrides = extraction.questions
        )
    }

    internal fun resolveStrictStudentId(
        sbdGrid: OfflineDigitGridResult?,
        ocrResult: OfflineHeaderOcrResult?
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
        return requireStudentId(ocrResult?.sbd)
    }

    internal fun resolveStrictExamCode(
        examCodeGrid: OfflineDigitGridResult?,
        ocrResult: OfflineHeaderOcrResult?,
        availableCodes: List<String>
    ): String {
        if (examCodeGrid != null) {
            if (examCodeGrid.hasDuplicateColumn || examCodeGrid.hasBlankColumn || examCodeGrid.digits.isNullOrBlank()) {
                throw AnswerKeyMismatchException(null, availableCodes)
            }
            return examCodeGrid.digits
        }
        val ocrCode = ocrResult?.examCode?.trim()
        if (ocrCode.isNullOrEmpty()) {
            throw AnswerKeyMismatchException(null, availableCodes)
        }
        return ocrCode
    }
}
