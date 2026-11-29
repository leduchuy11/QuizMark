package com.example.quizmark.util

object ThptAnswerUtils {
    /** Quy "Đ"/"T" -> "Đ", "S"/"F" -> "S" để bất biến với ngôn ngữ giao diện (Việt / Anh). */
    fun normalizePart2(value: String?): String? = when (value?.trim()?.uppercase()) {
        "Đ", "D", "T" -> "Đ"
        "S", "F" -> "S"
        else -> value?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun samePart2(studentAns: String?, keyAns: String?): Boolean {
        val s = normalizePart2(studentAns) ?: return false
        val k = normalizePart2(keyAns) ?: return false
        return s == k
    }

    /** Gộp ',' thành '.', giữ nguyên thứ tự chữ số và quy cách cột theo quy chế thi THPT. */
    fun normalizePart3(value: String?): String? =
        value?.trim()?.replace(',', '.')?.takeIf { it.isNotEmpty() }

    fun samePart3(studentAns: String?, keyAns: String?): Boolean {
        val s = normalizePart3(studentAns) ?: return false
        val k = normalizePart3(keyAns) ?: return false
        return s == k
    }
}
