package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import android.util.Log
import com.example.quizmark.data.model.AI_TEMPLATE_ID
import com.example.quizmark.data.model.AiExtractedQuestion
import com.example.quizmark.data.model.DetectedAiBubble
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class OfflineDigitGridResult(
    val digits: String?,
    val hasBlankColumn: Boolean,
    val hasDuplicateColumn: Boolean,
    val columnCount: Int
)

data class OfflineSheetExtractionResult(
    val questions: Map<Int, AiExtractedQuestion>,
    val sbdGrid: OfflineDigitGridResult? = null,
    val examCodeGrid: OfflineDigitGridResult? = null,
    val usedYoloLayout: Boolean = false
)

/**
 * Bộ tách lưới ô trắc nghiệm 100% offline trên ảnh gốc độ phân giải cao:
 * 1. Chuẩn hóa ánh sáng nền giấy về ~245 (Illumination Normalization — khớp 100% quizmark-ml/src/data.py)
 *    để khử bóng tối phòng học và làm rõ nét tô bút chì 2B nhạt.
 * 2. Chế độ ưu tiên: dùng các vùng `answer_block`, `sbd_grid`, `exam_code_grid` từ YOLO11n (`omr_layout_v1.onnx`),
 *    hỗ trợ cả ô tròn, ô bầu dục và ô vuông.
 * 3. Chế độ dự phòng tự động (Auto-Grid Fallback): khi chưa chép `omr_layout_v1.onnx` vào APK hoặc YOLO
 *    không bắt đủ vùng, OpenCV tự dò toàn bộ khối 4 cột đáp án và lưới số 0-9 (SBD/Mã đề) + bù nghiêng tuyến tính.
 */
object OfflineBubbleGridExtractor {
    private const val TAG = "OfflineBubbleExtractor"
    private val CHOICES = listOf("A", "B", "C", "D")
    private const val TARGET_BG = 245.0
    private const val SIGMA_DIVISOR = 25.0
    private const val TARGET_RADIUS_RATIO = 0.38 // Khớp r = 0.38 * w trong quizmark-ml

    private data class BubbleBlob(
        val cx: Double,
        val cy: Double,
        val radius: Double
    )

    private data class HorizontalRun(
        val cols: Int,
        val xCenter: Double,
        val yCenter: Double,
        val blobs: List<BubbleBlob>
    )

    private data class AutoBlock(
        val cols: Int,
        val rawRuns: List<HorizontalRun>,
        val rowCount: Int,
        val medianDy: Double,
        val xCenter: Double,
        val yStart: Double,
        val yEnd: Double,
        val colFits: List<Pair<Double, Double>> // slope a, intercept b: x(y) = a * y + b
    )

    private data class GridCellGeom(
        val cx: Double,
        val cy: Double,
        val radius: Double,
        val cropRect: Rect,
        val measurement: RawBubbleMeasurement
    )

