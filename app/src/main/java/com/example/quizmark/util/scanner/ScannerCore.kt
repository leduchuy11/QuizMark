package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ScannerCore {

    // --- THEO DÕI ĐỘ ỔN ĐỊNH CỦA 4 GÓC TRÊN LUỒNG CAMERA ---
    private var stableCount = 0
    private var lastCorners: List<Point>? = null
    private val REQUIRED_STABLE_FRAMES = 3
    private val STABILITY_WIDTH_RATIO = 0.04

    private data class MarkerCandidate(
        val cx: Double,
        val cy: Double,
        val area: Double,
        val w: Int,
        val h: Int
    )

    fun processFrame(bitmap: Bitmap): Bitmap? {
        val srcMat = Mat()
        val grayMat = Mat()
        try {
            Utils.bitmapToMat(bitmap, srcMat)
            Imgproc.cvtColor(srcMat, grayMat, Imgproc.COLOR_RGBA2GRAY)

            val currentCorners = detectExamCorners(grayMat, allowLandscapeRotation = false)
            if (currentCorners == null || currentCorners.size != 4) {
                stableCount = 0
                lastCorners = null
                return null
            }

            val maxMove = grayMat.cols() * STABILITY_WIDTH_RATIO
            if (isStable(currentCorners, maxMove)) {
                stableCount++
                lastCorners = currentCorners
            } else {
                stableCount = 1
                lastCorners = currentCorners
                return null
            }

            if (stableCount >= REQUIRED_STABLE_FRAMES) {
                stableCount = 0
                lastCorners = null
                val warpedMat = warpImage(grayMat, currentCorners)
                return try {
                    val resultBitmap = Bitmap.createBitmap(warpedMat.cols(), warpedMat.rows(), Bitmap.Config.ARGB_8888)
                    Utils.matToBitmap(warpedMat, resultBitmap)
                    resultBitmap
                } finally {
                    warpedMat.release()
                }
            }
            return null
        } finally {
            grayMat.release()
            srcMat.release()
        }
    }

    /**
     * Dùng cho ảnh tĩnh chọn từ Thư viện (hỗ trợ cả ảnh 12MP+, góc nghiêng phối cảnh mạnh và ảnh xoay ngang 90/270 độ).
     */
    fun processStaticImage(bitmap: Bitmap): Bitmap? {
        val srcMat = Mat()
        val grayMat = Mat()
        try {
            Utils.bitmapToMat(bitmap, srcMat)
            Imgproc.cvtColor(srcMat, grayMat, Imgproc.COLOR_RGBA2GRAY)

            val corners = detectExamCorners(grayMat, allowLandscapeRotation = true) ?: return null
            if (corners.size != 4) return null

            val warpedMat = warpImage(grayMat, corners)
            return try {
                val resultBitmap = Bitmap.createBitmap(warpedMat.cols(), warpedMat.rows(), Bitmap.Config.ARGB_8888)
                Utils.matToBitmap(warpedMat, resultBitmap)
                resultBitmap
            } finally {
                warpedMat.release()
            }
        } finally {
            grayMat.release()
            srcMat.release()
        }
    }

    private fun isStable(currentCorners: List<Point>, tolerancePx: Double): Boolean {
        val prev = lastCorners ?: return false
        for (i in 0 until 4) {
            if (hypot(currentCorners[i].x - prev[i].x, currentCorners[i].y - prev[i].y) > tolerancePx) {
                return false
            }
        }
        return true
    }

    private fun detectExamCorners(fullGray: Mat, allowLandscapeRotation: Boolean): List<Point>? {
        val origW = fullGray.cols()
        val origH = fullGray.rows()
        if (origW < 200 || origH < 200) return null

        val maxDim = max(origW, origH)
        val scale = if (maxDim > 1280) 1280.0 / maxDim else 1.0

        val resizedGray: Mat? = if (scale < 1.0) {
            Mat().also {
                Imgproc.resize(
                    fullGray,
                    it,
                    Size((origW * scale).roundToInt().toDouble(), (origH * scale).roundToInt().toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA
                )
            }
        } else {
            null
        }

        val gray = resizedGray ?: fullGray
        val workW = gray.cols()
        val workH = gray.rows()

        val blurred = Mat()
        val thresh = Mat()
        val hierarchy = Mat()
        val sumMat = Mat()
        val contours = ArrayList<MatOfPoint>()

        try {
            Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
            val blockSize = max(31, (min(workW, workH) * 0.055).roundToInt() or 1)
            Imgproc.adaptiveThreshold(
                blurred,
                thresh,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                blockSize,
                12.0
            )
            Imgproc.findContours(thresh, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)

            Imgproc.integral(gray, sumMat, CvType.CV_64F)
            val sumData = DoubleArray((workW + 1) * (workH + 1))
            sumMat.get(0, 0, sumData)
            val stride = workW + 1

            fun rectSum(x1: Int, y1: Int, x2: Int, y2: Int): Double {
                return sumData[y2 * stride + x2] -
                    sumData[y1 * stride + x2] -
                    sumData[y2 * stride + x1] +
                    sumData[y1 * stride + x1]
            }

            val imgArea = workW.toDouble() * workH.toDouble()
            val minArea = max(50.0, imgArea * 0.00006)
            val maxArea = imgArea * 0.015

            val rawCandidates = ArrayList<MarkerCandidate>()

            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                if (area < minArea || area > maxArea) continue

                val rect = Imgproc.boundingRect(contour)
                if (rect.width < 6 || rect.height < 6) continue

                val contourPts = contour.toArray()
                val contour2f = MatOfPoint2f(*contourPts)
                val hullIdx = MatOfInt()
                val rotW: Double
                val rotH: Double
                val hullSolid: Double
                try {
                    // Dùng minAreaRect (bất biến góc xoay) để không rớt ô vuông khi tờ giấy nghiêng >25°
                    val rotRect = Imgproc.minAreaRect(contour2f)
                    rotW = rotRect.size.width
                    rotH = rotRect.size.height
                    if (rotW < 6.0 || rotH < 6.0) continue

                    val rotAspect = max(rotW, rotH) / min(rotW, rotH)
                    if (rotAspect > 1.75) continue

                    val rotExtent = area / (rotW * rotH)
                    if (rotExtent < 0.62) continue

                    Imgproc.convexHull(contour, hullIdx)
                    val idxs = hullIdx.toArray()
                    val hullPts = Array(idxs.size) { contourPts[idxs[it]] }
                    val hullMat = MatOfPoint(*hullPts)
                    hullSolid = try {
                        val hullArea = Imgproc.contourArea(hullMat)
                        if (hullArea > 0.0) area / hullArea else 0.0
                    } finally {
                        hullMat.release()
                    }
                } finally {
                    contour2f.release()
                    hullIdx.release()
                }
                val nearEdge = rect.x <= 8 || rect.y <= 8 ||
                    (rect.x + rect.width) >= workW - 8 || (rect.y + rect.height) >= workH - 8
                if (hullSolid < (if (nearEdge) 0.72 else 0.85)) continue

                val m = Imgproc.moments(contour)
                val cx = if (m.m00 > 0.0) m.m10 / m.m00 else rect.x + rect.width / 2.0
                val cy = if (m.m00 > 0.0) m.m01 / m.m00 else rect.y + rect.height / 2.0

                val ir = max(2, (min(rotW, rotH) * 0.25).roundToInt())
                val ix1 = max(0, cx.roundToInt() - ir)
                val iy1 = max(0, cy.roundToInt() - ir)
                val ix2 = min(workW, cx.roundToInt() + ir)
                val iy2 = min(workH, cy.roundToInt() + ir)
                if (ix2 <= ix1 || iy2 <= iy1) continue
                val insideMean = rectSum(ix1, iy1, ix2, iy2) / ((ix2 - ix1) * (iy2 - iy1)).toDouble()
                if (insideMean > 110.0) continue

                val pad = max(3, (min(rect.width, rect.height) * 0.45).roundToInt())
                val ox1 = max(0, rect.x - pad)
                val oy1 = max(0, rect.y - pad)
                val ox2 = min(workW, rect.x + rect.width + pad)
                val oy2 = min(workH, rect.y + rect.height + pad)
                val ringCount = (ox2 - ox1) * (oy2 - oy1) - rect.width * rect.height
                if (ringCount <= 0) continue

                val outsideMean = (rectSum(ox1, oy1, ox2, oy2) -
                    rectSum(rect.x, rect.y, rect.x + rect.width, rect.y + rect.height)) / ringCount.toDouble()

                // Hạ ngưỡng nền ngoài xuống 65 (giữ tương phản >= 38) để không rớt ảnh bóng râm tối
                if (outsideMean < 65.0 || (outsideMean - insideMean) < 38.0) continue

                rawCandidates.add(MarkerCandidate(cx, cy, area, rect.width, rect.height))
            }

            if (rawCandidates.size < 4) return null

            rawCandidates.sortByDescending { it.area }
            val candidates = ArrayList<MarkerCandidate>()
            for (c in rawCandidates) {
                val minDist = max(c.w, c.h) * 0.6
                if (candidates.all { hypot(c.cx - it.cx, c.cy - it.cy) > minDist }) {
                    candidates.add(c)
                }
            }
            if (candidates.size < 4) return null

            val refArea = candidates[3].area
            val sizedPool = candidates.filter { it.area in (refArea * 0.35)..(refArea * 2.80) }
            val pool = if (sizedPool.size >= 4) sizedPool else candidates

            // Lấy bao lồi (Convex Hull) để bắt đúng 4 góc ngay cả khi tờ giấy xoay nghiêng 30..90 độ
            val poolPts = MatOfPoint(*pool.map { Point(it.cx, it.cy) }.toTypedArray())
            val hullIndices = MatOfInt()
            val hullCandidates: MutableList<MarkerCandidate> = try {
                Imgproc.convexHull(poolPts, hullIndices, false)
                val idxs = hullIndices.toArray()
                val hc = idxs.map { pool[it] }.toMutableList()
                if (hc.size >= 4) hc else pool.toMutableList()
            } finally {
                poolPts.release()
                hullIndices.release()
            }

            val searchList = if (hullCandidates.size > 16) {
                hullCandidates.sortedByDescending { it.area }.take(16).toMutableList()
            } else {
                hullCandidates
            }

            val meanX = searchList.sumOf { it.cx } / searchList.size
            val meanY = searchList.sumOf { it.cy } / searchList.size
            searchList.sortBy { atan2(it.cy - meanY, it.cx - meanX) }

            val minShortEdge = min(workW, workH) * 0.22
            var bestQuad: List<MarkerCandidate>? = null
            var bestEdges: DoubleArray? = null
            var bestArea = -1.0

            val n = searchList.size
            for (a in 0 until n - 3) {
                for (b in a + 1 until n - 2) {
                    for (c in b + 1 until n - 1) {
                        for (d in c + 1 until n) {
                            val quad = listOf(searchList[a], searchList[b], searchList[c], searchList[d])
                            val minA = quad.minOf { it.area }
                            val maxA = quad.maxOf { it.area }
                            if (maxA / max(minA, 1.0) > 3.5) continue

                            val edges = DoubleArray(4) { i ->
                                val nxt = quad[(i + 1) % 4]
                                hypot(nxt.cx - quad[i].cx, nxt.cy - quad[i].cy)
                            }
                            if (edges.min() < minShortEdge) continue
                            if (abs(edges[0] - edges[2]) > max(edges[0], edges[2]) * 0.26) continue
                            if (abs(edges[1] - edges[3]) > max(edges[1], edges[3]) * 0.26) continue

                            var anglesOk = true
                            for (i in 0 until 4) {
                                val prv = quad[(i + 3) % 4]
                                val cur = quad[i]
                                val nxt = quad[(i + 1) % 4]
                                val v1x = prv.cx - cur.cx
                                val v1y = prv.cy - cur.cy
                                val v2x = nxt.cx - cur.cx
                                val v2y = nxt.cy - cur.cy
                                val denom = hypot(v1x, v1y) * hypot(v2x, v2y)
                                if (denom < 1e-6) {
                                    anglesOk = false
                                    break
                                }
                                val deg = Math.toDegrees(acos(((v1x * v2x + v1y * v2y) / denom).coerceIn(-1.0, 1.0)))
                                if (deg < 68.0 || deg > 112.0) {
                                    anglesOk = false
                                    break
                                }
                            }
                            if (!anglesOk) continue

                            val avg02 = 0.5 * (edges[0] + edges[2])
                            val avg13 = 0.5 * (edges[1] + edges[3])
                            val ratio = max(avg02, avg13) / min(avg02, avg13)
                            if (ratio < 1.15 || ratio > 1.85) continue

                            var shoelace = 0.0
                            for (i in 0 until 4) {
                                val nxt = quad[(i + 1) % 4]
                                shoelace += quad[i].cx * nxt.cy - nxt.cx * quad[i].cy
                            }
                            val qArea = 0.5 * abs(shoelace)
                            if (qArea > bestArea) {
                                bestArea = qArea
                                bestQuad = quad
                                bestEdges = edges
                            }
                        }
                    }
                }
            }

            val quad = bestQuad ?: return null
            val edges = bestEdges ?: return null
            val invScale = 1.0 / scale
            var pts = quad.map { Point(it.cx * invScale, it.cy * invScale) }

            // Đảm bảo cạnh 0->1 là cạnh ngắn (rộng 800), cạnh 1->2 là cạnh dài (cao 1200)
            val avg02 = 0.5 * (edges[0] + edges[2])
            val avg13 = 0.5 * (edges[1] + edges[3])
            if (avg02 > avg13) {
                pts = listOf(pts[1], pts[2], pts[3], pts[0])
            }

            // Kiểm tra tờ giấy đang đứng dọc hay nằm ngang (> 45 độ)
            val longDx = abs((pts[3].x + pts[2].x) * 0.5 - (pts[0].x + pts[1].x) * 0.5)
            val longDy = abs((pts[3].y + pts[2].y) * 0.5 - (pts[0].y + pts[1].y) * 0.5)
            val isLandscapeSheet = longDx > longDy

            if (!isLandscapeSheet) {
                // Tờ giấy đứng dọc: 2 điểm có y nhỏ hơn là đỉnh trên
                val topY = (pts[0].y + pts[1].y) * 0.5
                val botY = (pts[2].y + pts[3].y) * 0.5
                if (topY > botY) {
                    pts = listOf(pts[2], pts[3], pts[0], pts[1])
                }
                return pts
            }

            if (!allowLandscapeRotation) return null

            // Tờ giấy bị chụp nằm ngang (90 hoặc 270 độ): chọn chiều có độ khớp lưới SBD cao hơn
            val altPts = listOf(pts[2], pts[3], pts[0], pts[1])
            return if (scoreSbdOrientation(fullGray, altPts) > scoreSbdOrientation(fullGray, pts)) {
                altPts
            } else {
                pts
            }
        } finally {
            for (c in contours) c.release()
            sumMat.release()
            hierarchy.release()
            thresh.release()
            blurred.release()
            resizedGray?.release()
        }
    }

    /**
     * Chấm điểm khớp lưới vòng tròn SBD ở nửa trên phiếu để phân biệt 90 độ thuận hay ngược kim đồng hồ.
     */
    private fun scoreSbdOrientation(fullGray: Mat, candidateCorners: List<Point>): Double {
        val warped = warpImage(fullGray, candidateCorners)
        val binary = Mat()
        return try {
            Imgproc.adaptiveThreshold(
                warped,
                binary,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV,
                51,
                10.0
            )
            // Cả 5 mẫu đều có lưới SBD 10 hàng ở một trong 3 vị trí chuẩn ở nửa trên phiếu
            val sbdSpecs = listOf(
                Triple(Rect(186, 337, 201, 381), 6, 0.38), // 20 câu
                Triple(Rect(90, 337, 198, 384), 6, 0.38),  // 40 câu
                Triple(Rect(601, 79, 107, 254), 6, 0.38),  // 50 & 120 câu
                Triple(Rect(549, 84, 138, 253), 8, 0.40)   // THPT
            )
            var bestScore = 0.0
            for ((roi, cols, rScale) in sbdSpecs) {
                val cellW = roi.width.toDouble() / cols
                val cellH = roi.height.toDouble() / 10.0
                val radius = max(3, (min(cellW, cellH) * rScale).roundToInt())
                val tpl = Mat.zeros(Size(roi.width.toDouble(), roi.height.toDouble()), CvType.CV_32FC1)
                val sub = Mat(binary, roi)
                val subF = Mat()
                val resp = Mat()
                try {
                    var ringSum = 0.0
                    for (r in 0 until 10) {
                        for (c in 0 until cols) {
                            val cx = (c * cellW + cellW / 2.0).roundToInt().toDouble()
                            val cy = (r * cellH + cellH / 2.0).roundToInt().toDouble()
                            Imgproc.circle(tpl, Point(cx, cy), radius, Scalar(1.0), 2)
                        }
                    }
                    ringSum = Core.sumElems(tpl).`val`[0].coerceAtLeast(1.0)
                    sub.convertTo(subF, CvType.CV_32FC1, 1.0 / 255.0)
                    Imgproc.matchTemplate(subF, tpl, resp, Imgproc.TM_CCORR)
                    val score = Core.minMaxLoc(resp).maxVal / ringSum
                    if (score > bestScore) bestScore = score
                } finally {
                    resp.release()
                    subF.release()
                    sub.release()
                    tpl.release()
                }
            }
            bestScore
        } finally {
            binary.release()
            warped.release()
        }
    }

    private fun warpImage(src: Mat, corners: List<Point>): Mat {
        val dstWidth = 800.0
        val dstHeight = 1200.0

        val srcPts = MatOfPoint2f(*corners.toTypedArray())
        val dstPts = MatOfPoint2f(
            Point(0.0, 0.0),
            Point(dstWidth, 0.0),
            Point(dstWidth, dstHeight),
            Point(0.0, dstHeight)
        )

        val transformMatrix = Imgproc.getPerspectiveTransform(srcPts, dstPts)
        val warpedMat = Mat()
        try {
            Imgproc.warpPerspective(src, warpedMat, transformMatrix, Size(dstWidth, dstHeight))
        } finally {
            transformMatrix.release()
            srcPts.release()
            dstPts.release()
        }
        return warpedMat
    }
}
