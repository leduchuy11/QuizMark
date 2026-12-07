package com.example.quizmark.util.scanner

import kotlin.math.exp

enum class BubbleState {
    EMPTY,
    FILLED,
    ERASED
}

data class BubblePrediction(
    val state: BubbleState,
    val confidence: Double
)

/** Output order is fixed by quizmark-ml: empty (0), filled (1), erased (2). */
internal object BubbleDecision {
    fun classify(
        logits: FloatArray,
        thresholdFilled: Boolean,
        minConfidence: Double = 0.6
    ): BubblePrediction {
        val fallbackState = if (thresholdFilled) BubbleState.FILLED else BubbleState.EMPTY
        if (logits.size != 3 || logits.any { !it.isFinite() }) {
            return BubblePrediction(fallbackState, 0.0)
        }
        val best = logits.indices.maxByOrNull { logits[it] } ?: return BubblePrediction(fallbackState, 0.0)
        val max = logits[best].toDouble()
        val confidence = 1.0 / logits.sumOf { exp(it.toDouble() - max) }
        if (confidence < minConfidence) {
            return BubblePrediction(fallbackState, confidence)
        }
        val predicted = when (best) {
            1 -> BubbleState.FILLED
            2 -> BubbleState.ERASED
            else -> BubbleState.EMPTY
        }
        return BubblePrediction(predicted, confidence)
    }

    fun isFilled(logits: FloatArray, thresholdFilled: Boolean, minConfidence: Double = 0.6): Boolean =
        classify(logits, thresholdFilled, minConfidence).state == BubbleState.FILLED
}
