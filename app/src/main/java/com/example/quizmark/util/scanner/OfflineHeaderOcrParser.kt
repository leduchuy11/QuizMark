package com.example.quizmark.util.scanner

import java.text.Normalizer

data class OfflineHeaderOcrResult(
    val sbd: String? = null,
    val examCode: String? = null,
    val studentName: String? = null
)

/**
 * Bộ phân tích văn bản OCR (ML Kit) thuần Kotlin — trích xuất SBD, Mã đề, Họ tên trên các phiếu
 * không có lưới tô 0-9 mà ghi/in chữ trực tiếp (ví dụ "SBD: 202635", "Mã đề: 101", "Họ và tên: Trần Minh Quân").
 * Luôn bảo toàn các chữ số 0 ở đầu!
 */
object OfflineHeaderOcrParser {

    private val EXAM_CODE_REGEX = Regex(
        """(?i)(?:ma\s*de(?:\s*thi)?|made|md|exam\s*code|test\s*code|code)\s*[:=\-#.]*\s*([0-9OoIl|]{1,6})"""
    )
    private val SBD_REGEX = Regex(
        """(?i)(?:so\s*bao\s*danh(?:\s*\(\s*sbd\s*\))?|sbd|s\.b\.d|student\s*id|roll\s*no|id)\s*[:=\-#.]*\s*([0-9OoIl|]{2,12})"""
    )
    private val NAME_REGEX = Regex(
        """(?i)(?:ho\s*(?:va\s*)?ten|thi\s*sinh|student\s*name|name)\s*[:=\-]+\s*([^\n\r|]{2,48})"""
    )
    private val PURE_DIGITS_REGEX = Regex("""^\s*([0-9OoIl|]{2,12})\s*$""")

    fun parse(rawLines: List<String>): OfflineHeaderOcrResult {
        if (rawLines.isEmpty()) return OfflineHeaderOcrResult()

        var foundCode: String? = null
        var foundSbd: String? = null
        var foundName: String? = null

        val normalizedLines = rawLines.map { stripVietnameseDiacritics(it).trim() }

        for (i in rawLines.indices) {
            val raw = rawLines[i].trim()
            val norm = normalizedLines[i]
            if (norm.isEmpty()) continue

            if (foundCode == null) {
                val directCode = EXAM_CODE_REGEX.find(norm)?.groupValues?.getOrNull(1)
                if (directCode != null) {
                    foundCode = normalizeDigits(directCode)
                } else if (isExamCodeLabelOnly(norm) && i + 1 < normalizedLines.size) {
                    PURE_DIGITS_REGEX.find(normalizedLines[i + 1])?.groupValues?.getOrNull(1)?.let { token ->
                        foundCode = normalizeDigits(token)
                    }
                }
            }

            if (foundSbd == null) {
                val directSbd = SBD_REGEX.find(norm)?.groupValues?.getOrNull(1)
                if (directSbd != null) {
                    foundSbd = normalizeDigits(directSbd)
                } else if (isSbdLabelOnly(norm) && i + 1 < normalizedLines.size) {
                    PURE_DIGITS_REGEX.find(normalizedLines[i + 1])?.groupValues?.getOrNull(1)?.let { token ->
                        foundSbd = normalizeDigits(token)
                    }
                }
            }

            if (foundName == null) {
                val match = NAME_REGEX.find(norm)
                if (match != null) {
                    // Cắt phần tên từ dòng gốc có dấu tiếng Việt (tránh lấy nhầm phần "Mã đề:" nằm cùng 1 dòng)
                    val cleanedRaw = extractRawNameSegment(raw)
                    if (!cleanedRaw.isNullOrBlank()) {
                        foundName = cleanedRaw
                    }
                }
            }
        }

        // Fallback quét toàn văn bản ghép nếu nhãn và số bị gộp khác dòng
        val joined = normalizedLines.joinToString("\n")
        if (foundCode == null) {
            EXAM_CODE_REGEX.find(joined)?.groupValues?.getOrNull(1)?.let {
                foundCode = normalizeDigits(it)
            }
        }
        if (foundSbd == null) {
            SBD_REGEX.find(joined)?.groupValues?.getOrNull(1)?.let {
                foundSbd = normalizeDigits(it)
            }
        }

        return OfflineHeaderOcrResult(
            sbd = foundSbd?.takeIf { it.isNotEmpty() },
            examCode = foundCode?.takeIf { it.isNotEmpty() },
            studentName = foundName?.takeIf { it.isNotEmpty() }
        )
    }

    private fun isExamCodeLabelOnly(normLine: String): Boolean =
        Regex("""(?i)^(?:ma\s*de(?:\s*thi)?|exam\s*code|code)\s*[:=\-#.]*$""").matches(normLine)

    private fun isSbdLabelOnly(normLine: String): Boolean =
        Regex("""(?i)^(?:so\s*bao\s*danh(?:\s*\(\s*sbd\s*\))?|sbd|student\s*id)\s*[:=\-#.]*$""").matches(normLine)

    private fun extractRawNameSegment(rawLine: String): String? {
        val colonIdx = rawLine.indexOf(':')
        if (colonIdx < 0 || colonIdx >= rawLine.lastIndex) return null
        var candidate = rawLine.substring(colonIdx + 1)
        // Cắt bớt nếu cùng 1 dòng có "Mã đề", "Lớp", "SBD", "Ngày"
        val stopMarkers = listOf("mã đề", "ma de", "lớp", "lop", "sbd", "số báo danh", "so bao danh", "số câu", "so cau")
        val lowerNorm = stripVietnameseDiacritics(candidate).lowercase()
        var cutAt = candidate.length
        for (marker in stopMarkers) {
            val idx = lowerNorm.indexOf(stripVietnameseDiacritics(marker))
            if (idx >= 0 && idx < cutAt) {
                cutAt = idx
            }
        }
        candidate = candidate.substring(0, cutAt).trim(' ', ':', '-', '|', '.', '_')
        // Bỏ qua dòng chỉ toàn dấu chấm "......."
        if (candidate.length < 2 || candidate.none { it.isLetter() }) return null
        return candidate
    }

    internal fun normalizeDigits(rawToken: String): String {
        val sb = StringBuilder(rawToken.length)
        for (ch in rawToken) {
            when (ch) {
                in '0'..'9' -> sb.append(ch)
                'O', 'o' -> sb.append('0')
                'I', 'l', '|' -> sb.append('1')
            }
        }
        return sb.toString()
    }

    internal fun stripVietnameseDiacritics(input: String): String {
        val replaced = input.replace('đ', 'd').replace('Đ', 'D')
        val decomposed = Normalizer.normalize(replaced, Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
    }
}
