package com.example.quizmark.util.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineHeaderOcrParserTest {

    @Test
    fun parsesVietnamesePrintedSheetHeaderWithLeadingZeros() {
        val lines = listOf(
            "PHIẾU TRẢ LỜI TRẮC NGHIỆM (35 CÂU)",
            "Họ và tên: Trần Minh Quân   Mã đề: 012",
            "Số báo danh (SBD): 002635",
            "Số câu: 35"
        )
        val parsed = OfflineHeaderOcrParser.parse(lines)
        assertEquals("002635", parsed.sbd)
        assertEquals("012", parsed.examCode)
        assertEquals("Trần Minh Quân", parsed.studentName)
    }

    @Test
    fun handlesOcrDigitConfusionsAndNextLineValues() {
        val lines = listOf(
            "MA DE:",
            "O1l",
            "SBD:",
            "01I34O"
        )
        val parsed = OfflineHeaderOcrParser.parse(lines)
        assertEquals("011", parsed.examCode)
        assertEquals("011340", parsed.sbd)
        assertNull(parsed.studentName)
    }

    @Test
    fun returnsNullWhenSbdOrExamCodeIsMissing() {
        val lines = listOf(
            "Họ và tên: ..........................",
            "Lớp: 12A1",
            "A B C D"
        )
        val parsed = OfflineHeaderOcrParser.parse(lines)
        assertNull(parsed.sbd)
        assertNull(parsed.examCode)
        assertNull(parsed.studentName)
    }
}
