package com.example.quizmark.util

import com.example.quizmark.data.model.AI_TEMPLATE_ID
import com.example.quizmark.data.model.AiExtractedQuestion
import com.example.quizmark.data.model.AiGradeResponse
import com.example.quizmark.data.model.AiQuestionEvaluation
import com.example.quizmark.data.model.ClassroomModel
import com.example.quizmark.data.model.DetectedAiBubble
import com.example.quizmark.data.model.ExamCodeModel
import com.example.quizmark.data.model.ExamModel
import com.example.quizmark.data.model.RosterModel
import com.example.quizmark.data.model.StudentModel
import com.example.quizmark.data.model.isSupportedGradingTemplate
import com.example.quizmark.data.model.isValidExamCodeForTemplate
import com.example.quizmark.ui.main.scan.camera.AnswerStatus
import com.example.quizmark.util.scanner.BubbleState
import com.example.quizmark.util.scanner.ExamProcessorFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AiGradingEvaluatorTest {

    private val singleCodeExam = ExamModel(
        id = "exam-ai-1",
        name = "Kiểm tra 15 phút Lý",
        templateId = AI_TEMPLATE_ID,
        questionCount = 5,
        codes = listOf(
            ExamCodeModel(
                code = "012",
                answers = mapOf(
                    "1" to "A",
                    "2" to "C",
                    "3" to "B",
                    "4" to "D",
                    "5" to "A"
                )
            )
        )
    )

    @Test
    fun crossChecksAgainstMasterKeyEvenWhenGeminiHallucinatesIsCorrect() {
        val response = AiGradeResponse(
            modelUsed = "gemini-4-hydrogen",
            sbd = "1001",
            studentName = "Lê Văn Tám",
            examCode = "012",
            answers = listOf(
                // Câu 1 đúng thật
                AiQuestionEvaluation(questionNumber = 1, selectedAnswer = "a", correctAnswer = "A", isCorrect = true, isError = false),
                // Câu 2 Gemini ảo giác báo isCorrect = true nhưng chọn B trong khi đáp án gốc là C!
                AiQuestionEvaluation(questionNumber = 2, selectedAnswer = "B", correctAnswer = "B", isCorrect = true, isError = false),
                // Câu 3 khoanh 2 đáp án (isError = true)
                AiQuestionEvaluation(questionNumber = 3, selectedAnswer = "B", correctAnswer = "B", isCorrect = true, isError = true),
                // Câu 4 thiếu trong mảng trả về -> tự động tính là bỏ trống
                // Câu 5 đúng thật
                AiQuestionEvaluation(questionNumber = 5, selectedAnswer = "A", correctAnswer = "A", isCorrect = false, isError = false),
                // Câu 99 vượt quá questionCount -> tự động bỏ qua
                AiQuestionEvaluation(questionNumber = 99, selectedAnswer = "A", correctAnswer = "A", isCorrect = true, isError = false)
            )
        )

        val evaluated = AiGradingEvaluator.evaluate(singleCodeExam, response)

        assertEquals("012", evaluated.examCode)
        assertEquals("1001", evaluated.sbd)
        assertEquals("Lê Văn Tám", evaluated.studentName)
        assertEquals(5, evaluated.totalQuestions)
        assertEquals(2, evaluated.correctCount) // Câu 1, 5
        assertEquals(2, evaluated.wrongCount)   // Câu 2 (sai), Câu 3 (lỗi khoanh đúp)
        assertEquals(1, evaluated.blankCount)   // Câu 4 (thiếu -> trống)
        assertEquals(4.0, evaluated.score, 1e-6)

        assertEquals(AnswerStatus.CORRECT, evaluated.detailedQuestions[0].status)
        assertEquals(AnswerStatus.WRONG, evaluated.detailedQuestions[1].status)
        assertEquals("C", evaluated.detailedQuestions[1].correctAns)
        assertEquals("Lỗi", evaluated.detailedQuestions[2].studentAns)
        assertEquals(AnswerStatus.WRONG, evaluated.detailedQuestions[2].status)
        assertEquals("-", evaluated.detailedQuestions[3].studentAns)
        assertEquals(AnswerStatus.BLANK, evaluated.detailedQuestions[3].status)
        assertEquals(AnswerStatus.CORRECT, evaluated.detailedQuestions[4].status)
    }

    @Test
    fun missingOrMismatchedExamCodeThrowsAnswerKeyMismatchEvenWithSingleCode() {
        val missingCodeResponse = AiGradeResponse(
            sbd = "1001",
            examCode = null,
            answers = emptyList()
        )
        assertThrows(AnswerKeyMismatchException::class.java) {
            AiGradingEvaluator.evaluate(singleCodeExam, missingCodeResponse)
        }

        // Mất số 0 ở đầu ("12" thay vì "012") cũng phải từ chối
        val strippedZeroResponse = AiGradeResponse(
            sbd = "1001",
            examCode = "12",
            answers = emptyList()
        )
        assertThrows(AnswerKeyMismatchException::class.java) {
            AiGradingEvaluator.evaluate(singleCodeExam, strippedZeroResponse)
        }
    }

    @Test
    fun duplicateQuestionEntriesOrInvalidChoiceAreTreatedAsError() {
        val response = AiGradeResponse(
            sbd = "011342",
            examCode = "012",
            answers = listOf(
                AiQuestionEvaluation(questionNumber = 1, selectedAnswer = "A"),
                AiQuestionEvaluation(questionNumber = 1, selectedAnswer = "B"),
                AiQuestionEvaluation(questionNumber = 2, selectedAnswer = "E")
            )
        )

        val evaluated = AiGradingEvaluator.evaluate(singleCodeExam, response)
        assertEquals("011342", evaluated.sbd)
        assertEquals("Lỗi", evaluated.detailedQuestions[0].studentAns)
        assertEquals(AnswerStatus.WRONG, evaluated.detailedQuestions[0].status)
        assertEquals("Lỗi", evaluated.detailedQuestions[1].studentAns)
        assertEquals(AnswerStatus.WRONG, evaluated.detailedQuestions[1].status)
        assertEquals(2, evaluated.wrongCount)
        assertEquals(3, evaluated.blankCount)
    }

    @Test
    fun missingOrBlankStudentIdThrowsMissingStudentIdException() {
        for (badSbd in listOf(null, "", "   ", "Trống", "null", "ABC")) {
            val response = AiGradeResponse(
                sbd = badSbd,
                examCode = "012",
                answers = emptyList()
            )
            assertThrows(MissingStudentIdException::class.java) {
                AiGradingEvaluator.evaluate(singleCodeExam, response)
            }
        }
    }

    @Test
    fun hybridSbdAndExamCodeResolutionEnforcesStrictRules() {
        // 1. Có lưới tô SBD 0-9 đọc chuẩn -> ưu tiên lưới tô (ghi đè giá trị "000" sai của Groq)
        val validSbdGrid = com.example.quizmark.util.scanner.HybridDigitGridResult(
            digits = "011342",
            hasBlankColumn = false,
            hasDuplicateColumn = false,
            columnCount = 6
        )
        assertEquals(
            "011342",
            com.example.quizmark.util.scanner.HybridAiExamGrader.resolveHybridStudentId(validSbdGrid, "000")
        )

        // 2. Lưới tô SBD bị bỏ trống cột -> báo lỗi ngay dù API trả về chuỗi khác
        val blankSbdGrid = com.example.quizmark.util.scanner.HybridDigitGridResult(
            digits = null,
            hasBlankColumn = true,
            hasDuplicateColumn = false,
            columnCount = 6
        )
        val errBlank = assertThrows(MissingStudentIdException::class.java) {
            com.example.quizmark.util.scanner.HybridAiExamGrader.resolveHybridStudentId(blankSbdGrid, "999999")
        }
        assertEquals(StudentIdErrorReason.INCOMPLETE_GRID, errBlank.reason)

        // 3. Lưới tô SBD có cột tô đúp -> báo lỗi ngay
        val dupSbdGrid = com.example.quizmark.util.scanner.HybridDigitGridResult(
            digits = null,
            hasBlankColumn = false,
            hasDuplicateColumn = true,
            columnCount = 6
        )
        val errDup = assertThrows(MissingStudentIdException::class.java) {
            com.example.quizmark.util.scanner.HybridAiExamGrader.resolveHybridStudentId(dupSbdGrid, null)
        }
        assertEquals(StudentIdErrorReason.DUPLICATE_MARK_IN_COLUMN, errDup.reason)

        // 4. Phiếu không có lưới tô 0-9 -> dùng SBD từ API, nhưng nếu API không đọc được -> báo lỗi ngay
        assertEquals(
            "202635",
            com.example.quizmark.util.scanner.HybridAiExamGrader.resolveHybridStudentId(null, "202635")
        )
        assertThrows(MissingStudentIdException::class.java) {
            com.example.quizmark.util.scanner.HybridAiExamGrader.resolveHybridStudentId(null, null)
        }

        // 5. Mã đề: ưu tiên lưới tô khi khớp bộ đáp án, fallback API khi không có lưới
        val validCodeGrid = com.example.quizmark.util.scanner.HybridDigitGridResult(
            digits = "0001",
            hasBlankColumn = false,
            hasDuplicateColumn = false,
            columnCount = 4
        )
        assertEquals(
            "0001",
            com.example.quizmark.util.scanner.HybridAiExamGrader.resolveHybridExamCode(
                validCodeGrid, "999", listOf("0001", "0002")
            )
        )
        assertEquals(
            "101",
            com.example.quizmark.util.scanner.HybridAiExamGrader.resolveHybridExamCode(
                null, "101", listOf("101")
            )
        )
    }

    @Test
    fun studentLookupPrioritizesRosterOverHandwrittenName() {
        val roster = RosterModel(
            id = "r1",
            name = "Đợt thi giữa kỳ",
            students = listOf(
                StudentModel(
                    id = "s1",
                    studentCode = "1001",
                    name = "Nguyễn Chính Thức",
                    classId = "c12a1",
                    className = "12A1"
                )
            )
        )
        val classrooms = listOf(
            ClassroomModel(
                id = "c12a2",
                name = "12A2",
                students = listOf(
                    StudentModel(id = "s2", studentCode = "2002", name = "Trần Từ Lớp Gốc")
                )
            )
        )

        val matchedRoster = AiGradingEvaluator.evaluate(
            exam = singleCodeExam,
            response = AiGradeResponse(sbd = "1001", studentName = "Tên Viết Tay Khác", examCode = "012"),
            roster = roster,
            classrooms = classrooms
        )
        assertEquals("Nguyễn Chính Thức", matchedRoster.studentName)
        assertEquals("c12a1", matchedRoster.classId)
        assertEquals("12A1", matchedRoster.className)

        val matchedClassroom = AiGradingEvaluator.evaluate(
            exam = singleCodeExam,
            response = AiGradeResponse(sbd = "2002", studentName = "Tên Viết Tay", examCode = "012"),
            roster = roster,
            classrooms = classrooms
        )
        assertEquals("Trần Từ Lớp Gốc", matchedClassroom.studentName)
        assertEquals("c12a2", matchedClassroom.classId)
        assertEquals("12A2", matchedClassroom.className)
    }

    @Test
    fun templateSixIsSupportedForGradingWhileExcludedFromOpenCvFactory() {
        for (id in 1..6) {
            assertTrue(isSupportedGradingTemplate(id))
        }
        assertFalse(ExamProcessorFactory.supports(AI_TEMPLATE_ID))
        assertFalse(isSupportedGradingTemplate(0))
        assertFalse(isSupportedGradingTemplate(7))
    }

    @Test
    fun examCodeLengthValidationMatchesTemplateRules() {
        // Mẫu 6 (AI): linh hoạt 1..6 chữ số
        assertTrue(isValidExamCodeForTemplate(AI_TEMPLATE_ID, "1"))
        assertTrue(isValidExamCodeForTemplate(AI_TEMPLATE_ID, "01"))
        assertTrue(isValidExamCodeForTemplate(AI_TEMPLATE_ID, "102"))
        assertTrue(isValidExamCodeForTemplate(AI_TEMPLATE_ID, "0001"))
        assertTrue(isValidExamCodeForTemplate(AI_TEMPLATE_ID, "123456"))
        assertFalse(isValidExamCodeForTemplate(AI_TEMPLATE_ID, ""))
        assertFalse(isValidExamCodeForTemplate(AI_TEMPLATE_ID, "1234567"))
        assertFalse(isValidExamCodeForTemplate(AI_TEMPLATE_ID, "10A"))

        // Mẫu 1 (THPT): đúng 4 chữ số
        assertTrue(isValidExamCodeForTemplate(1, "0001"))
        assertFalse(isValidExamCodeForTemplate(1, "102"))

        // Mẫu 2..5: đúng 3 chữ số
        for (tpl in 2..5) {
            assertTrue(isValidExamCodeForTemplate(tpl, "102"))
            assertFalse(isValidExamCodeForTemplate(tpl, "0001"))
        }
    }

    @Test
    fun onnxOverridesTakePriorityOverGeminiAndKeepErasedBubbleMetadata() {
        // Câu 1: Gemini nhìn nhầm vết tẩy mờ là chọn nhầm B, nhưng model ONNX xác định B = ERASED và A = FILLED (Đúng!)
        // Câu 2: Không có trong onnxOverrides (dòng không tách được 4 ô) -> fallback dùng đáp án C của Gemini (Đúng!)
        // Câu 3: Model ONNX phát hiện tô đúp 2 ô -> lỗi (Sai)
        val response = AiGradeResponse(
            examCode = "012",
            sbd = "1001",
            studentName = "Nguyễn Văn An",
            answers = listOf(
                AiQuestionEvaluation(questionNumber = 1, selectedAnswer = "B", isError = false),
                AiQuestionEvaluation(questionNumber = 2, selectedAnswer = "C", isError = false),
                AiQuestionEvaluation(questionNumber = 3, selectedAnswer = "B", isError = false)
            )
        )
        val q1Bubbles = listOf(
            DetectedAiBubble(1, "A", 100f, 200f, 12f, BubbleState.FILLED),
            DetectedAiBubble(1, "B", 140f, 200f, 12f, BubbleState.ERASED),
            DetectedAiBubble(1, "C", 180f, 200f, 12f, BubbleState.EMPTY),
            DetectedAiBubble(1, "D", 220f, 200f, 12f, BubbleState.EMPTY)
        )
        val q3Bubbles = listOf(
            DetectedAiBubble(3, "A", 100f, 280f, 12f, BubbleState.FILLED),
            DetectedAiBubble(3, "B", 140f, 280f, 12f, BubbleState.FILLED),
            DetectedAiBubble(3, "C", 180f, 280f, 12f, BubbleState.EMPTY),
            DetectedAiBubble(3, "D", 220f, 280f, 12f, BubbleState.EMPTY)
        )
        val onnxOverrides = mapOf(
            1 to AiExtractedQuestion(1, selectedAnswer = "A", isError = false, bubbles = q1Bubbles),
            3 to AiExtractedQuestion(3, selectedAnswer = null, isError = true, bubbles = q3Bubbles)
        )

        val evaluated = AiGradingEvaluator.evaluate(
            exam = singleCodeExam,
            response = response,
            onnxOverrides = onnxOverrides
        )

        assertEquals(2, evaluated.correctCount) // Câu 1 (ONNX thắng Gemini), Câu 2 (fallback Gemini)
        assertEquals(1, evaluated.wrongCount)   // Câu 3 (ONNX báo tô đúp)
        assertEquals(2, evaluated.blankCount)   // Câu 4, 5 bỏ trống
        assertEquals(4.0, evaluated.score, 1e-6)
        assertEquals("A", evaluated.detailedQuestions[0].studentAns)
        assertEquals(AnswerStatus.CORRECT, evaluated.detailedQuestions[0].status)
        assertEquals("C", evaluated.detailedQuestions[1].studentAns)
        assertEquals(AnswerStatus.CORRECT, evaluated.detailedQuestions[1].status)
        assertEquals("Lỗi", evaluated.detailedQuestions[2].studentAns)
        assertEquals(AnswerStatus.WRONG, evaluated.detailedQuestions[2].status)
        assertEquals(8, evaluated.detectedBubbles.size)
        assertEquals(1, evaluated.detectedBubbles.count { it.state == BubbleState.ERASED })
    }
}
