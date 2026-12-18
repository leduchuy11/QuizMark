package com.example.quizmark.util

import com.example.quizmark.data.model.AiExtractedQuestion
import com.example.quizmark.data.model.AiGradeResponse
import com.example.quizmark.data.model.ClassroomModel
import com.example.quizmark.data.model.DetectedAiBubble
import com.example.quizmark.data.model.ExamModel
import com.example.quizmark.data.model.RosterModel
import com.example.quizmark.ui.main.scan.camera.AnswerStatus
import com.example.quizmark.ui.main.scan.camera.QuestionDetailUI

data class AiEvaluatedSheet(
    val studentName: String,
    val sbd: String,
    val examCode: String,
    val score: Double,
    val correctCount: Int,
    val wrongCount: Int,
    val blankCount: Int,
    val totalQuestions: Int,
    val detailedQuestions: List<QuestionDetailUI>,
    val classId: String,
    val className: String,
    val detectedBubbles: List<DetectedAiBubble> = emptyList()
)

/**
 * Bộ chấm đối chiếu chéo (Hybrid Verification) ở phía Kotlin cho Mẫu 6:
 * - Bắt buộc khớp Mã đề bằng requireAnswerKey (thiếu hoặc lệch mã sẽ ném AnswerKeyMismatchException).
 * - Bắt buộc có Số báo danh hợp lệ bằng requireStudentId (thiếu SBD sẽ ném MissingStudentIdException).
 * - Ưu tiên kết quả tách ô 3 lớp (EMPTY / FILLED / ERASED) từ mô hình offline (onnxOverrides).
 * - Tự đối chiếu từng câu 1..questionCount với bộ đáp án gốc trong ExamModel để tính điểm chính xác 100%.
 */
object AiGradingEvaluator {
    private val VALID_CHOICES = setOf("A", "B", "C", "D")

