package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import com.example.quizmark.data.model.BubbleInfo
import org.opencv.android.Utils
import org.opencv.core.*
import com.example.quizmark.data.model.ScanResult
import com.example.quizmark.data.model.ExamProcessor
import com.example.quizmark.data.model.QuestionResult
import org.opencv.imgproc.Imgproc

class Exam120Processor(
    private val classifier: BubbleClassifier = ThresholdBubbleClassifier
) : ExamProcessor {

    private val roiSBD  = Rect(601, 78, 107, 254)    // SBD: 6 cột, 10 hàng
    private val roiCode = Rect(731, 78, 55, 254)      // Mã đề: 3 cột, 10 hàng

    private val roiCol1 = Rect(61, 389, 129, 779)   // Cột 1: Câu 1-30 (30 hàng)
    private val roiCol2 = Rect(257, 389, 129, 779)   // Cột 2: Câu 31-60 (30 hàng)
    private val roiCol3 = Rect(448, 389, 129, 779)   // Cột 3: Câu 61-90 (30 hàng)
    private val roiCol4 = Rect(642, 389, 129, 779)   // Cột 4: Câu 91-120 (30 hàng)

    override fun process(bitmap: Bitmap): ScanResult {
        // Chỉ khác null ở bản debug khi bật "Thu dữ liệu ô tô" (xem BubbleDatasetDumper)
        val dump = BubbleDatasetDumper.beginSheet(templateId = 5)
        val colorMat = Mat()
        var grayMat: Mat? = null
        var binaryMat: Mat? = null
        var sbdMat: Mat? = null
        var codeMat: Mat? = null
        var col1Mat: Mat? = null
        var col2Mat: Mat? = null
        var col3Mat: Mat? = null
        var col4Mat: Mat? = null

        try {
            Utils.bitmapToMat(bitmap, colorMat)

            grayMat = Mat()
            Imgproc.cvtColor(colorMat, grayMat, Imgproc.COLOR_BGRA2GRAY)

            binaryMat = Mat()
            Imgproc.adaptiveThreshold(
                grayMat,
                binaryMat,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                51,   // Kích thước vùng quét (Block Size)
                10.0  // Hệ số trừ nhiễu bóng râm
            )
            // 1. Quét Số Báo Danh (6 cột) và Mã Đề (3 cột)
            val alignedSbd = GridAligner.align(binaryMat, roiSBD, 10, 6, 0.38)
            sbdMat = Mat(binaryMat, alignedSbd)
            val sbdResult = readGridNumber(sbdMat, colorMat, alignedSbd, 10, 6, grayMat, "sbd", dump)

            val alignedCode = GridAligner.align(binaryMat, roiCode, 10, 3, 0.38)
            codeMat = Mat(binaryMat, alignedCode)
            val codeResult = readGridNumber(codeMat, colorMat, alignedCode, 10, 3, grayMat, "code", dump)

            // 2. Quét 120 câu đáp án (4 cột, mỗi cột 30 câu)
            val answers = mutableListOf<QuestionResult>()

            val alignedCol1 = GridAligner.align(binaryMat, roiCol1, 30, 4, 0.36)
            col1Mat = Mat(binaryMat, alignedCol1)
            answers.addAll(readAnswers(col1Mat, colorMat, alignedCol1, 1, 30, grayMat, dump))

            val alignedCol2 = GridAligner.align(binaryMat, roiCol2, 30, 4, 0.36)
            col2Mat = Mat(binaryMat, alignedCol2)
            answers.addAll(readAnswers(col2Mat, colorMat, alignedCol2, 31, 60, grayMat, dump))

            val alignedCol3 = GridAligner.align(binaryMat, roiCol3, 30, 4, 0.36)
            col3Mat = Mat(binaryMat, alignedCol3)
            answers.addAll(readAnswers(col3Mat, colorMat, alignedCol3, 61, 90, grayMat, dump))

            val alignedCol4 = GridAligner.align(binaryMat, roiCol4, 30, 4, 0.36)
            col4Mat = Mat(binaryMat, alignedCol4)
            answers.addAll(readAnswers(col4Mat, colorMat, alignedCol4, 91, 120, grayMat, dump))

            val debugBitmap = Bitmap.createBitmap(colorMat.cols(), colorMat.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(colorMat, debugBitmap)

            return ScanResult(
                sbd = sbdResult,
                examCode = codeResult,
                answers = answers,
                processedBitmap = debugBitmap,
                originalBitmap = bitmap
            )
        } finally {
            colorMat.release()
            grayMat?.release()
            binaryMat?.release()
            sbdMat?.release()
            codeMat?.release()
            col1Mat?.release()
            col2Mat?.release()
            col3Mat?.release()
            col4Mat?.release()
        }
    }
    private fun readGridNumber(
        binaryRoi: Mat, colorMat: Mat, globalRect: Rect, rows: Int, cols: Int,
        gray: Mat, region: String, dump: BubbleDatasetDumper.Session?
    ): String? {
        val cellW = binaryRoi.width().toDouble() / cols
        val cellH = binaryRoi.height().toDouble() / rows
        val radius = (Math.min(cellW, cellH) * 0.38).toInt()
        val circleArea = Math.PI * radius * radius

        val mask = Mat.zeros(Size(cellW, cellH), CvType.CV_8UC1)
        Imgproc.circle(mask, Point(cellW / 2.0, cellH / 2.0), radius, Scalar(255.0), -1)

        val result = StringBuilder()
        var hasError = false

        for (c in 0 until cols) {
            var filledRow = -1
            var fillCount = 0
            val bubbles = mutableListOf<Pair<Point, Boolean>>()

            for (r in 0 until rows) {
                val cell = Mat(binaryRoi, Rect((c * cellW).toInt(), (r * cellH).toInt(), cellW.toInt(), cellH.toInt()))
                val maskedCell = Mat()
                Core.bitwise_and(cell, mask, maskedCell)

                val thresholdFilled = Core.countNonZero(maskedCell) > circleArea * 0.50
                val cellRect = Rect(globalRect.x + (c * cellW).toInt(), globalRect.y + (r * cellH).toInt(), cellW.toInt(), cellH.toInt())
                val isFilled = classifier.isFilled(gray, cellRect, thresholdFilled)
                dump?.save(gray, cellRect, region, "c$c", "$r", thresholdFilled)
                if (isFilled) {
                    filledRow = r
                    fillCount++
                }

                val globalCenter = Point(globalRect.x + c * cellW + cellW / 2.0, globalRect.y + r * cellH + cellH / 2.0)
                bubbles.add(Pair(globalCenter, isFilled))

                cell.release()
                maskedCell.release()
            }

            val isColError = fillCount != 1
            if (isColError) hasError = true else result.append(filledRow)

            // VẼ GIAO DIỆN SBD VÀ MÃ ĐỀ NGAY TRÊN OPENCV
            for (bubble in bubbles) {
                if (bubble.second) {
                    val color = if (isColError) Scalar(0.0, 255.0, 255.0) else Scalar(0.0, 255.0, 0.0)
                    Imgproc.circle(colorMat, bubble.first, radius, color, 3)
                } else {
                    Imgproc.circle(colorMat, bubble.first, radius, Scalar(255.0, 255.0, 255.0), 1)
                }
            }
        }
        mask.release()
        return if (hasError) null else result.toString()
    }

    private fun readAnswers(
        binaryRoi: Mat, colorMat: Mat, globalRect: Rect, startQ: Int, endQ: Int,
        gray: Mat, dump: BubbleDatasetDumper.Session?
    ): List<QuestionResult> {
        val rows = endQ - startQ + 1
        val cols = 4
        val cellW = binaryRoi.width().toDouble() / cols
        val cellH = binaryRoi.height().toDouble() / rows
        val radius = (Math.min(cellW, cellH) * 0.36).toInt()
        val circleArea = Math.PI * radius * radius

        val mask = Mat.zeros(Size(cellW, cellH), CvType.CV_8UC1)
        Imgproc.circle(mask, Point(cellW / 2.0, cellH / 2.0), radius, Scalar(255.0), -1)

        val options = listOf("A", "B", "C", "D")
        val results = mutableListOf<QuestionResult>()

        for (r in 0 until rows) {
            var selectedAns: String? = null
            var fillCount = 0
            val bubbles = mutableListOf<BubbleInfo>()

            for (c in 0 until cols) {
                val cell = Mat(binaryRoi, Rect((c * cellW).toInt(), (r * cellH).toInt(), cellW.toInt(), cellH.toInt()))
                val maskedCell = Mat()
                Core.bitwise_and(cell, mask, maskedCell)

                val thresholdFilled = Core.countNonZero(maskedCell) > circleArea * 0.50
                val cellRect = Rect(globalRect.x + (c * cellW).toInt(), globalRect.y + (r * cellH).toInt(), cellW.toInt(), cellH.toInt())
                val isFilled = classifier.isFilled(gray, cellRect, thresholdFilled)
                dump?.save(gray, cellRect, "ans", "q${startQ + r}", options[c], thresholdFilled)
                if (isFilled) {
                    selectedAns = options[c]
                    fillCount++
                }

                val cx = (globalRect.x + c * cellW + cellW / 2.0).toFloat()
                val cy = (globalRect.y + r * cellH + cellH / 2.0).toFloat()
                bubbles.add(BubbleInfo(cx, cy, radius.toFloat(), isFilled))

                cell.release()
                maskedCell.release()
            }

            val isError = fillCount > 1
            results.add(QuestionResult(startQ + r, if (fillCount != 1) null else selectedAns, isError, bubbles))
        }
        mask.release()
        return results
    }
}