    fun extract(
        sourceBitmap: Bitmap,
        questionCount: Int,
        layoutBoxes: List<DetectedLayoutBox>,
        classifier: OnnxBubbleClassifier?
    ): OfflineSheetExtractionResult {
        if (questionCount <= 0 || sourceBitmap.width < 64 || sourceBitmap.height < 64) {
            return OfflineSheetExtractionResult(emptyMap())
        }

        val colorMat = Mat()
        var grayMat: Mat? = null
        var normMat: Mat? = null
        return try {
            Utils.bitmapToMat(sourceBitmap, colorMat)
            grayMat = Mat()
            Imgproc.cvtColor(colorMat, grayMat, Imgproc.COLOR_RGBA2GRAY)
            normMat = normalizeIllumination(grayMat)

            val dump = BubbleDatasetDumper.beginSheet(templateId = AI_TEMPLATE_ID)
            val isV2 = classifier?.isV2NormalizedModel == true

            val yoloAnswers = layoutBoxes.filter { it.regionClass == LayoutRegionClass.ANSWER_BLOCK }
            val yoloSbd = layoutBoxes
                .filter { it.regionClass == LayoutRegionClass.SBD_GRID }
                .maxByOrNull { it.confidence }
            val yoloCode = layoutBoxes
                .filter { it.regionClass == LayoutRegionClass.EXAM_CODE_GRID }
                .maxByOrNull { it.confidence }

            var extractedQuestions: Map<Int, AiExtractedQuestion> = emptyMap()
            var sbdResult: OfflineDigitGridResult? = null
            var codeResult: OfflineDigitGridResult? = null
            var usedYolo = false

            // Nhánh 1: Nếu có vùng từ YOLO11n -> tách chính xác theo từng box YOLO (hỗ trợ cả ô tròn & ô vuông)
            if (yoloAnswers.isNotEmpty()) {
                val sortedBlocks = sortLayoutBlocksReadingOrder(yoloAnswers)
                val yoloQuestions = extractAnswerBlocksFromYolo(
                    normMat = normMat,
                    yoloBlocks = sortedBlocks,
                    questionCount = questionCount,
                    classifier = classifier,
                    isV2 = isV2,
                    dump = dump
                )
                if (yoloQuestions.size >= max(1, (questionCount * 0.7).roundToInt())) {
                    extractedQuestions = yoloQuestions
                    usedYolo = true
                }
            }
            if (yoloSbd != null) {
                sbdResult = extractDigitGridFromYolo(normMat, yoloSbd, "sbd", classifier, isV2, dump)
            }
            if (yoloCode != null) {
                codeResult = extractDigitGridFromYolo(normMat, yoloCode, "code", classifier, isV2, dump)
            }

            // Nhánh 2: Auto-Grid Fallback bằng OpenCV (chạy khi chưa có omr_layout_v1.onnx hoặc YOLO bắt thiếu)
            if (extractedQuestions.isEmpty() || sbdResult == null || codeResult == null) {
                val autoResult = extractAutoGrids(
                    normMat = normMat,
                    questionCount = questionCount,
                    classifier = classifier,
                    isV2 = isV2,
                    needAnswers = extractedQuestions.isEmpty(),
                    needSbd = sbdResult == null,
                    needCode = codeResult == null,
                    dump = dump
                )
                if (extractedQuestions.isEmpty()) {
                    extractedQuestions = autoResult.questions
                }
                if (sbdResult == null) {
                    sbdResult = autoResult.sbdGrid
                }
                if (codeResult == null) {
                    codeResult = autoResult.examCodeGrid
                }
            }

            OfflineSheetExtractionResult(
                questions = extractedQuestions,
                sbdGrid = sbdResult,
                examCodeGrid = codeResult,
                usedYoloLayout = usedYolo
            )
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khi tách lưới ô trắc nghiệm offline", e)
            OfflineSheetExtractionResult(emptyMap())
        } finally {
            normMat?.release()
            grayMat?.release()
            colorMat.release()
        }
    }

    /**
     * Chuẩn hóa ánh sáng nền giấy: khớp 100% `normalize_illumination` trong `quizmark-ml/src/data.py`.
     */
    fun normalizeIllumination(grayMat: Mat): Mat {
        val h = grayMat.rows()
        val w = grayMat.cols()
        val sigma = max(15.0, min(h, w) / SIGMA_DIVISOR)

        val bg = Mat()
        val grayF = Mat()
        val bgF = Mat()
        val ratio = Mat()
        val out = Mat()
        try {
            Imgproc.GaussianBlur(grayMat, bg, Size(0.0, 0.0), sigma, sigma)
            grayMat.convertTo(grayF, CvType.CV_32F)
            bg.convertTo(bgF, CvType.CV_32F)
            Core.max(bgF, Scalar(1.0), bgF)
            Core.divide(grayF, bgF, ratio, TARGET_BG)
            ratio.convertTo(out, CvType.CV_8UC1)
            return out
        } finally {
            ratio.release()
            bgF.release()
            grayF.release()
            bg.release()
        }
    }

    // ==================== NHÁNH 1: TÁCH THEO BOX YOLO11n ====================

    private fun sortLayoutBlocksReadingOrder(blocks: List<DetectedLayoutBox>): List<DetectedLayoutBox> {
        if (blocks.size <= 1) return blocks
        // Gom các khối cùng hàng ngang (trùng nhau >40% theo trục Y) rồi sắp xếp trái→phải trong từng tầng
        val byTop = blocks.sortedBy { it.top }
        val tiers = ArrayList<MutableList<DetectedLayoutBox>>()
        for (b in byTop) {
            val matchedTier = tiers.firstOrNull { tier ->
                val refTop = tier.map { it.top }.average()
                val refBot = tier.map { it.bottom }.average()
                val overlap = (min(refBot, b.bottom.toDouble()) - max(refTop, b.top.toDouble())).coerceAtLeast(0.0)
                val minH = min(refBot - refTop, b.height.toDouble()).coerceAtLeast(1.0)
                overlap / minH > 0.35
            }
            if (matchedTier != null) {
                matchedTier.add(b)
            } else {
                tiers.add(mutableListOf(b))
            }
        }
        return tiers.flatMap { tier -> tier.sortedBy { it.left } }
    }

