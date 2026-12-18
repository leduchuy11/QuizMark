package com.example.quizmark.util.scanner

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class LayoutRegionClass(val classId: Int) {
    SHEET(0),
    ANSWER_BLOCK(1),
    SBD_GRID(2),
    EXAM_CODE_GRID(3);

    companion object {
        fun fromId(id: Int): LayoutRegionClass? = entries.firstOrNull { it.classId == id }
    }
}

data class DetectedLayoutBox(
    val regionClass: LayoutRegionClass,
    val confidence: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val area: Float get() = width * height
}

data class LetterboxTransform(
    val scale: Float,
    val padX: Float,
    val padY: Float,
    val resizedW: Int,
    val resizedH: Int,
    val srcW: Int,
    val srcH: Int
)

/**
 * Thuần Kotlin (không phụ thuộc Android/ONNX Runtime) để unit test toán học letterbox + giải mã YOLO11 + NMS.
 */
object OfflineLayoutDecoder {
    const val INPUT_SIZE = 640
    const val NUM_CLASSES = 4

    fun computeLetterbox(srcW: Int, srcH: Int, targetSize: Int = INPUT_SIZE): LetterboxTransform {
        val safeW = srcW.coerceAtLeast(1)
        val safeH = srcH.coerceAtLeast(1)
        val scale = min(targetSize.toFloat() / safeW, targetSize.toFloat() / safeH)
        val resizedW = (safeW * scale).roundToInt().coerceIn(1, targetSize)
        val resizedH = (safeH * scale).roundToInt().coerceIn(1, targetSize)
        val padX = (targetSize - resizedW) / 2f
        val padY = (targetSize - resizedH) / 2f
        return LetterboxTransform(scale, padX, padY, resizedW, resizedH, safeW, safeH)
    }

    /**
     * Giải mã đầu ra YOLO11/YOLOv8 dạng channels-first: `channels[c][anchor]` với `c = 0..(4 + numClasses - 1)`.
     * Hỗ trợ cả trường hợp model xuất tọa độ pixel (0..640) lẫn tọa độ chuẩn hóa (0..1).
     */
    fun decodeChannelsFirst(
        channels: Array<FloatArray>,
        transform: LetterboxTransform,
        confThreshold: Float = 0.30f,
        iouThreshold: Float = 0.45f,
        inputSize: Int = INPUT_SIZE
    ): List<DetectedLayoutBox> {
        if (channels.size < 4 + NUM_CLASSES) return emptyList()
        val numAnchors = channels[0].size
        if (numAnchors == 0) return emptyList()

        // Kiểm tra xem tọa độ có đang ở thang chuẩn hóa [0, 1] hay không
        var maxCoord = 0f
        val sampleStep = max(1, numAnchors / 128)
        var idx = 0
        while (idx < numAnchors) {
            maxCoord = max(maxCoord, max(channels[2][idx], channels[3][idx]))
            idx += sampleStep
        }
        val coordScale = if (maxCoord <= 1.5f) inputSize.toFloat() else 1f

        val candidatesByClass = HashMap<LayoutRegionClass, MutableList<DetectedLayoutBox>>()
        for (i in 0 until numAnchors) {
            var bestClassId = -1
            var bestScore = confThreshold
            for (c in 0 until NUM_CLASSES) {
                val score = channels[4 + c][i]
                if (score > bestScore) {
                    bestScore = score
                    bestClassId = c
                }
            }
            if (bestClassId < 0) continue
            val regionClass = LayoutRegionClass.fromId(bestClassId) ?: continue

            val cx = channels[0][i] * coordScale
            val cy = channels[1][i] * coordScale
            val w = channels[2][i] * coordScale
            val h = channels[3][i] * coordScale
            if (w <= 2f || h <= 2f) continue

            val x1 = ((cx - w / 2f - transform.padX) / transform.scale).coerceIn(0f, transform.srcW.toFloat())
            val y1 = ((cy - h / 2f - transform.padY) / transform.scale).coerceIn(0f, transform.srcH.toFloat())
            val x2 = ((cx + w / 2f - transform.padX) / transform.scale).coerceIn(x1, transform.srcW.toFloat())
            val y2 = ((cy + h / 2f - transform.padY) / transform.scale).coerceIn(y1, transform.srcH.toFloat())
            if ((x2 - x1) < 10f || (y2 - y1) < 10f) continue

            candidatesByClass.getOrPut(regionClass) { ArrayList() }.add(
                DetectedLayoutBox(regionClass, bestScore, x1, y1, x2, y2)
            )
        }

        val kept = ArrayList<DetectedLayoutBox>()
        for ((_, list) in candidatesByClass) {
            kept.addAll(nonMaxSuppression(list, iouThreshold))
        }
        return kept
    }

