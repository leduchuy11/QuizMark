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
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class HybridDigitGridResult(
    val digits: String?,
    val hasBlankColumn: Boolean,
    val hasDuplicateColumn: Boolean,
    val columnCount: Int
)

data class HybridGridExtractionResult(
    val questions: Map<Int, AiExtractedQuestion>,
    val sbdGrid: HybridDigitGridResult? = null,
    val examCodeGrid: HybridDigitGridResult? = null
)

/**
 * Bộ tách lưới ô trắc nghiệm Hybrid cho Mẫu 6 trên ảnh gốc độ phân giải cao:
 * 1. Chuẩn hóa ánh sáng nền giấy về ~245 (Illumination Normalization — khớp 100% `quizmark-ml/src/data.py`)
 *    để khử bóng tối phòng học và nhận chuẩn nét tô bút chì 2B nhạt.
 * 2. Tự động dò các khối lưới 4 cột (A-B-C-D) và lưới số 0-9 (SBD / Mã đề) bằng OpenCV (Auto-Grid)
 *    — hoạt động ngay cả khi Gemini timeout trượt sang Groq và không trả về `answerBlocks`!
 * 3. Nếu Gemini có trả về `answerBlocks` (`box2d`) và Auto-Grid chưa bắt đủ `questionCount` câu ->
 *    kết hợp cắt thêm theo `answerBlocks` của Gemini trên ảnh đã chuẩn hóa sáng `normMat`.
 * 4. Chấm toàn bộ ô bằng `BubbleNet v2` (`bubble_classifier_v2.onnx`) + `SheetRelativeDarknessScorer`.
 * 5. Nếu ảnh là đề chữ khoanh bút bi (không có lưới ô 4 cột) -> trả về rỗng để dùng đáp án từ Gemini/Groq.
 */
object AiBubbleGridExtractor {
    private const val TAG = "AiBubbleGridExtractor"
    private val CHOICES = listOf("A", "B", "C", "D")
    private const val COLS = 4
    private const val TARGET_BG = 245.0
    private const val SIGMA_DIVISOR = 25.0
    private const val TARGET_RADIUS_RATIO = 0.38 // Khớp r = 0.38 * w trong quizmark-ml