    private fun extractAnswerBlocksFromYolo(
        normMat: Mat,
        yoloBlocks: List<DetectedLayoutBox>,
        questionCount: Int,
        classifier: OnnxBubbleClassifier?,
        isV2: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): Map<Int, AiExtractedQuestion> {
        val imgW = normMat.cols()
        val imgH = normMat.rows()
        val rowAllocation = allocateRowsAcrossBlocks(normMat, yoloBlocks, questionCount)

        val rowGeoms = ArrayList<Pair<Int, List<GridCellGeom>>>()
        var currentQ = 1
        for (bIdx in yoloBlocks.indices) {
            val box = yoloBlocks[bIdx]
            val rows = rowAllocation[bIdx]
            if (rows <= 0) continue

            val rect = boxToRect(box, imgW, imgH)
            if (rect.width < 24 || rect.height < 24) {
                currentQ += rows
                continue
            }

            val localBlobs = detectBubbleBlobsInRoi(normMat, rect)
            val cellW = rect.width.toDouble() / 4.0
            val cellH = rect.height.toDouble() / rows.toDouble()
            val minSide = min(cellW, cellH)
            val nomR = (minSide * TARGET_RADIUS_RATIO).coerceAtLeast(4.0)
            val maxSnap = minSide * 0.42

            for (r in 0 until rows) {
                if (currentQ > questionCount) break
                val cells = ArrayList<GridCellGeom>(4)
                for (c in 0 until 4) {
                    val nomCx = rect.x + (c + 0.5) * cellW
                    val nomCy = rect.y + (r + 0.5) * cellH
                    val snapped = localBlobs
                        .minByOrNull { hypot(it.cx - nomCx, it.cy - nomCy) }
                        ?.takeIf { hypot(it.cx - nomCx, it.cy - nomCy) <= maxSnap }
                    val cx = snapped?.cx ?: nomCx
                    val cy = snapped?.cy ?: nomCy
                    val rad = (snapped?.radius ?: nomR).coerceIn(minSide * 0.25, minSide * 0.46)
                    val cropRect = makeCellCropRect(cx, cy, rad, imgW, imgH) ?: continue
                    val m = measureCell(normMat, cropRect, classifier)
                    cells.add(GridCellGeom(cx, cy, rad, cropRect, m))
                }
                if (cells.size == 4) {
                    rowGeoms.add(currentQ to cells)
                }
                currentQ++
            }
        }

        return scoreAndBuildQuestions(normMat, rowGeoms, isV2, dump)
    }

    private fun allocateRowsAcrossBlocks(
        normMat: Mat,
        blocks: List<DetectedLayoutBox>,
        questionCount: Int
    ): IntArray {
        val n = blocks.size
        if (n == 1) return intArrayOf(questionCount)

        // Thử ước lượng tỷ lệ chiều cao các khối (ví dụ 35 câu -> 18 & 17, 20 câu -> 10 & 10)
        val heights = blocks.map { it.height.toDouble().coerceAtLeast(1.0) }
        val totalH = heights.sum()
        val est = IntArray(n) { i ->
            max(1, ((heights[i] / totalH) * questionCount).roundToInt())
        }
        var diff = questionCount - est.sum()
        // Nếu gần đều (tất cả khối trừ khối cuối chênh chiều cao < 8%) -> chia chuẩn ceil(Q / n)
        val firstH = heights.first()
        val allExceptLastEqual = heights.dropLast(1).all { abs(it - firstH) / firstH < 0.08 }
        if (allExceptLastEqual && heights.last() <= firstH * 1.08) {
            val base = ceil(questionCount.toDouble() / n.toDouble()).toInt()
            var rem = questionCount
            for (i in 0 until n) {
                val take = min(base, rem).coerceAtLeast(0)
                est[i] = take
                rem -= take
            }
            return est
        }

        // Điều chỉnh phần dư vào khối lớn nhất / cuối cùng
        var guard = 0
        while (diff != 0 && guard < 100) {
            val idx = if (diff > 0) est.indices.maxByOrNull { heights[it] } ?: 0
            else est.indices.maxByOrNull { est[it] } ?: 0
            if (diff > 0) {
                est[idx]++
                diff--
            } else if (est[idx] > 1) {
                est[idx]--
                diff++
            }
            guard++
        }
        return est
    }

