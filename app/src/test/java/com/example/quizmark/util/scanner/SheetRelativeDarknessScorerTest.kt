package com.example.quizmark.util.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetRelativeDarknessScorerTest {

    private fun m(darkness: Double, probs: FloatArray? = null) = RawBubbleMeasurement(darkness, probs)

    @Test
    fun scoresRealFaintPencilSheetAccuratelyEvenWhenV1PredictsErased() {
        // Mô phỏng đúng phân bố ảnh chụp thật 20 câu bút chì nhạt:
        // ô trống ~ -9..+2, ô tô bút chì nhạt ~ +15..+28 nhưng BubbleNet v1 nhầm thành ERASED (pErased=0.95)
        val v1FalseErased = floatArrayOf(0.04f, 0.01f, 0.95f)
        val v1Empty = floatArrayOf(0.99f, 0.00f, 0.01f)
        val groups = listOf(
            listOf(m(-8.9, v1Empty), m(-9.7, v1Empty), m(21.6, v1FalseErased), m(-7.8, v1Empty)), // C
            listOf(m(-8.2, v1Empty), m(-9.2, v1Empty), m(-3.8, v1Empty), m(22.1, v1FalseErased)), // D
            listOf(m(18.0, v1FalseErased), m(-8.7, v1Empty), m(-7.1, v1Empty), m(-0.2, v1Empty)), // A
            listOf(m(-9.7, v1Empty), m(27.0, v1FalseErased), m(-0.9, v1Empty), m(1.7, v1Empty))   // B
        )

        val scored = SheetRelativeDarknessScorer.scoreGroups(groups, isV2NormalizedModel = false)
        assertEquals(2, scored[0].selectedIndex)
        assertEquals(3, scored[1].selectedIndex)
        assertEquals(0, scored[2].selectedIndex)
        assertEquals(1, scored[3].selectedIndex)
        assertTrue(scored.none { it.isDuplicateError })
    }

    @Test
    fun distinguishesSmudgedErasedFromDoubleMarkAndBlank() {
        val groups = listOf(
            // Q1: tô đậm B (208), tẩy mờ A (19) -> chọn B và gắn nhãn A là ERASED!
            listOf(m(19.0), m(208.0), m(1.0), m(3.0)),
            // Q2: tô đúp đậm cả A (201) và B (198) -> báo lỗi tô đúp
            listOf(m(201.0), m(198.0), m(2.0), m(1.5)),
            // Q3: bỏ trống hoàn toàn
            listOf(m(2.0), m(1.5), m(3.0), m(2.5)),
            // Q4: tô đậm D (205)
            listOf(m(1.0), m(2.0), m(3.0), m(205.0))
        )

        val scored = SheetRelativeDarknessScorer.scoreGroups(groups, isV2NormalizedModel = false)
        assertEquals(1, scored[0].selectedIndex)
        assertFalse(scored[0].isDuplicateError)
        assertEquals(BubbleState.ERASED, scored[0].states[0])
        assertEquals(BubbleState.FILLED, scored[0].states[1])

        assertNull(scored[1].selectedIndex)
        assertTrue(scored[1].isDuplicateError)

        assertNull(scored[2].selectedIndex)
        assertFalse(scored[2].isDuplicateError)

        assertEquals(3, scored[3].selectedIndex)
    }

    @Test
    fun completelyBlankDigitGridYieldsNullSelectedIndexForEveryColumn() {
        val blankColumns = List(6) {
            List(10) { m(-4.0 + (it % 3) * 0.8) }
        }
        val scored = SheetRelativeDarknessScorer.scoreGroups(
            groups = blankColumns,
            isV2NormalizedModel = false,
            emptyPercentile = 0.60,
            minAbsoluteDelta = 12.0
        )
        assertTrue(scored.all { it.selectedIndex == null && !it.isDuplicateError })
    }

    @Test
    fun v2ModeTrustsHighConfidenceThreeClassPredictionsAndRejectsEmptyFalsePositives() {
        val groups = listOf(
            listOf(
                m(22.0, floatArrayOf(0.05f, 0.05f, 0.90f)), // ERASED bởi v2
                m(25.0, floatArrayOf(0.01f, 0.98f, 0.01f)), // FILLED bởi v2 (bút chì nhạt)
                m(-8.5, floatArrayOf(0.20f, 0.72f, 0.08f)), // Ô trống bị v2 đoán nhầm F=0.72 -> phải chặn về EMPTY!
                m(-9.0, floatArrayOf(0.99f, 0.01f, 0.00f))
            )
        )
        val scored = SheetRelativeDarknessScorer.scoreGroups(groups, isV2NormalizedModel = true)
        assertEquals(1, scored[0].selectedIndex)
        assertFalse(scored[0].isDuplicateError)
        assertEquals(BubbleState.ERASED, scored[0].states[0])
        assertEquals(BubbleState.FILLED, scored[0].states[1])
        assertEquals(BubbleState.EMPTY, scored[0].states[2])
        assertEquals(BubbleState.EMPTY, scored[0].states[3])
    }

    @Test
    fun stripsOuterCircledRowLabelColumnsFromDigitGrids() {
        val thptSbdWithLeftLabel = listOf(720.3, 747.5, 769.1, 790.8, 812.3, 833.3, 854.2, 875.5, 896.8)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8), AiBubbleGridExtractor.filterDigitColumnIndices(thptSbdWithLeftLabel))

        val thptCodeWithRightLabel = listOf(949.3, 970.9, 991.8, 1012.8, 1042.5)
        assertEquals(listOf(0, 1, 2, 3), AiBubbleGridExtractor.filterDigitColumnIndices(thptCodeWithRightLabel))

        val cleanSbd = listOf(100.0, 125.0, 150.0, 175.0, 200.0, 225.0)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), AiBubbleGridExtractor.filterDigitColumnIndices(cleanSbd))
    }
}