    private data class BubbleBlob(val cx: Double, val cy: Double, val radius: Double)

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
        val colFits: List<Pair<Double, Double>>
    )

    private data class GridCellGeom(
        val cx: Double,
        val cy: Double,
        val radius: Double,
        val cropRect: Rect,
        val measurement: RawBubbleMeasurement
    )

    fun extractHybrid(
        sourceBitmap: Bitmap,
        questionCount: Int,
        geminiBlocks: List<AiAnswerBlock>?,
        classifier: OnnxBubbleClassifier?
    ): HybridGridExtractionResult {
        if (questionCount <= 0 || sourceBitmap.width < 64 || sourceBitmap.height < 64) {
            return HybridGridExtractionResult(emptyMap())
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

            // 1. Auto-Grid OpenCV: tìm tự động lưới đáp án 4 cột & lưới SBD/Mã đề 0-9 (không lệ thuộc box2d Gemini)
            val autoResult = extractAutoGrids(
                normMat = normMat,
                questionCount = questionCount,
                classifier = classifier,
                isV2 = isV2,
                dump = dump
            )

            var finalQuestions = autoResult.questions

            // 2. Nếu Auto-Grid chưa bắt đủ số câu và Gemini có trả `answerBlocks` -> bổ sung bằng `box2d` của Gemini
            if (finalQuestions.size < questionCount && !geminiBlocks.isNullOrEmpty()) {
                val geminiQuestions = extractFromGeminiBlocks(
                    normMat = normMat,
                    questionCount = questionCount,
                    blocks = geminiBlocks,
                    classifier = classifier,
                    isV2 = isV2,
                    dump = dump
                )
                if (geminiQuestions.size > finalQuestions.size) {
                    finalQuestions = geminiQuestions
                }
            }

            HybridGridExtractionResult(
                questions = finalQuestions,
                sbdGrid = autoResult.sbdGrid,
                examCodeGrid = autoResult.examCodeGrid
            )
        } catch (e: Exception) {
            Log.w(TAG, "Không thể tách lưới ô tròn bằng OpenCV, dùng dự phòng kết quả Gemini/Groq", e)
            HybridGridExtractionResult(emptyMap())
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

    // ==================== NHÁNH 1: AUTO-GRID OPENCV ====================

    private fun extractAutoGrids(
        normMat: Mat,
        questionCount: Int,
        classifier: OnnxBubbleClassifier?,
        isV2: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): HybridGridExtractionResult {
        val imgH = normMat.rows()
        val imgW = normMat.cols()
        val allBlobs = detectBubbleBlobsInRoi(normMat, Rect(0, 0, imgW, imgH))
        if (allBlobs.size < 12) return HybridGridExtractionResult(emptyMap())

        val medR = median(allBlobs.map { it.radius })
        val filtered = allBlobs.filter { it.radius in (0.62 * medR)..(1.48 * medR) }
        if (filtered.size < 12) return HybridGridExtractionResult(emptyMap())

        val yGroups = ArrayList<MutableList<BubbleBlob>>()
        for (b in filtered.sortedBy { it.cy }) {
            val target = yGroups.firstOrNull { g -> abs(b.cy - g.map { it.cy }.average()) < medR * 0.95 }
            if (target != null) target.add(b) else yGroups.add(mutableListOf(b))
        }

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
                if (s.size in 2..9) {
                    val dxs = (0 until s.size - 1).map { s[it + 1].cx - s[it].cx }
                    val minDx = dxs.minOrNull() ?: continue
                    val maxDx = dxs.maxOrNull() ?: continue
                    // Chấp nhận cả hàng có cột nhãn ⓪..⑨ hơi cách xa ở rìa (tỷ lệ tối đa 1.75)
                    if (minDx > medR * 1.45 && maxDx < medR * 4.5 && (dxs.size == 1 || maxDx / minDx < 1.75)) {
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
        if (autoBlocks.isEmpty()) return HybridGridExtractionResult(emptyMap())

        // Phân loại lưới số 0-9 (SBD / Mã đề ở nửa trên phiếu) và các khối đáp án 4 cột
        val nonFourDigitBlocks = autoBlocks.filter { it.cols != COLS && it.rowCount in 9..10 && it.yStart < imgH * 0.55 }
        val fourColBlocks = autoBlocks.filter { it.cols == COLS }.toMutableList()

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
            val byColsDesc = digitCandidates.sortedWith(compareByDescending<AutoBlock> { it.cols }.thenBy { it.xCenter })
            sbdBlock = byColsDesc[0]
            codeBlock = byColsDesc[1]
        } else if (digitCandidates.size == 1) {
            val only = digitCandidates.first()
            if (only.cols >= 5) sbdBlock = only else codeBlock = only
        }

        val sbdGrid = sbdBlock?.let { extractDigitGridFromAutoBlock(normMat, it, medR, "sbd", classifier, isV2, dump) }
        val codeGrid = codeBlock?.let { extractDigitGridFromAutoBlock(normMat, it, medR, "code", classifier, isV2, dump) }

        val questions = if (fourColBlocks.isNotEmpty()) {
            val orderedAnswerBlocks = sortAutoBlocksReadingOrder(fourColBlocks)
            val totalAutoRows = orderedAnswerBlocks.sumOf { it.rowCount }
            // Chỉ chấp nhận Auto-Grid nếu tổng số hàng hợp lý (tránh nhận nhầm bảng nhỏ trang trí trên đề chữ)
            if (totalAutoRows >= max(3, (questionCount * 0.65).roundToInt())) {
                val rowGeoms = ArrayList<Pair<Int, List<GridCellGeom>>>()
                var qNum = 1
                for (blk in orderedAnswerBlocks) {
                    for (r in 0 until blk.rowCount) {
                        if (qNum > questionCount) break
                        val ry = blk.yStart + r * blk.medianDy
                        val cells = ArrayList<GridCellGeom>(COLS)
                        for (c in 0 until COLS) {
                            val (a, b) = blk.colFits[c]
                            val cx = a * ry + b
                            val cropRect = makeCellCropRect(cx, ry, medR, imgW, imgH) ?: continue
                            val m = measureCell(normMat, cropRect, classifier)
                            cells.add(GridCellGeom(cx, ry, medR, cropRect, m))
                        }
                        if (cells.size == COLS) {
                            rowGeoms.add(qNum to cells)
                        }
                        qNum++
                    }
                }
                scoreAndBuildQuestions(normMat, rowGeoms, isV2, dump)
            } else {
                emptyMap()
            }
        } else {
            emptyMap()
        }

        return HybridGridExtractionResult(
            questions = questions,
            sbdGrid = sbdGrid,
            examCodeGrid = codeGrid
        )
    }

    // ==================== NHÁNH 2: CẮT THEO `answerBlocks` (`box2d`) TỪ GEMINI ====================

    private fun extractFromGeminiBlocks(
        normMat: Mat,
        questionCount: Int,
        blocks: List<AiAnswerBlock>,
        classifier: OnnxBubbleClassifier?,
        isV2: Boolean,
        dump: BubbleDatasetDumper.Session?
    ): Map<Int, AiExtractedQuestion> {
        val imgW = normMat.cols()
        val imgH = normMat.rows()
        val binaryMat = Mat()
        val rowGeoms = ArrayList<Pair<Int, List<GridCellGeom>>>()
        try {
            val adaptiveBlockSize = ((min(imgW, imgH) * 0.05).roundToInt().coerceIn(31, 81)) or 1
            Imgproc.adaptiveThreshold(
                normMat,
                binaryMat,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                adaptiveBlockSize,
                10.0
            )

            for (block in blocks) {
                val box = block.box2d ?: continue
                if (box.size != 4) continue
                if (block.startQuestion < 1 || block.endQuestion < block.startQuestion || block.endQuestion > questionCount) {
                    continue
                }
                val yMin = ((box[0].coerceIn(0, 1000) / 1000.0) * imgH).roundToInt().coerceIn(0, imgH - 1)
                val xMin = ((box[1].coerceIn(0, 1000) / 1000.0) * imgW).roundToInt().coerceIn(0, imgW - 1)
                val yMax = ((box[2].coerceIn(0, 1000) / 1000.0) * imgH).roundToInt().coerceIn(yMin + 1, imgH)
                val xMax = ((box[3].coerceIn(0, 1000) / 1000.0) * imgW).roundToInt().coerceIn(xMin + 1, imgW)

                val rows = block.endQuestion - block.startQuestion + 1
                val rawRect = Rect(xMin, yMin, xMax - xMin, yMax - yMin)
                val rawCellW = rawRect.width.toDouble() / COLS
                val rawCellH = rawRect.height.toDouble() / rows
                if (rawCellW < 12.0 || rawCellH < 12.0) continue
                val cellAspect = rawCellW / rawCellH
                if (cellAspect < 0.35 || cellAspect > 2.8) continue

                val searchPx = (min(rawCellW, rawCellH) * 0.35).roundToInt().coerceIn(6, 24)
                val alignedRect = GridAligner.align(binaryMat, rawRect, rows, COLS, 0.36, searchPx)
                val cellW = alignedRect.width.toDouble() / COLS
                val cellH = alignedRect.height.toDouble() / rows
                val minSide = min(cellW, cellH)
                val nomR = minSide * TARGET_RADIUS_RATIO
                val localBlobs = detectBubbleBlobsInRoi(normMat, alignedRect)
                val maxSnap = minSide * 0.38

                for (r in 0 until rows) {
                    val qNum = block.startQuestion + r
                    val cells = ArrayList<GridCellGeom>(COLS)
                    for (c in 0 until COLS) {
                        val nomCx = alignedRect.x + (c + 0.5) * cellW
                        val nomCy = alignedRect.y + (r + 0.5) * cellH
                        val snapped = localBlobs
                            .minByOrNull { hypot(it.cx - nomCx, it.cy - nomCy) }
                            ?.takeIf { hypot(it.cx - nomCx, it.cy - nomCy) <= maxSnap }
                        val cx = snapped?.cx ?: nomCx
                        val cy = snapped?.cy ?: nomCy
                        val rad = (snapped?.radius ?: nomR).coerceIn(minSide * 0.26, minSide * 0.46)
                        val cropRect = makeCellCropRect(cx, cy, rad, imgW, imgH) ?: continue
                        val m = measureCell(normMat, cropRect, classifier)
                        cells.add(GridCellGeom(cx, cy, rad, cropRect, m))
                    }
                    if (cells.size == COLS) {
                        rowGeoms.add(qNum to cells)
                    }
                }
            }
            return scoreAndBuildQuestions(normMat, rowGeoms, isV2, dump)
        } finally {
            binaryMat.release()
        }
    }

    // ==================== TIỆN ÍCH HÌNH HỌC & ĐO ĐỘ ĐẬM ====================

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
            fitLineXvsY(sorted.map { it.blobs[c].cy }, sorted.map { it.blobs[c].cx })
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
    ): HybridDigitGridResult? {
        val imgW = normMat.cols()
        val imgH = normMat.rows()
        // Tự động cắt bỏ cột nhãn hàng ⓪..⑨ ngoài cùng bên trái hoặc bên phải (nếu có)
        val midY = (block.yStart + block.yEnd) / 2.0
        val colCenters = block.colFits.map { (a, b) -> a * midY + b }
        val keptIndices = filterDigitColumnIndices(colCenters)
        if (keptIndices.size !in 2..8) return null

        val colGroups = ArrayList<List<RawBubbleMeasurement>>(keptIndices.size)
        val colRects = ArrayList<List<Rect>>(keptIndices.size)

        for (colIdx in keptIndices) {
            val (a, b) = block.colFits[colIdx]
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
        return HybridDigitGridResult(
            digits = finalDigits,
            hasBlankColumn = hasBlank,
            hasDuplicateColumn = hasDuplicate,
            columnCount = colGroups.size
        )
    }

    /**
     * Lọc bỏ cột vòng tròn đánh số thứ tự ⓪..⑨ nằm sát mép trái hoặc mép phải lưới SBD/Mã đề
     * (khoảng cách cột ngoài cùng rộng hơn bước cột bên trong >= 18%). Thuần Kotlin để unit test.
     */
    internal fun filterDigitColumnIndices(sortedCenters: List<Double>): List<Int> {
        if (sortedCenters.size <= 2) return sortedCenters.indices.toList()
        var startIdx = 0
        var endIdx = sortedCenters.lastIndex
        val gaps = (0 until sortedCenters.size - 1).map { sortedCenters[it + 1] - sortedCenters[it] }
        val medGap = median(gaps).coerceAtLeast(1.0)
        if (endIdx - startIdx >= 2 && (sortedCenters[startIdx + 1] - sortedCenters[startIdx]) > medGap * 1.18) {
            startIdx++
        }
        if (endIdx - startIdx >= 2 && (sortedCenters[endIdx] - sortedCenters[endIdx - 1]) > medGap * 1.18) {
            endIdx--
        }
        return (startIdx..endIdx).toList()
    }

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
                val perim = Imgproc.arcLength(MatOfPoint2f(*cnt.toArray()), true)
                if (perim <= 0.0) continue
                val circularity = 4.0 * Math.PI * area / (perim * perim)
                val extent = area / (br.width.toDouble() * br.height.toDouble())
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
                Point(cropRect.width / 2.0, cropRect.height / 2.0),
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
            val bubbles = ArrayList<DetectedAiBubble>(COLS)
            for (c in 0 until COLS) {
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
            output[qNum] = AiExtractedQuestion(
                questionNumber = qNum,
                selectedAnswer = rowScore.selectedIndex?.let { CHOICES[it] },
                isError = rowScore.isDuplicateError,
                bubbles = bubbles
            )
        }
        return output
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