    private fun extractDigitGridFromYolo(
        normMat: Mat,
        box: DetectedLayoutBox,
        regionTag: String,
        classifier: OnnxBubbleClassifier?,
        isV2: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): OfflineDigitGridResult? {
        val imgW = normMat.cols()
        val imgH = normMat.rows()
        val rect = boxToRect(box, imgW, imgH)
        if (rect.width < 20 || rect.height < 50) return null

        val localBlobs = detectBubbleBlobsInRoi(normMat, rect)
        val estCols = estimateDigitColumns(rect, localBlobs)
        if (estCols !in 2..8) return null

        val cellW = rect.width.toDouble() / estCols.toDouble()
        val cellH = rect.height.toDouble() / 10.0
        val minSide = min(cellW, cellH)
        val nomR = (minSide * TARGET_RADIUS_RATIO).coerceAtLeast(4.0)
        val maxSnap = minSide * 0.42

        val colGroups = ArrayList<List<RawBubbleMeasurement>>(estCols)
        val colRects = ArrayList<List<Rect>>(estCols)

        for (c in 0 until estCols) {
            val colMeasurements = ArrayList<RawBubbleMeasurement>(10)
            val rectsForCol = ArrayList<Rect>(10)
            for (r in 0 until 10) {
                val nomCx = rect.x + (c + 0.5) * cellW
                val nomCy = rect.y + (r + 0.5) * cellH
                val snapped = localBlobs
                    .minByOrNull { hypot(it.cx - nomCx, it.cy - nomCy) }
                    ?.takeIf { hypot(it.cx - nomCx, it.cy - nomCy) <= maxSnap }
                val cx = snapped?.cx ?: nomCx
                val cy = snapped?.cy ?: nomCy
                val rad = (snapped?.radius ?: nomR).coerceIn(minSide * 0.25, minSide * 0.46)
                val cropRect = makeCellCropRect(cx, cy, rad, imgW, imgH) ?: return null
                colMeasurements.add(measureCell(normMat, cropRect, classifier))
                rectsForCol.add(cropRect)
            }
            colGroups.add(colMeasurements)
            colRects.add(rectsForCol)
        }

        return scoreDigitGrid(normMat, colGroups, colRects, regionTag, isV2, dump)
    }

    private fun estimateDigitColumns(rect: Rect, blobs: List<BubbleBlob>): Int {
        val rowPitch = rect.height / 10.0
        val aspectEstimate = (rect.width / rowPitch).roundToInt().coerceIn(2, 8)
        if (blobs.size < 10) return aspectEstimate

        // Gom cụm trục X theo khoảng cách 0.55 * rowPitch để đếm chính xác số cột
        val sortedX = blobs.map { it.cx }.sorted()
        val clusters = ArrayList<MutableList<Double>>()
        for (x in sortedX) {
            val last = clusters.lastOrNull()
            if (last == null || abs(x - last.average()) > rowPitch * 0.52) {
                clusters.add(mutableListOf(x))
            } else {
                last.add(x)
            }
        }
        val validClusters = clusters.count { it.size >= 3 }
        return if (validClusters in 2..8) validClusters else aspectEstimate
    }

    // ==================== NHÁNH 2: AUTO-GRID FALLBACK BẰNG OPENCV ====================