    fun evaluate(
        exam: ExamModel,
        response: AiGradeResponse,
        roster: RosterModel? = null,
        classrooms: List<ClassroomModel> = emptyList(),
        onnxOverrides: Map<Int, AiExtractedQuestion> = emptyMap()
    ): AiEvaluatedSheet {
        val normalizedExamCode = cleanNullableField(response.examCode)
        val matchedCodeModel = requireAnswerKey(normalizedExamCode, exam.codes) { it.code }
        val correctAnswersMap = matchedCodeModel.answers

        val cleanSbd = requireStudentId(cleanNullableField(response.sbd))
        val handwrittenName = cleanNullableField(response.studentName)

        var finalStudentName = "Ẩn danh"
        var finalClassId = ""
        var finalClassName = ""

        if (roster != null && cleanSbd != "Trống") {
            val matchedStudent = roster.students.find { it.studentCode.trim() == cleanSbd }
            if (matchedStudent != null) {
                if (matchedStudent.name.isNotBlank()) {
                    finalStudentName = matchedStudent.name.trim()
                }
                finalClassId = matchedStudent.classId
                finalClassName = matchedStudent.className
            }
        }

        if (finalClassId.isBlank() && cleanSbd != "Trống") {
            for (cls in classrooms) {
                val studentInClass = cls.students.find { it.studentCode.trim() == cleanSbd }
                if (studentInClass != null) {
                    finalClassId = cls.id
                    finalClassName = cls.name
                    if (finalStudentName == "Ẩn danh" && studentInClass.name.isNotBlank()) {
                        finalStudentName = studentInClass.name.trim()
                    }
                    break
                }
            }
        }

        if (finalStudentName == "Ẩn danh" && !handwrittenName.isNullOrBlank()) {
            finalStudentName = handwrittenName
        }

        val totalQuestions = exam.questionCount.coerceAtLeast(0)
        val groupedByQuestion = response.answers.orEmpty()
            .filter { it.questionNumber in 1..totalQuestions }
            .groupBy { it.questionNumber }

        var correctCount = 0
        var wrongCount = 0
        var blankCount = 0
        val detailList = ArrayList<QuestionDetailUI>(totalQuestions)
        val allDetectedBubbles = ArrayList<DetectedAiBubble>()

        for (qNum in 1..totalQuestions) {
            val correctAns = cleanNullableField(correctAnswersMap[qNum.toString()])?.uppercase()
            val onnxQuestion = onnxOverrides[qNum]

            if (onnxQuestion != null) {
                allDetectedBubbles.addAll(onnxQuestion.bubbles)
                val selected = cleanNullableField(onnxQuestion.selectedAnswer)?.uppercase()
                val isInvalidLetter = selected != null && selected !in VALID_CHOICES
                val isAmbiguous = onnxQuestion.isError || isInvalidLetter

                when {
                    isAmbiguous -> {
                        wrongCount++
                        detailList.add(
                            QuestionDetailUI(
                                displayLabel = qNum.toString(),
                                studentAns = "Lỗi",
                                correctAns = correctAns ?: "?",
                                status = AnswerStatus.WRONG
                            )
                        )
                    }
                    selected == null -> {
                        blankCount++
                        detailList.add(
                            QuestionDetailUI(
                                displayLabel = qNum.toString(),
                                studentAns = "-",
                                correctAns = correctAns ?: "?",
                                status = AnswerStatus.BLANK
                            )
                        )
                    }
                    correctAns != null && selected == correctAns -> {
                        correctCount++
                        detailList.add(
                            QuestionDetailUI(
                                displayLabel = qNum.toString(),
                                studentAns = selected,
                                correctAns = correctAns,
                                status = AnswerStatus.CORRECT
                            )
                        )
                    }
                    else -> {
                        wrongCount++
                        detailList.add(
                            QuestionDetailUI(
                                displayLabel = qNum.toString(),
                                studentAns = selected,
                                correctAns = correctAns ?: "?",
                                status = AnswerStatus.WRONG
                            )
                        )
                    }
                }
                continue
            }

            // Fallback sang kết quả đọc từ Gemini (đề chữ khoanh bút bi hoặc dòng không tách đủ 4 ô tròn)
            val entries = groupedByQuestion[qNum].orEmpty()

            if (entries.isEmpty()) {
                blankCount++
                detailList.add(
                    QuestionDetailUI(
                        displayLabel = qNum.toString(),
                        studentAns = "-",
                        correctAns = correctAns ?: "?",
                        status = AnswerStatus.BLANK
                    )
                )
                continue
            }

            if (entries.size > 1) {
                wrongCount++
                detailList.add(
                    QuestionDetailUI(
                        displayLabel = qNum.toString(),
                        studentAns = "Lỗi",
                        correctAns = correctAns ?: "?",
                        status = AnswerStatus.WRONG
                    )
                )
                continue
            }

            val entry = entries.first()
            val rawCandidate = cleanNullableField(entry.selectedAnswer)?.uppercase()
            val hasInvalidLetter = rawCandidate != null && rawCandidate !in VALID_CHOICES
            val isAmbiguous = entry.isError || hasInvalidLetter

            when {
                isAmbiguous -> {
                    wrongCount++
                    detailList.add(
                        QuestionDetailUI(
                            displayLabel = qNum.toString(),
                            studentAns = "Lỗi",
                            correctAns = correctAns ?: "?",
                            status = AnswerStatus.WRONG
                        )
                    )
                }
                rawCandidate == null -> {
                    blankCount++
                    detailList.add(
                        QuestionDetailUI(
                            displayLabel = qNum.toString(),
                            studentAns = "-",
                            correctAns = correctAns ?: "?",
                            status = AnswerStatus.BLANK
                        )
                    )
                }
                correctAns != null && rawCandidate == correctAns -> {
                    correctCount++
                    detailList.add(
                        QuestionDetailUI(
                            displayLabel = qNum.toString(),
                            studentAns = rawCandidate,
                            correctAns = correctAns,
                            status = AnswerStatus.CORRECT
                        )
                    )
                }
                else -> {
                    wrongCount++
                    detailList.add(
                        QuestionDetailUI(
                            displayLabel = qNum.toString(),
                            studentAns = rawCandidate,
                            correctAns = correctAns ?: "?",
                            status = AnswerStatus.WRONG
                        )
                    )
                }
            }
        }

        val finalScore = if (totalQuestions > 0) {
            (correctCount.toDouble() / totalQuestions.toDouble()) * 10.0
        } else {
            0.0
        }

        return AiEvaluatedSheet(
            studentName = finalStudentName,
            sbd = cleanSbd,
            examCode = matchedCodeModel.code,
            score = finalScore,
            correctCount = correctCount,
            wrongCount = wrongCount,
            blankCount = blankCount,
            totalQuestions = totalQuestions,
            detailedQuestions = detailList,
            classId = finalClassId,
            className = finalClassName,
            detectedBubbles = allDetectedBubbles
        )
    }

    private fun cleanNullableField(value: String?): String? {
        val trimmed = value?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return null
        return trimmed
    }
}
