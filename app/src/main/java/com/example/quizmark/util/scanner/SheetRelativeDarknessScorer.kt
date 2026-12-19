package com.example.quizmark.util.scanner

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Dữ liệu đo đạc thô của một ô trên ảnh đã chuẩn hóa ánh sáng nền giấy (~245):
 * - darkness = 245.0 - mean(innerDisk) (càng lớn = càng đậm; ô trống gần 0 hoặc âm nhẹ)
 * - onnxProbs = [pEmpty, pFilled, pErased] từ BubbleNet (có thể null nếu model không khả dụng)
 */
data class RawBubbleMeasurement(
    val darkness: Double,
    val onnxProbs: FloatArray?
)

data class ScoredRowResult(
    val selectedIndex: Int?,      // Chỉ số duy nhất nếu có đúng 1 ô FILLED, ngược lại null
    val isDuplicateError: Boolean, // true nếu có >= 2 ô FILLED
    val states: List<BubbleState>  // Trạng thái 3 lớp cho từng ô trong hàng/cột
)

/**
 * Bộ quyết định trạng thái 3 lớp (EMPTY / FILLED / ERASED) thuần Kotlin (dễ unit test):
 * - Khi đang dùng BubbleNet v2 (train trên ảnh đã chuẩn hóa ánh sáng nền giấy + bút chì nhạt + ô vuông):
 *   ưu tiên trực tiếp kết quả 3 lớp của BubbleNet v2 (chỉ dùng ngưỡng độ đậm tương đối khi xác suất thấp).
 * - Khi vẫn đang dùng BubbleNet v1 (chưa train v2):
 *   dùng ngưỡng độ đậm tương đối tự thích nghi theo toàn phiếu (khắc phục hoàn toàn lỗi bút chì nhạt)
 *   kết hợp BubbleNet v1 để nhận diện và loại trừ vết tẩy / gạch chéo X (ERASED).
 */
object SheetRelativeDarknessScorer {

    fun scoreGroups(
        groups: List<List<RawBubbleMeasurement>>,
        isV2NormalizedModel: Boolean,
        emptyPercentile: Double = 0.40,
        minAbsoluteDelta: Double = 13.0
    ): List<ScoredRowResult> {
        if (groups.isEmpty()) return emptyList()

        val allDarkness = groups.flatMap { row -> row.map { it.darkness } }.sorted()
        val emptyBaseline = percentile(allDarkness, emptyPercentile)
        val groupMaxes = groups.mapNotNull { row -> row.maxOfOrNull { it.darkness } }.sorted()
        val typicalFilled = percentile(groupMaxes, 0.75)

        val spread = typicalFilled - emptyBaseline
        val adaptiveThreshold = if (spread < minAbsoluteDelta) {
            // Cả vùng hầu như trống (ví dụ thí sinh bỏ trống hoàn toàn lưới SBD!)
            emptyBaseline + minAbsoluteDelta + 2.0
        } else {
            emptyBaseline + max(minAbsoluteDelta, spread * 0.44)
        }

        return groups.map { group ->
            if (isV2NormalizedModel) {
                scoreSingleGroupV2(group, emptyBaseline, adaptiveThreshold)
            } else {
                scoreSingleGroupHybridV1(group, emptyBaseline, adaptiveThreshold)
            }
        }
    }