    private fun extractAutoGrids(
        normMat: Mat,
        questionCount: Int,
        classifier: OnnxBubbleClassifier?,
        isV2: Boolean,
        needAnswers: Boolean,
        needSbd: Boolean,
        needCode: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): OfflineSheetExtractionResult {
        val imgH = normMat.rows()
        val imgW = normMat.cols()
        val allBlobs = detectBubbleBlobsInRoi(normMat, Rect(0, 0, imgW, imgH))
        if (allBlobs.size < 12) return OfflineSheetExtractionResult(emptyMap())

        val medR = median(allBlobs.map { it.radius })
        val filtered = allBlobs.filter { it.radius in (0.62 * medR)..(1.48 * medR) }
        if (filtered.size < 12) return OfflineSheetExtractionResult(emptyMap())

        // Gom thành các hàng ngang theo trục Y
        val yGroups = ArrayList<MutableList<BubbleBlob>>()
        for (b in filtered.sortedBy { it.cy }) {
            val target = yGroups.firstOrNull { g -> abs(b.cy - g.map { it.cy }.average()) < medR * 0.95 }
            if (target != null) target.add(b) else yGroups.add(mutableListOf(b))
        }

        // Trong mỗi hàng ngang, tách thành các cụm liên tiếp 2..8 ô đều nhau (bước ngang 1.5..4.5 * r)
        val runs = ArrayList<HorizontalRun>()
        for (g in yGroups) {
            val sorted = g.sortedBy { it.cx }
            val subClusters = ArrayList<MutableList<BubbleBlob>>()
            for (b in sorted) {
                val last = subClusters.lastOrNull()
                if (last == null || (b.cx - last.last().cx) > medR * 4.5) {
                    subClusters.add(mutableListOf(b))
                } else {
                    last.add(b)
                }
            }
            for (s in subClusters) {
                if (s.size in 2..8) {
                    val dxs = (0 until s.size - 1).map { s[it + 1].cx - s[it].cx }
                    val minDx = dxs.minOrNull() ?: continue
                    val maxDx = dxs.maxOrNull() ?: continue
                    if (minDx > medR * 1.45 && maxDx < medR * 4.5 && (dxs.size == 1 || maxDx / minDx < 1.50)) {
                        runs.add(
                            HorizontalRun(
                                cols = s.size,
                                xCenter = s.map { it.cx }.average(),
                                yCenter = s.map { it.cy }.average(),
                                blobs = s
                            )
                        )
                    }
                }
            }
        }

        // Gom các hàng cùng số cột thành từng khối dọc liên tục (chống gộp 2 khối xếp chồng cách xa nhau)
        val rawBlocks = ArrayList<MutableList<HorizontalRun>>()
        for (r in runs.sortedWith(compareBy<HorizontalRun> { it.cols }.thenBy { it.xCenter }.thenBy { it.yCenter })) {
            val target = rawBlocks.firstOrNull { b ->
                b.first().cols == r.cols &&
                    abs(r.xCenter - b.map { it.xCenter }.average()) < medR * 2.6 &&
                    abs(r.yCenter - b.maxOf { it.yCenter }) < medR * 11.0
            }
            if (target != null) target.add(r) else rawBlocks.add(mutableListOf(r))
        }

        val autoBlocks = rawBlocks.mapNotNull { buildAutoBlock(it) }
        if (autoBlocks.isEmpty()) return OfflineSheetExtractionResult(emptyMap())

        // Phân loại khối số 0-9 (SBD / Mã đề) và khối đáp án 4 cột (A-B-C-D)
        val nonFourDigitBlocks = autoBlocks.filter { it.cols != 4 && it.rowCount in 9..10 && it.yStart < imgH * 0.55 }
        val fourColBlocks = autoBlocks.filter { it.cols == 4 }.toMutableList()

        // Trường hợp hiếm: SBD hoặc Mã đề có đúng 4 cột nằm hẳn ở nửa trên tách biệt các khối đáp án phía dưới
        val extraFourDigitBlocks = ArrayList<AutoBlock>()
        if (fourColBlocks.sumOf { it.rowCount } >= questionCount + 9) {
            val topTen = fourColBlocks
                .filter { it.rowCount in 9..10 && it.yStart < imgH * 0.45 }
                .minByOrNull { it.yStart }
            if (topTen != null) {
                val others = fourColBlocks.filter { it !== topTen }
                val minOtherY = others.minOfOrNull { it.yStart } ?: Double.MAX_VALUE
                if (topTen.yEnd < minOtherY - medR) {
                    extraFourDigitBlocks.add(topTen)
                    fourColBlocks.remove(topTen)
                }
            }
        }

        val digitCandidates = (nonFourDigitBlocks + extraFourDigitBlocks).sortedBy { it.xCenter }
        var sbdBlock: AutoBlock? = null
        var codeBlock: AutoBlock? = null
        if (digitCandidates.size >= 2) {
            // Khối nhiều cột hơn là SBD (thường 5-8 cột), khối ít cột hơn là Mã đề (thường 2-4 cột);
            // nếu cùng số cột thì trái = SBD, phải = Mã đề.
            val byColsDesc = digitCandidates.sortedWith(compareByDescending<AutoBlock> { it.cols }.thenBy { it.xCenter })
            sbdBlock = byColsDesc[0]
            codeBlock = byColsDesc[1]
        } else if (digitCandidates.size == 1) {
            val only = digitCandidates.first()
            if (only.cols >= 5) sbdBlock = only else codeBlock = only
        }

        var sbdGrid: OfflineDigitGridResult? = null
        if (needSbd && sbdBlock != null) {
            sbdGrid = extractDigitGridFromAutoBlock(normMat, sbdBlock, medR, "sbd", classifier, isV2, dump)
        }
        var codeGrid: OfflineDigitGridResult? = null
        if (needCode && codeBlock != null) {
            codeGrid = extractDigitGridFromAutoBlock(normMat, codeBlock, medR, "code", classifier, isV2, dump)
        }

        val questions = if (needAnswers && fourColBlocks.isNotEmpty()) {
            val orderedAnswerBlocks = sortAutoBlocksReadingOrder(fourColBlocks)
            val rowGeoms = ArrayList<Pair<Int, List<GridCellGeom>>>()
            var qNum = 1
            for (blk in orderedAnswerBlocks) {
                for (r in 0 until blk.rowCount) {
                    if (qNum > questionCount) break
                    val ry = blk.yStart + r * blk.medianDy
                    val cells = ArrayList<GridCellGeom>(4)
                    for (c in 0 until 4) {
                        val (a, b) = blk.colFits[c]
                        val cx = a * ry + b
                        val cropRect = makeCellCropRect(cx, ry, medR, imgW, imgH) ?: continue
                        val m = measureCell(normMat, cropRect, classifier)
                        cells.add(GridCellGeom(cx, ry, medR, cropRect, m))
                    }
                    if (cells.size == 4) {
                        rowGeoms.add(qNum to cells)
                    }
                    qNum++
                }
            }
            scoreAndBuildQuestions(normMat, rowGeoms, isV2, dump)
        } else {
            emptyMap()
        }

        return OfflineSheetExtractionResult(
            questions = questions,
            sbdGrid = sbdGrid,
            examCodeGrid = codeGrid,
            usedYoloLayout = false
        )
    }

