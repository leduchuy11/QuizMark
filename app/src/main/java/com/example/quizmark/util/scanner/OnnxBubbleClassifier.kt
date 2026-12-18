package com.example.quizmark.util.scanner

import android.content.Context
import android.util.Log
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net
import org.opencv.imgproc.Imgproc

class OnnxBubbleClassifier private constructor(
    private val net: Net,
    val isV2NormalizedModel: Boolean
) : BubbleClassifier {
    @Volatile
    var isAvailable: Boolean = true
        private set

    // Camera and gallery may share this Net. setInput + forward must stay together.
    @Synchronized
    fun classifyCell(gray: Mat, cellRect: Rect, thresholdFilled: Boolean): BubbleState {
        val fallbackState = if (thresholdFilled) BubbleState.FILLED else BubbleState.EMPTY
        if (!isAvailable) return fallbackState
        return try {
            val cell = Mat(gray, cellRect)
            try {
                BubbleDecision.classify(infer(cell), thresholdFilled).state
            } finally {
                cell.release()
            }
        } catch (e: Exception) {
            isAvailable = false
            Log.e(TAG, "Model failed; using the original threshold until app restart", e)
            fallbackState
        }
    }

    /**
     * Trả về xác suất softmax [pEmpty, pFilled, pErased] cho 1 ô đã cắt, hoặc null nếu model lỗi.
     */
    @Synchronized
    fun classifyCellProbs(gray: Mat, cellRect: Rect): FloatArray? {
        if (!isAvailable) return null
        return try {
            val cell = Mat(gray, cellRect)
            try {
                val logits = infer(cell)
                val maxVal = logits.maxOrNull() ?: return null
                val exps = DoubleArray(3) { kotlin.math.exp((logits[it] - maxVal).toDouble()) }
                val sum = exps.sum()
                if (sum <= 0.0 || !sum.isFinite()) null
                else FloatArray(3) { (exps[it] / sum).toFloat() }
            } finally {
                cell.release()
            }
        } catch (e: Exception) {
            isAvailable = false
            Log.e(TAG, "Model failed during probability inference", e)
            null
        }
    }

    override fun isFilled(gray: Mat, cellRect: Rect, thresholdFilled: Boolean): Boolean =
        classifyCell(gray, cellRect, thresholdFilled) == BubbleState.FILLED

    private fun infer(grayCell: Mat): FloatArray {
        val resized = Mat()
        var blob: Mat? = null
        var output: Mat? = null
        try {
            // Must match quizmark-ml/src/data.py; do not threshold or invert the input.
            Imgproc.resize(grayCell, resized, Size(32.0, 32.0), 0.0, 0.0, Imgproc.INTER_AREA)
            blob = Dnn.blobFromImage(resized, 1.0 / 255.0)
            net.setInput(blob)
            output = net.forward()
            check(output.total() == 3L && output.type() == CvType.CV_32FC1) { "Expected three float logits" }
            val logits = FloatArray(3)
            output.get(0, 0, logits)
            check(logits.all { it.isFinite() }) { "Non-finite model output" }
            return logits
        } finally {
            output?.release()
            blob?.release()
            resized.release()
        }
    }

    companion object {
        private const val TAG = "BubbleClassifier"
        const val MODEL_ASSET_V2 = "models/bubble_classifier_v2.onnx"
        const val MODEL_ASSET = "models/bubble_classifier_v1.onnx"

        /**
         * Nạp ưu tiên bubble_classifier_v2.onnx (train trên ảnh chuẩn hóa sáng + bút chì nhạt + ô vuông);
         * nếu chưa có v2 trong assets thì tự động dùng bubble_classifier_v1.onnx.
         */
        fun load(context: Context): OnnxBubbleClassifier {
            val assetList = runCatching { context.assets.list("models").orEmpty().toSet() }
                .getOrDefault(emptySet())
            val useV2 = "bubble_classifier_v2.onnx" in assetList
            val assetPath = if (useV2) MODEL_ASSET_V2 else MODEL_ASSET

            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            val buffer = MatOfByte(*bytes)
            val net = try {
                Dnn.readNetFromONNX(buffer)
            } finally {
                buffer.release()
            }
            check(!net.empty()) { "Empty bubble model: $assetPath" }
            net.setPreferableBackend(Dnn.DNN_BACKEND_OPENCV)
            net.setPreferableTarget(Dnn.DNN_TARGET_CPU)
            val classifier = OnnxBubbleClassifier(net, isV2NormalizedModel = useV2)
            val probe = Mat(32, 32, CvType.CV_8UC1, Scalar(245.0))
            try {
                classifier.infer(probe)
            } finally {
                probe.release()
            }
            Log.i(TAG, "Loaded $assetPath (v2Normalized=$useV2)")
            return classifier
        }
    }
}
