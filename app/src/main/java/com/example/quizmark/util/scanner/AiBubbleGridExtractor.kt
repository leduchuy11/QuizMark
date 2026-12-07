package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import android.util.Log
import com.example.quizmark.data.model.AI_TEMPLATE_ID
import com.example.quizmark.data.model.AiAnswerBlock
import com.example.quizmark.data.model.AiExtractedQuestion
import com.example.quizmark.data.model.DetectedAiBubble
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Từ tọa độ các khối câu hỏi (answerBlocks) do Gemini định vị trên phiếu tô ô tròn tự thiết kế,
 * dùng OpenCV căn lưới (GridAligner) + bắt tâm vòng tròn thực tế trên ảnh gốc độ phân giải cao,
 * sau đó cắt từng ô xám vuông đưa qua OnnxBubbleClassifier để phân loại EMPTY / FILLED / ERASED.
 */
object AiBubbleGridExtractor {
    private const val TAG = "AiBubbleGridExtractor"
    private val CHOICES = listOf("A", "B", "C", "D")
    private const val COLS = 4
    private const val TARGET_RADIUS_RATIO = 0.38 // Khớp tỷ lệ r = 0.38 * w trong quizmark-ml/src/synthetic.py

    private data class ContourCircle(val cx: Double, val cy: Double, val radius: Double)

    fun extract(
        sourceBitmap: Bitmap,
        questionCount: Int,
        blocks: List<AiAnswerBlock>,
        classifier: OnnxBubbleClassifier
    ): Map<Int, AiExtractedQuestion> {
        if (blocks.isEmpty() || questionCount <= 0 || !classifier.isAvailable) {
            return emptyMap()
        }

        val colorMat = Mat()
        var grayMat: Mat? = null
        var binaryMat: Mat? = null

        return try {
            Utils.bitmapToMat(sourceBitmap, colorMat)
            grayMat = Mat()
            Imgproc.cvtColor(colorMat, grayMat, Imgproc.COLOR_BGRA2GRAY)

            binaryMat = Mat()
            val adaptiveBlockSize = ((min(grayMat.cols(), grayMat.rows()) * 0.05)
                .roundToInt()
                .coerceIn(31, 81)) or 1
            Imgproc.adaptiveThreshold(
                grayMat,
                binaryMat,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                adaptiveBlockSize,
                10.0
            )

            val dump = BubbleDatasetDumper.beginSheet(templateId = AI_TEMPLATE_ID)
            val extracted = LinkedHashMap<Int, AiExtractedQuestion>()
            for (block in blocks) {
                extractBlock(
                    grayMat = grayMat,
                    binaryMat = binaryMat,
                    block = block,
                    questionCount = questionCount,
                    classifier = classifier,
                    dump = dump,
                    output = extracted
                )
            }
            extracted
        } catch (e: Exception) {
            Log.w(TAG, "Không thể tách lưới ô tròn bằng OpenCV, dùng dự phòng kết quả Gemini", e)
            emptyMap()
        } finally {
            binaryMat?.release()
            grayMat?.release()
            colorMat.release()
        }
    }

