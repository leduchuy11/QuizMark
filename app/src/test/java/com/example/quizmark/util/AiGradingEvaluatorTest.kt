package com.example.quizmark.util

import com.example.quizmark.data.model.AI_TEMPLATE_ID
import com.example.quizmark.data.model.AiGradeResponse
import com.example.quizmark.data.model.AiQuestionEvaluation
import com.example.quizmark.data.model.ClassroomModel
import com.example.quizmark.data.model.ExamCodeModel
import com.example.quizmark.data.model.ExamModel
import com.example.quizmark.data.model.RosterModel
import com.example.quizmark.data.model.StudentModel
import com.example.quizmark.data.model.isSupportedGradingTemplate
import com.example.quizmark.ui.main.scan.camera.AnswerStatus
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
            examCode = "012",
            answers = listOf(
                AiQuestionEvaluation(questionNumber = 1, selectedAnswer = "A"),
                AiQuestionEvaluation(questionNumber = 1, selectedAnswer = "B"),
                AiQuestionEvaluation(questionNumber = 2, selectedAnswer = "E")
            )
        )

        val evaluated = AiGradingEvaluator.evaluate(singleCodeExam, response)
        assertEquals("Lỗi", evaluated.detailedQuestions[0].studentAns)
        assertEquals(AnswerStatus.WRONG, evaluated.detailedQuestions[0].status)
        assertEquals("Lỗi", evaluated.detailedQuestions[1].studentAns)
        assertEquals(AnswerStatus.WRONG, evaluated.detailedQuestions[1].status)
        assertEquals(2, evaluated.wrongCount)
        assertEquals(3, evaluated.blankCount)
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
}
