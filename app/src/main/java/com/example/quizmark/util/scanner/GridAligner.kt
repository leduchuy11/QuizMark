package com.example.quizmark.util.scanner

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object GridAligner {
    /**
     * Tinh chỉnh toạ độ ROI trong phạm vi ±searchPx để lưới vòng tròn lý thuyết
     * khớp khít với các vòng tròn in sẵn trên ảnh nhị phân (bù độ cong/phồng cục bộ của tờ giấy).
     */
    fun align(
        binaryMat: Mat,
        roi: Rect,
        rows: Int,
        cols: Int,
        radiusScale: Double,
        searchPx: Int = 8,
        validCell: ((r: Int, c: Int) -> Boolean)? = null
    ): Rect {
        val imgW = binaryMat.cols()
        val imgH = binaryMat.rows()
        if (roi.width <= 0 || roi.height <= 0) return roi

        val x0 = max(0, roi.x - searchPx)
        val y0 = max(0, roi.y - searchPx)
        val x1 = min(imgW, roi.x + roi.width + searchPx)
        val y1 = min(imgH, roi.y + roi.height + searchPx)
        if (x1 - x0 < roi.width || y1 - y0 < roi.height) return roi

        val cellW = roi.width.toDouble() / cols
        val cellH = roi.height.toDouble() / rows
        val radius = max(3, (min(cellW, cellH) * radiusScale).roundToInt())

        val tpl = Mat.zeros(Size(roi.width.toDouble(), roi.height.toDouble()), CvType.CV_32FC1)
        val subBin = Mat(binaryMat, Rect(x0, y0, x1 - x0, y1 - y0))
        val searchFloat = Mat()
        val response = Mat()

        return try {
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (validCell != null && !validCell(r, c)) continue
                    val cx = (c * cellW + cellW / 2.0).roundToInt().toDouble()
                    val cy = (r * cellH + cellH / 2.0).roundToInt().toDouble()
                    Imgproc.circle(tpl, Point(cx, cy), radius, Scalar(1.0), 2)
                }
            }
            subBin.convertTo(searchFloat, CvType.CV_32FC1, 1.0 / 255.0)
            Imgproc.matchTemplate(searchFloat, tpl, response, Imgproc.TM_CCORR)
            val mmr = Core.minMaxLoc(response)
            val bestX = (x0 + mmr.maxLoc.x.roundToInt()).coerceIn(0, imgW - roi.width)
            val bestY = (y0 + mmr.maxLoc.y.roundToInt()).coerceIn(0, imgH - roi.height)
            Rect(bestX, bestY, roi.width, roi.height)
        } catch (_: Exception) {
            roi
        } finally {
            response.release()
            searchFloat.release()
            subBin.release()
            tpl.release()
        }
    }
}