    private fun buildAutoBlock(rawRuns: List<HorizontalRun>): AutoBlock? {
        if (rawRuns.size < 3) return null
        val sorted = rawRuns.sortedBy { it.yCenter }
        val ys = sorted.map { it.yCenter }
        val dys = (0 until ys.size - 1).map { ys[it + 1] - ys[it] }.filter { it > 4.0 }
        if (dys.isEmpty()) return null
        val medDy = median(dys)
        val nRows = ((ys.last() - ys.first()) / medDy).roundToInt() + 1
        if (nRows < 3 || nRows > 60) return null

        val cols = sorted.first().cols
        val fits = (0 until cols).map { c ->
            val ptsY = sorted.map { it.blobs[c].cy }
            val ptsX = sorted.map { it.blobs[c].cx }
            fitLineXvsY(ptsY, ptsX)
        }
        return AutoBlock(
            cols = cols,
            rawRuns = sorted,
            rowCount = nRows,
            medianDy = medDy,
            xCenter = sorted.map { it.xCenter }.average(),
            yStart = ys.first(),
            yEnd = ys.last(),
            colFits = fits
        )
    }

    private fun sortAutoBlocksReadingOrder(blocks: List<AutoBlock>): List<AutoBlock> {
        val byTop = blocks.sortedBy { it.yStart }
        val tiers = ArrayList<MutableList<AutoBlock>>()
        for (b in byTop) {
            val matched = tiers.firstOrNull { tier ->
                val refTop = tier.map { it.yStart }.average()
                val refBot = tier.map { it.yEnd }.average()
                val overlap = (min(refBot, b.yEnd) - max(refTop, b.yStart)).coerceAtLeast(0.0)
                val minH = min(refBot - refTop, b.yEnd - b.yStart).coerceAtLeast(1.0)
                overlap / minH > 0.35
            }
            if (matched != null) matched.add(b) else tiers.add(mutableListOf(b))
        }
        return tiers.flatMap { tier -> tier.sortedBy { it.xCenter } }
    }

    private fun extractDigitGridFromAutoBlock(
        normMat: Mat,
        block: AutoBlock,
        medR: Double,
        regionTag: String,
        classifier: OnnxBubbleClassifier?,
        isV2: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): OfflineDigitGridResult? {
        val imgW = normMat.cols()
        val imgH = normMat.rows()
        val colGroups = ArrayList<List<RawBubbleMeasurement>>(block.cols)
        val colRects = ArrayList<List<Rect>>(block.cols)

        // Luôn nội suy đúng 10 hàng 0..9 từ yStart với bước medianDy
        for (c in 0 until block.cols) {
            val (a, b) = block.colFits[c]
            val colM = ArrayList<RawBubbleMeasurement>(10)
            val rects = ArrayList<Rect>(10)
            for (r in 0 until 10) {
                val ry = block.yStart + r * block.medianDy
                val cx = a * ry + b
                val cropRect = makeCellCropRect(cx, ry, medR, imgW, imgH) ?: return null
                colM.add(measureCell(normMat, cropRect, classifier))
                rects.add(cropRect)
            }
            colGroups.add(colM)
            colRects.add(rects)
        }

        return scoreDigitGrid(normMat, colGroups, colRects, regionTag, isV2, dump)
    }