    fun nonMaxSuppression(boxes: List<DetectedLayoutBox>, iouThreshold: Float): List<DetectedLayoutBox> {
        if (boxes.size <= 1) return boxes
        val sorted = boxes.sortedByDescending { it.confidence }
        val selected = ArrayList<DetectedLayoutBox>(sorted.size)
        for (candidate in sorted) {
            val overlaps = selected.any { computeIou(it, candidate) > iouThreshold }
            if (!overlaps) {
                selected.add(candidate)
            }
        }
        return selected
    }

    fun computeIou(a: DetectedLayoutBox, b: DetectedLayoutBox): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interW = (interRight - interLeft).coerceAtLeast(0f)
        val interH = (interBottom - interTop).coerceAtLeast(0f)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f
        val unionArea = a.area + b.area - interArea
        return if (unionArea <= 0f) 0f else interArea / unionArea
    }
}

/**
 * Chạy model YOLO11n (`assets/models/omr_layout_v1.onnx`) 100% offline qua ONNX Runtime Android
 * để định vị `sheet`, `answer_block`, `sbd_grid`, `exam_code_grid`.
 */
class OfflineLayoutDetector private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val inputName: String
) {
    @Synchronized
    fun detect(bitmap: Bitmap, confThreshold: Float = 0.30f): List<DetectedLayoutBox> {
        val size = OfflineLayoutDecoder.INPUT_SIZE
        val transform = OfflineLayoutDecoder.computeLetterbox(bitmap.width, bitmap.height, size)

        val letterboxed = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(letterboxed)
            canvas.drawColor(Color.rgb(114, 114, 114))
            val dstLeft = transform.padX.roundToInt()
            val dstTop = transform.padY.roundToInt()
            val dstRect = Rect(dstLeft, dstTop, dstLeft + transform.resizedW, dstTop + transform.resizedH)
            canvas.drawBitmap(bitmap, null, dstRect, Paint(Paint.FILTER_BITMAP_FLAG))

            val pixels = IntArray(size * size)
            letterboxed.getPixels(pixels, 0, size, 0, 0, size, size)

            val planeSize = size * size
            val floatArray = FloatArray(3 * planeSize)
            for (i in 0 until planeSize) {
                val px = pixels[i]
                floatArray[i] = ((px shr 16) and 0xFF) / 255f
                floatArray[planeSize + i] = ((px shr 8) and 0xFF) / 255f
                floatArray[2 * planeSize + i] = (px and 0xFF) / 255f
            }

            val shape = longArrayOf(1L, 3L, size.toLong(), size.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArray), shape).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor)).use { result ->
                    val raw = result[0].value
                    val channels = extractChannelsFirst(raw) ?: return emptyList()
                    return OfflineLayoutDecoder.decodeChannelsFirst(
                        channels = channels,
                        transform = transform,
                        confThreshold = confThreshold
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "YOLO layout inference failed; caller will fall back to OpenCV Auto-Grid", e)
            return emptyList()
        } finally {
            letterboxed.recycle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractChannelsFirst(raw: Any?): Array<FloatArray>? {
        val batch = raw as? Array<*> ?: return null
        val matrix = batch.firstOrNull() as? Array<FloatArray> ?: return null
        if (matrix.isEmpty()) return null
        // YOLO11 chuẩn xuất [1, 8, 8400] (channels-first). Nếu bị chuyển vị [1, 8400, 8] thì đảo lại.
        val expectedChannels = 4 + OfflineLayoutDecoder.NUM_CLASSES
        return if (matrix.size == expectedChannels) {
            matrix
        } else if (matrix[0].size == expectedChannels) {
            val nAnchors = matrix.size
            Array(expectedChannels) { c -> FloatArray(nAnchors) { a -> matrix[a][c] } }
        } else {
            null
        }
    }

    companion object {
        private const val TAG = "OfflineLayoutDetector"
        const val MODEL_ASSET = "models/omr_layout_v1.onnx"

        fun loadIfPresent(context: Context): OfflineLayoutDetector? {
            val files = runCatching { context.assets.list("models").orEmpty().toSet() }
                .getOrDefault(emptySet())
            if ("omr_layout_v1.onnx" !in files) {
                return null
            }
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(4)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val session = env.createSession(bytes, opts)
            val inputName = session.inputNames.firstOrNull() ?: "images"
            return OfflineLayoutDetector(env, session, inputName)
        }
    }
}