    private fun scoreSingleGroupV2(
        group: List<RawBubbleMeasurement>,
        emptyBaseline: Double,
        adaptiveThreshold: Double
    ): ScoredRowResult {
        val states = MutableList(group.size) { BubbleState.EMPTY }
        for (i in group.indices) {
            val m = group[i]
            val probs = m.onnxProbs
            val hasValidProbs = probs != null && probs.size == 3 && probs.all { it.isFinite() }

            // Chốt chặn vật lý: ô thực sự có độ sáng ngang nền giấy trống thì KHÔNG BAO GIỜ là FILLED hay ERASED
            // (tránh false-positive của CNN khi viền vòng tròn/chữ in đậm trong ô trống).
            if (m.darkness < emptyBaseline + 9.0 && m.darkness < adaptiveThreshold) {
                states[i] = BubbleState.EMPTY
                continue
            }

            if (hasValidProbs) {
                val p = probs!!
                when {
                    p[2] >= 0.55f -> states[i] = BubbleState.ERASED
                    m.darkness >= adaptiveThreshold && (p[1] >= 0.50f || p[0] < 0.55f) -> states[i] = BubbleState.FILLED
                    m.darkness >= emptyBaseline + 10.0 -> states[i] = BubbleState.ERASED
                    else -> states[i] = BubbleState.EMPTY
                }
            } else {
                states[i] = if (m.darkness >= adaptiveThreshold) BubbleState.FILLED else BubbleState.EMPTY
            }
        }

        // Nếu có >= 2 ô FILLED nhưng 1 ô yếu hơn rõ rệt so với ô đậm nhất → coi là vết tẩy (ERASED)
        val filledIndices = states.indices.filter { states[it] == BubbleState.FILLED }
        if (filledIndices.size >= 2) {
            val maxDark = filledIndices.maxOf { group[it].darkness }
            val strongCutoff = emptyBaseline + (maxDark - emptyBaseline) * 0.62
            for (idx in filledIndices) {
                if (group[idx].darkness < strongCutoff) {
                    states[idx] = BubbleState.ERASED
                }
            }
        }

        val finalFilled = states.indices.filter { states[it] == BubbleState.FILLED }
        return ScoredRowResult(
            selectedIndex = if (finalFilled.size == 1) finalFilled.first() else null,
            isDuplicateError = finalFilled.size >= 2,
            states = states
        )
    }

    private fun scoreSingleGroupHybridV1(
        group: List<RawBubbleMeasurement>,
        emptyBaseline: Double,
        adaptiveThreshold: Double
    ): ScoredRowResult {
        val states = MutableList(group.size) { BubbleState.EMPTY }
        val candidates = group.indices.filter { group[it].darkness >= adaptiveThreshold }

        if (candidates.size == 1) {
            val winner = candidates.first()
            states[winner] = BubbleState.FILLED
            val winnerDelta = group[winner].darkness - emptyBaseline
            // Đánh dấu màu xanh dương (ERASED) cho ô mờ/gạch X còn sót lại trên cùng hàng
            for (i in group.indices) {
                if (i == winner) continue
                val d = group[i].darkness
                val probs = group[i].onnxProbs
                val onnxErased = probs != null && probs.size == 3 && probs[2] >= 0.50f
                val smudgeFloor = max(10.0, minOf(15.0, winnerDelta * 0.07))
                val visibleSmudge = (d - emptyBaseline) >= smudgeFloor && d < adaptiveThreshold
                if (onnxErased || visibleSmudge) {
                    states[i] = BubbleState.ERASED
                }
            }
        } else if (candidates.size >= 2) {
            val maxDark = candidates.maxOf { group[it].darkness }
            val strongCutoff = emptyBaseline + (maxDark - emptyBaseline) * 0.65
            val anyOnnxFilled = candidates.any { idx ->
                val p = group[idx].onnxProbs
                p != null && p.size == 3 && p[1] >= 0.50f
            }

            val kept = candidates.filter { idx ->
                val p = group[idx].onnxProbs
                val isOnnxErased = p != null && p.size == 3 && p[2] > p[1] && p[2] >= 0.45f
                group[idx].darkness >= strongCutoff && !(anyOnnxFilled && isOnnxErased)
            }.ifEmpty {
                // Nếu bộ lọc loại hết (hiếm), giữ lại ô đậm nhất và các ô sát nó
                candidates.filter { group[it].darkness >= strongCutoff }.ifEmpty { candidates }
            }

            for (idx in kept) {
                states[idx] = BubbleState.FILLED
            }
            for (idx in candidates) {
                if (idx !in kept) {
                    states[idx] = BubbleState.ERASED
                }
            }
        }

        val finalFilled = states.indices.filter { states[it] == BubbleState.FILLED }
        return ScoredRowResult(
            selectedIndex = if (finalFilled.size == 1) finalFilled.first() else null,
            isDuplicateError = finalFilled.size >= 2,
            states = states
        )
    }

    internal fun percentile(sortedValues: List<Double>, p: Double): Double {
        if (sortedValues.isEmpty()) return 0.0
        if (sortedValues.size == 1) return sortedValues.first()
        val clamped = p.coerceIn(0.0, 1.0)
        val pos = clamped * (sortedValues.size - 1)
        val lo = pos.toInt().coerceIn(0, sortedValues.lastIndex)
        val hi = (lo + 1).coerceIn(0, sortedValues.lastIndex)
        val frac = pos - lo
        return sortedValues[lo] + (sortedValues[hi] - sortedValues[lo]) * frac
    }

    fun roundThresholdForLog(value: Double): Double = (value * 10.0).roundToInt() / 10.0
}
