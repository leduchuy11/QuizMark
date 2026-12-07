package com.example.quizmark.util.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleDecisionTest {
    @Test fun confidentClassesOverrideTheThreshold() {
        assertTrue(BubbleDecision.isFilled(floatArrayOf(-4f, 8f, -2f), false))
        assertFalse(BubbleDecision.isFilled(floatArrayOf(8f, -4f, -2f), true))
        assertFalse(BubbleDecision.isFilled(floatArrayOf(-4f, -2f, 8f), true))
    }

    @Test fun uncertainPredictionsKeepTheOriginalDecision() {
        for (fallback in listOf(false, true)) {
            assertTrue(BubbleDecision.isFilled(floatArrayOf(1f, 1f, 1f), fallback) == fallback)
            // Winner has about 58% probability, below the 60% cutoff.
            assertTrue(BubbleDecision.isFilled(floatArrayOf(0f, 1f, 0f), fallback) == fallback)
        }
    }

    @Test fun probabilityAboveTheCutoffUsesTheModel() {
        assertTrue(BubbleDecision.isFilled(floatArrayOf(0f, 1.2f, 0f), false))
    }

    @Test fun softmaxRemainsStableForLargeLogits() {
        assertTrue(BubbleDecision.isFilled(floatArrayOf(9990f, 10000f, 9990f), false))
        assertFalse(BubbleDecision.isFilled(floatArrayOf(-10000f, -10010f, -10010f), true))
    }

    @Test fun invalidOutputsKeepTheOriginalDecision() {
        for (bad in listOf(floatArrayOf(), floatArrayOf(1f, 2f),
            floatArrayOf(Float.NaN, 1f, 0f), floatArrayOf(0f, Float.POSITIVE_INFINITY, 0f))) {
            assertTrue(BubbleDecision.isFilled(bad, true))
            assertFalse(BubbleDecision.isFilled(bad, false))
        }
    }

    @Test fun classifyDistinguishesEmptyFilledAndErased() {
        assertEquals(BubbleState.EMPTY, BubbleDecision.classify(floatArrayOf(6f, -2f, -2f), true).state)
        assertEquals(BubbleState.FILLED, BubbleDecision.classify(floatArrayOf(-2f, 6f, -2f), false).state)
        assertEquals(BubbleState.ERASED, BubbleDecision.classify(floatArrayOf(-2f, -2f, 6f), true).state)
        // Dưới ngưỡng tin cậy 0.6 -> fallback về thresholdFilled (EMPTY hoặc FILLED, không đoán ERASED)
        assertEquals(BubbleState.FILLED, BubbleDecision.classify(floatArrayOf(0f, 0f, 1f), true).state)
        assertEquals(BubbleState.EMPTY, BubbleDecision.classify(floatArrayOf(0f, 0f, 1f), false).state)
    }
}