    // ==================== PHÁT HIỆN Ô TRÒN / BẦU DỤC / VUÔNG & ĐO ĐỘ ĐẬM ====================

    /**
     * Phát hiện cả ô tròn, bầu dục lẫn ô vuông trong vùng ROI (dùng tỷ lệ cạnh + diện tích/độ tròn mở rộng).
     */
    private fun detectBubbleBlobsInRoi(normMat: Mat, roi: Rect): List<BubbleBlob> {
        val sub = Mat(normMat, roi)
        val blur = Mat()
        val th = Mat()
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        try {
            Imgproc.GaussianBlur(sub, blur, Size(3.0, 3.0), 0.0)
            val blockSize = ((min(normMat.cols(), normMat.rows()) * 0.022).roundToInt().coerceIn(19, 41)) or 1
            Imgproc.adaptiveThreshold(
                blur,
                th,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                blockSize,
                7.0
            )
            Imgproc.findContours(th, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)

            val minPage = min(normMat.cols(), normMat.rows()).toDouble()
            val minDim = max(10.0, minPage * 0.011)
            val maxDim = minPage * 0.068

            val raw = ArrayList<BubbleBlob>()
            for (cnt in contours) {
                val br = Imgproc.boundingRect(cnt)
                if (br.width < minDim || br.width > maxDim || br.height < minDim || br.height > maxDim) {
                    continue
                }
                val aspect = br.width.toDouble() / br.height.toDouble()
                if (aspect < 0.65 || aspect > 1.55) continue

                val area = Imgproc.contourArea(cnt)
                val perim = Imgproc.arcLength(org.opencv.core.MatOfPoint2f(*cnt.toArray()), true)
                if (perim <= 0.0) continue
                val circularity = 4.0 * Math.PI * area / (perim * perim)
                val extent = area / (br.width.toDouble() * br.height.toDouble())
                // Chấp nhận cả ô tròn/bầu dục (circularity >= 0.56) lẫn ô vuông (extent >= 0.62, circularity >= 0.48)
                val isCircleLike = circularity >= 0.56
                val isSquareLike = circularity >= 0.48 && extent >= 0.62
                if (!isCircleLike && !isSquareLike) continue

                raw.add(
                    BubbleBlob(
                        cx = roi.x + br.x + br.width / 2.0,
                        cy = roi.y + br.y + br.height / 2.0,
                        radius = (br.width + br.height) / 4.0
                    )
                )
            }

            // Loại trùng viền trong/viền ngoài của cùng 1 ô
            val dedup = ArrayList<BubbleBlob>(raw.size)
            for (c in raw.sortedByDescending { it.radius }) {
                val dup = dedup.any { abs(c.cx - it.cx) <= c.radius * 0.85 && abs(c.cy - it.cy) <= c.radius * 0.85 }
                if (!dup) dedup.add(c)
            }
            return dedup
        } finally {
            contours.forEach { it.release() }
            hierarchy.release()
            th.release()
            blur.release()
            sub.release()
        }
    }

    private fun measureCell(
        normMat: Mat,
        cropRect: Rect,
        classifier: OnnxBubbleClassifier?
    ): RawBubbleMeasurement {
        val cell = Mat(normMat, cropRect)
        val mask = Mat.zeros(Size(cropRect.width.toDouble(), cropRect.height.toDouble()), CvType.CV_8UC1)
        val darkness = try {
            val innerR = (min(cropRect.width, cropRect.height) * 0.27).roundToInt().coerceAtLeast(2)
            Imgproc.circle(
                mask,
                org.opencv.core.Point(cropRect.width / 2.0, cropRect.height / 2.0),
                innerR,
                Scalar(255.0),
                -1
            )
            val meanVal = Core.mean(cell, mask).`val`[0]
            TARGET_BG - meanVal
        } finally {
            mask.release()
            cell.release()
        }
        val probs = classifier?.classifyCellProbs(normMat, cropRect)
        return RawBubbleMeasurement(darkness = darkness, onnxProbs = probs)
    }

