package com.example.quizmark.util

import android.content.Context
import com.example.quizmark.R

enum class StudentIdErrorReason {
    UNREADABLE,
    INCOMPLETE_GRID,
    DUPLICATE_MARK_IN_COLUMN
}

class MissingStudentIdException(
    val reason: StudentIdErrorReason = StudentIdErrorReason.UNREADABLE
) : IllegalArgumentException()

class AnswerKeyMismatchException(
    val scannedCode: String?,
    val availableCodes: List<String>
) : IllegalArgumentException()

/** Bắt buộc phải có SBD hợp lệ (không rỗng, không phải "Trống", chứa ít nhất 1 chữ số). Bảo toàn số 0 ở đầu. */
fun requireStudentId(scannedSbd: String?): String {
    val cleaned = scannedSbd?.trim().orEmpty()
    if (
        cleaned.isEmpty() ||
        cleaned.equals("null", ignoreCase = true) ||
        cleaned.equals("Trống", ignoreCase = true) ||
        cleaned.equals("Lỗi", ignoreCase = true) ||
        cleaned.none { it.isDigit() }
    ) {
        throw MissingStudentIdException(StudentIdErrorReason.UNREADABLE)
    }
    return cleaned
}

/** Never guess another key, even when the exam has only one code. Leading zeroes matter. */
fun <T> requireAnswerKey(scannedCode: String?, keys: List<T>, codeOf: (T) -> String): T =
    keys.firstOrNull { !scannedCode.isNullOrBlank() && codeOf(it) == scannedCode }
        ?: throw AnswerKeyMismatchException(scannedCode, keys.map(codeOf))

fun gradingErrorMessage(context: Context, error: Exception): String = when {
    error is MissingStudentIdException && error.reason == StudentIdErrorReason.INCOMPLETE_GRID ->
        context.getString(R.string.scan_sbd_incomplete)
    error is MissingStudentIdException && error.reason == StudentIdErrorReason.DUPLICATE_MARK_IN_COLUMN ->
        context.getString(R.string.scan_sbd_duplicate)
    error is MissingStudentIdException ->
        context.getString(R.string.scan_sbd_unreadable)
    error is AnswerKeyMismatchException && error.availableCodes.isEmpty() ->
        context.getString(R.string.scan_no_answer_keys)
    error is AnswerKeyMismatchException && error.scannedCode.isNullOrBlank() ->
        context.getString(R.string.scan_code_unreadable, error.availableCodes.joinToString(", "))
    error is AnswerKeyMismatchException ->
        context.getString(R.string.scan_code_mismatch, error.scannedCode, error.availableCodes.joinToString(", "))
    else -> error.message ?: context.getString(R.string.grading_error)
}