    private fun extractBlock(
        grayMat: Mat,
        binaryMat: Mat,
        block: AiAnswerBlock,
        questionCount: Int,
        classifier: OnnxBubbleClassifier,
        dump: BubbleDatasetDumper.Session?,
        output: MutableMap<Int, AiExtractedQuestion>
    ) {
        val box = block.box2d ?: return
        if (box.size != 4) return
        if (block.startQuestion < 1 || block.endQuestion < block.startQuestion || block.endQuestion > questionCount) {
            return
        }

        val imgW = grayMat.cols()
        val imgH = grayMat.rows()
        val yMin = ((box[0].coerceIn(0, 1000) / 1000.0) * imgH).roundToInt().coerceIn(0, imgH - 1)
        val xMin = ((box[1].coerceIn(0, 1000) / 1000.0) * imgW).roundToInt().coerceIn(0, imgW - 1)
        val yMax = ((box[2].coerceIn(0, 1000) / 1000.0) * imgH).roundToInt().coerceIn(yMin + 1, imgH)
        val xMax = ((box[3].coerceIn(0, 1000) / 1000.0) * imgW).roundToInt().coerceIn(xMin + 1, imgW)

        val rows = block.endQuestion - block.startQuestion + 1
        val rawRect = Rect(xMin, yMin, xMax - xMin, yMax - yMin)
        val rawCellW = rawRect.width.toDouble() / COLS
        val rawCellH = rawRect.height.toDouble() / rows

        // Kiểm tra hình học cơ bản: tránh cắt nhầm vùng quá nhỏ hoặc méo hẳn tỷ lệ lưới ô tròn
        if (rawCellW < 12.0 || rawCellH < 12.0) return
        val cellAspect = rawCellW / rawCellH
        if (cellAspect < 0.35 || cellAspect > 2.8) return

        val searchPx = (min(rawCellW, rawCellH) * 0.35).roundToInt().coerceIn(6, 24)
        val alignedRect = GridAligner.align(binaryMat, rawRect, rows, COLS, 0.36, searchPx)

        val cellW = alignedRect.width.toDouble() / COLS
        val cellH = alignedRect.height.toDouble() / rows
        val minCellSide = min(cellW, cellH)
        val nominalRadius = minCellSide * TARGET_RADIUS_RATIO

        val detectedContours = detectLocalCircles(binaryMat, alignedRect, minCellSide)
        val maxSnapDistance = minCellSide * 0.38

        for (r in 0 until rows) {
            val qNum = block.startQuestion + r
            val rowBubbles = ArrayList<DetectedAiBubble>(COLS)

            for (c in 0 until COLS) {
                val nomCx = alignedRect.x + (c + 0.5) * cellW
                val nomCy = alignedRect.y + (r + 0.5) * cellH

                val snapped = detectedContours
                    .minByOrNull { hypot(it.cx - nomCx, it.cy - nomCy) }
                    ?.takeIf { hypot(it.cx - nomCx, it.cy - nomCy) <= maxSnapDistance }

                val finalCx = snapped?.cx ?: nomCx
                val finalCy = snapped?.cy ?: nomCy
                val finalRadius = (snapped?.radius ?: nominalRadius)
                    .coerceIn(minCellSide * 0.26, minCellSide * 0.46)

                val cropSide = (finalRadius / TARGET_RADIUS_RATIO)
                    .roundToInt()
                    .coerceIn(14, max(14, min(imgW, imgH)))
                val halfSide = cropSide / 2
                val cropX = (finalCx.roundToInt() - halfSide).coerceIn(0, max(0, imgW - cropSide))
                val cropY = (finalCy.roundToInt() - halfSide).coerceIn(0, max(0, imgH - cropSide))
                val actualW = min(cropSide, imgW - cropX)
                val actualH = min(cropSide, imgH - cropY)
                if (actualW < 10 || actualH < 10) {
                    rowBubbles.clear()
                    break
                }

                val cellRect = Rect(cropX, cropY, actualW, actualH)
                val thresholdFilled = computeMaskedThresholdFilled(binaryMat, cellRect, finalRadius)
                dump?.save(grayMat, cellRect, "ans", "q$qNum", CHOICES[c], thresholdFilled)
                val state = classifier.classifyCell(grayMat, cellRect, thresholdFilled)

                rowBubbles.add(
                    DetectedAiBubble(
                        questionNumber = qNum,
                        choice = CHOICES[c],
                        cx = finalCx.toFloat(),
                        cy = finalCy.toFloat(),
                        radius = finalRadius.toFloat(),
                        state = state
                    )
                )
            }

            if (rowBubbles.size == COLS) {
                // Chỉ các ô FILLED mới tính là thí sinh đã tô; ô ERASED (đã tẩy) và EMPTY đều bỏ qua
                val filledChoices = rowBubbles.filter { it.state == BubbleState.FILLED }
                val selectedAnswer = if (filledChoices.size == 1) filledChoices.first().choice else null
                val isError = filledChoices.size >= 2
                output[qNum] = AiExtractedQuestion(
                    questionNumber = qNum,
                    selectedAnswer = selectedAnswer,
                    isError = isError,
                    bubbles = rowBubbles
                )
            }
        }
    }

    private fun detectLocalCircles(
        binaryMat: Mat,
        alignedRect: Rect,
        minCellSide: Double
    ): List<ContourCircle> {
        val imgW = binaryMat.cols()
        val imgH = binaryMat.rows()
        val pad = (minCellSide * 0.25).roundToInt()
        val x0 = max(0, alignedRect.x - pad)
        val y0 = max(0, alignedRect.y - pad)
        val x1 = min(imgW, alignedRect.x + alignedRect.width + pad)
        val y1 = min(imgH, alignedRect.y + alignedRect.height + pad)
        if (x1 <= x0 || y1 <= y0) return emptyList()

        val subBin = Mat(binaryMat, Rect(x0, y0, x1 - x0, y1 - y0))
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        val result = ArrayList<ContourCircle>()

        try {
            Imgproc.findContours(
                subBin,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )
            val minDim = minCellSide * 0.35
            val maxDim = minCellSide * 1.12
            for (contour in contours) {
                val br = Imgproc.boundingRect(contour)
                if (br.width < minDim || br.height < minDim || br.width > maxDim || br.height > maxDim) {
                    continue
                }
                val ratio = br.width.toDouble() / br.height.toDouble()
                if (ratio < 0.62 || ratio > 1.6) continue

                val cx = x0 + br.x + br.width / 2.0
                val cy = y0 + br.y + br.height / 2.0
                val radius = min(br.width, br.height) * 0.48
                result.add(ContourCircle(cx, cy, radius))
            }
        } finally {
            for (contour in contours) {
                contour.release()
            }
            hierarchy.release()
            subBin.release()
        }
        return result
    }

    private fun computeMaskedThresholdFilled(
        binaryMat: Mat,
        cellRect: Rect,
        radius: Double
    ): Boolean {
        val cellBin = Mat(binaryMat, cellRect)
        val mask = Mat.zeros(Size(cellRect.width.toDouble(), cellRect.height.toDouble()), CvType.CV_8UC1)
        val masked = Mat()
        return try {
            val r = radius.roundToInt().coerceIn(3, max(3, min(cellRect.width, cellRect.height) / 2))
            Imgproc.circle(
                mask,
                Point(cellRect.width / 2.0, cellRect.height / 2.0),
                r,
                Scalar(255.0),
                -1
            )
            Core.bitwise_and(cellBin, mask, masked)
            val circleArea = Math.PI * r * r
            if (circleArea <= 0.0) false else (Core.countNonZero(masked) / circleArea) > 0.50
        } finally {
            masked.release()
            mask.release()
            cellBin.release()
        }
    }
}