    private fun scoreAndBuildQuestions(
        normMat: Mat,
        rowGeoms: List<Pair<Int, List<GridCellGeom>>>,
        isV2: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): Map<Int, AiExtractedQuestion> {
        if (rowGeoms.isEmpty()) return emptyMap()
        val measurementGroups = rowGeoms.map { (_, cells) -> cells.map { it.measurement } }
        val scored = SheetRelativeDarknessScorer.scoreGroups(
            groups = measurementGroups,
            isV2NormalizedModel = isV2,
            emptyPercentile = 0.40,
            minAbsoluteDelta = 13.0
        )

        val output = LinkedHashMap<Int, AiExtractedQuestion>(rowGeoms.size)
        for (i in rowGeoms.indices) {
            val (qNum, cells) = rowGeoms[i]
            val rowScore = scored[i]
            val bubbles = ArrayList<DetectedAiBubble>(4)
            for (c in 0 until 4) {
                val geom = cells[c]
                val state = rowScore.states[c]
                dump?.save(normMat, geom.cropRect, "ans", "q$qNum", CHOICES[c], state == BubbleState.FILLED)
                bubbles.add(
                    DetectedAiBubble(
                        questionNumber = qNum,
                        choice = CHOICES[c],
                        cx = geom.cx.toFloat(),
                        cy = geom.cy.toFloat(),
                        radius = geom.radius.toFloat(),
                        state = state
                    )
                )
            }
            val selectedAns = rowScore.selectedIndex?.let { CHOICES[it] }
            output[qNum] = AiExtractedQuestion(
                questionNumber = qNum,
                selectedAnswer = selectedAns,
                isError = rowScore.isDuplicateError,
                bubbles = bubbles
            )
        }
        return output
    }

    private fun scoreDigitGrid(
        normMat: Mat,
        colGroups: List<List<RawBubbleMeasurement>>,
        colRects: List<List<Rect>>,
        regionTag: String,
        isV2: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): OfflineDigitGridResult {
        val scoredCols = SheetRelativeDarknessScorer.scoreGroups(
            groups = colGroups,
            isV2NormalizedModel = isV2,
            emptyPercentile = 0.60,
            minAbsoluteDelta = 12.0
        )
        var hasBlank = false
        var hasDuplicate = false
        val sb = StringBuilder(colGroups.size)

        for (c in scoredCols.indices) {
            val sc = scoredCols[c]
            for (r in 0 until 10) {
                dump?.save(normMat, colRects[c][r], regionTag, "c$c", r.toString(), sc.states[r] == BubbleState.FILLED)
            }
            when {
                sc.isDuplicateError -> hasDuplicate = true
                sc.selectedIndex == null -> hasBlank = true
                else -> sb.append(sc.selectedIndex)
            }
        }
        val finalDigits = if (!hasBlank && !hasDuplicate && sb.length == colGroups.size) sb.toString() else null
        return OfflineDigitGridResult(
            digits = finalDigits,
            hasBlankColumn = hasBlank,
            hasDuplicateColumn = hasDuplicate,
            columnCount = colGroups.size
        )
    }

    private fun boxToRect(box: DetectedLayoutBox, imgW: Int, imgH: Int): Rect {
        val x1 = box.left.roundToInt().coerceIn(0, imgW - 1)
        val y1 = box.top.roundToInt().coerceIn(0, imgH - 1)
        val x2 = box.right.roundToInt().coerceIn(x1 + 1, imgW)
        val y2 = box.bottom.roundToInt().coerceIn(y1 + 1, imgH)
        return Rect(x1, y1, x2 - x1, y2 - y1)
    }

    private fun makeCellCropRect(cx: Double, cy: Double, rad: Double, imgW: Int, imgH: Int): Rect? {
        val cropSide = (rad / TARGET_RADIUS_RATIO).roundToInt().coerceIn(14, max(14, min(imgW, imgH)))
        val half = cropSide / 2
        val x = (cx.roundToInt() - half).coerceIn(0, max(0, imgW - cropSide))
        val y = (cy.roundToInt() - half).coerceIn(0, max(0, imgH - cropSide))
        val w = min(cropSide, imgW - x)
        val h = min(cropSide, imgH - y)
        return if (w >= 10 && h >= 10) Rect(x, y, w, h) else null
    }

    private fun fitLineXvsY(ys: List<Double>, xs: List<Double>): Pair<Double, Double> {
        if (ys.size < 2) return 0.0 to (xs.firstOrNull() ?: 0.0)
        val meanY = ys.average()
        val meanX = xs.average()
        var num = 0.0
        var den = 0.0
        for (i in ys.indices) {
            val dy = ys[i] - meanY
            num += dy * (xs[i] - meanX)
            den += dy * dy
        }
        val a = if (den > 1e-6) (num / den).coerceIn(-0.35, 0.35) else 0.0
        val b = meanX - a * meanY
        return a to b
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }
}
