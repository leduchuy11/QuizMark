package com.example.quizmark.util.scanner

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ScannerCore {

    // --- THEO DÕI ĐỘ ỔN ĐỊNH CỦA 4 GÓC TRÊN LUỒNG CAMERA ---
    private var stableCount = 0
    private var lastCorners: List<Point>? = null
    private val REQUIRED_STABLE_FRAMES = 3
    // Cho phép dịch chuyển tối đa 4% chiều rộng khung hình giữa 2 frame liên tiếp (~43px ở khung rộng 1080px)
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

            val currentCorners = detectExamCorners(grayMat)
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
     * Dùng cho ảnh tĩnh chọn từ Thư viện (kể cả ảnh độ phân giải cao 12MP/50MP).
     */
    fun processStaticImage(bitmap: Bitmap): Bitmap? {
        val srcMat = Mat()
        val grayMat = Mat()
        try {
            Utils.bitmapToMat(bitmap, srcMat)
            Imgproc.cvtColor(srcMat, grayMat, Imgproc.COLOR_RGBA2GRAY)

            val corners = detectExamCorners(grayMat) ?: return null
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

    /**
     * Dò đúng 4 ô vuông ĐẶC MÀU ĐEN ở 4 góc tờ phiếu trắng:
     * 1. Thu nhỏ bản nháp về <= 1280px để bất biến với độ phân giải (720p, 1080p, 12MP đều chạy như nhau),
     *    sau đó nhân ngược toạ độ góc lên ảnh gốc sắc nét.
     * 2. Dùng ngưỡng thích nghi + lọc độ đặc (solidity >= 0.65) + kiểm tra tương phản trong tối / ngoài sáng
     *    bằng Integral Image để loại sạch vòng tròn rỗng, chữ in, khung bảng và phím bàn phím.
     * 3. Kiểm tra chặt tỷ lệ cạnh và góc ~90 độ ở cả 4 đỉnh: thiếu 1 góc thì từ chối chứ không cắt méo.
     */
    private fun detectExamCorners(fullGray: Mat): List<Point>? {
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

            // Integral image kích thước (workH + 1) x (workW + 1), kiểu CV_64F để tính trung bình vùng O(1)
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
            val minArea = max(55.0, imgArea * 0.00007)
            val maxArea = imgArea * 0.015

            val rawCandidates = ArrayList<MarkerCandidate>()

            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                if (area < minArea || area > maxArea) continue

                val rect = Imgproc.boundingRect(contour)
                if (rect.width < 7 || rect.height < 7) continue

                val aspectRatio = rect.width.toDouble() / rect.height.toDouble()
                if (aspectRatio < 0.65 || aspectRatio > 1.55) continue

                val solidity = area / (rect.width.toDouble() * rect.height.toDouble())
                if (solidity < 0.65) continue

                val contour2f = MatOfPoint2f(*contour.toArray())
                val approx = MatOfPoint2f()
                val approxPts: Array<Point>
                val isConvex: Boolean
                try {
                    val peri = Imgproc.arcLength(contour2f, true)
                    Imgproc.approxPolyDP(contour2f, approx, 0.04 * peri, true)
                    approxPts = approx.toArray()
                    if (approxPts.size !in 4..6) continue
                    val approxInt = MatOfPoint(*approxPts)
                    isConvex = try {
                        Imgproc.isContourConvex(approxInt)
                    } finally {
                        approxInt.release()
                    }
                } finally {
                    contour2f.release()
                    approx.release()
                }
                if (!isConvex) continue

                // Kiểm tra bên trong tối đặc, viền giấy bao quanh sáng rõ
                val ix1 = rect.x + rect.width / 4
                val iy1 = rect.y + rect.height / 4
                val ix2 = rect.x + rect.width - rect.width / 4
                val iy2 = rect.y + rect.height - rect.height / 4
                if (ix2 <= ix1 || iy2 <= iy1) continue
                val insideMean = rectSum(ix1, iy1, ix2, iy2) / ((ix2 - ix1) * (iy2 - iy1)).toDouble()

                val pad = max(3, (min(rect.width, rect.height) * 0.45).roundToInt())
                val ox1 = max(0, rect.x - pad)
                val oy1 = max(0, rect.y - pad)
                val ox2 = min(workW, rect.x + rect.width + pad)
                val oy2 = min(workH, rect.y + rect.height + pad)
                val outerArea = (ox2 - ox1) * (oy2 - oy1)
                val innerArea = rect.width * rect.height
                val ringCount = outerArea - innerArea
                if (ringCount <= 0) continue

                val outsideMean = (rectSum(ox1, oy1, ox2, oy2) -
                    rectSum(rect.x, rect.y, rect.x + rect.width, rect.y + rect.height)) / ringCount.toDouble()

                if (outsideMean < 100.0 || (outsideMean - insideMean) < 40.0) continue

                val m = Imgproc.moments(contour)
                val cx = if (m.m00 > 0.0) m.m10 / m.m00 else rect.x + rect.width / 2.0
                val cy = if (m.m00 > 0.0) m.m01 / m.m00 else rect.y + rect.height / 2.0
                rawCandidates.add(MarkerCandidate(cx, cy, area, rect.width, rect.height))
            }

            if (rawCandidates.size < 4) return null

            // Khử trùng lặp các contour lồng nhau theo tâm
            rawCandidates.sortByDescending { it.area }
            val candidates = ArrayList<MarkerCandidate>()
            for (c in rawCandidates) {
                val minDist = max(c.w, c.h) * 0.6
                if (candidates.all { hypot(c.cx - it.cx, c.cy - it.cy) > minDist }) {
                    candidates.add(c)
                }
            }
            if (candidates.size < 4) return null

            // Dùng diện tích ứng viên lớn thứ 4 làm chuẩn quy chiếu kích thước 4 ô góc ngoài
            val refArea = candidates[3].area
            val sizedPool = candidates.filter { it.area in (refArea * 0.40)..(refArea * 2.50) }
            val pool = if (sizedPool.size >= 4) sizedPool else candidates

            val tl = pool.minByOrNull { it.cx + it.cy } ?: return null
            val br = pool.maxByOrNull { it.cx + it.cy } ?: return null
            val tr = pool.maxByOrNull { it.cx - it.cy } ?: return null
            val bl = pool.minByOrNull { it.cx - it.cy } ?: return null

            val picked = listOf(tl, tr, br, bl)
            // Phải là 4 ô góc hoàn toàn phân biệt
            for (i in 0 until 4) {
                for (j in i + 1 until 4) {
                    if (hypot(picked[i].cx - picked[j].cx, picked[i].cy - picked[j].cy) < 20.0) {
                        return null
                    }
                }
            }

            val minPickedArea = picked.minOf { it.area }
            val maxPickedArea = picked.maxOf { it.area }
            if (maxPickedArea / max(minPickedArea, 1.0) > 2.8) return null

            val widthTop = hypot(tr.cx - tl.cx, tr.cy - tl.cy)
            val widthBottom = hypot(br.cx - bl.cx, br.cy - bl.cy)
            val heightLeft = hypot(bl.cx - tl.cx, bl.cy - tl.cy)
            val heightRight = hypot(br.cx - tr.cx, br.cy - tr.cy)

            if (widthTop < workW * 0.22 || heightLeft < workH * 0.22) return null
            if (heightLeft < widthTop * 1.15 || heightLeft > widthTop * 1.85) return null
            if (abs(widthTop - widthBottom) > max(widthTop, widthBottom) * 0.16) return null
            if (abs(heightLeft - heightRight) > max(heightLeft, heightRight) * 0.16) return null

            // Kiểm tra cả 4 góc của tứ giác đều gần góc vuông (72..108 độ) -> chặn đứng cắt méo khi mất 1 góc
            for (i in 0 until 4) {
                val prev = picked[(i + 3) % 4]
                val curr = picked[i]
                val next = picked[(i + 1) % 4]
                val v1x = prev.cx - curr.cx
                val v1y = prev.cy - curr.cy
                val v2x = next.cx - curr.cx
                val v2y = next.cy - curr.cy
                val denom = hypot(v1x, v1y) * hypot(v2x, v2y)
                if (denom < 1e-6) return null
                val cosAngle = ((v1x * v2x + v1y * v2y) / denom).coerceIn(-1.0, 1.0)
                val deg = Math.toDegrees(acos(cosAngle))
                if (deg < 72.0 || deg > 108.0) return null
            }

            val invScale = 1.0 / scale
            val mapped = picked.map { Point(it.cx * invScale, it.cy * invScale) }
            return sortCorners(mapped)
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
     * Sắp xếp 4 điểm theo chiều kim đồng hồ: Top-Left, Top-Right, Bottom-Right, Bottom-Left.
     */
    private fun sortCorners(points: List<Point>): List<Point> {
        val sortedByY = points.sortedBy { it.y }
        val topPoints = sortedByY.take(2).sortedBy { it.x }
        val bottomPoints = sortedByY.drop(2).sortedBy { it.x }
        return listOf(topPoints[0], topPoints[1], bottomPoints[1], bottomPoints[0])
    }

    /**
     * Kéo phẳng ảnh thành kích thước chuẩn 800x1200 pixel.
     */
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
