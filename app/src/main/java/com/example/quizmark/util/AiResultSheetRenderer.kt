package com.example.quizmark.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.example.quizmark.ui.main.scan.camera.AnswerStatus
import com.example.quizmark.util.scanner.BubbleState
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Ghép thêm bảng tóm tắt kết quả từng câu (01: A ✓, 02: B ✗ [C]...) xuống ngay bên dưới ảnh chụp
 * để khi lưu vào Lịch sử (HistoryDetailScreen) hoặc xuất S3/Drive vẫn xem lại được chi tiết Đúng/Sai.
 */
object AiResultSheetRenderer {
    private const val COLUMNS = 4

    fun render(sourceBitmap: Bitmap, evaluated: AiEvaluatedSheet): Bitmap {
        val targetWidth = sourceBitmap.width.coerceIn(960, 1600)
        val photoHeight = ((sourceBitmap.height.toFloat() / sourceBitmap.width.toFloat()) * targetWidth)
            .roundToInt()
            .coerceAtLeast(1)

        val scale = targetWidth / 1080f
        val outerPad = 28f * scale
        val headerHeight = 156f * scale
        val sectionGap = 20f * scale
        val cellGap = 12f * scale
        val cellHeight = 56f * scale

        val questions = evaluated.detailedQuestions
        val rows = if (questions.isEmpty()) 0 else ceil(questions.size / COLUMNS.toFloat()).toInt()
        val gridHeight = if (rows > 0) {
            rows * cellHeight + (rows - 1).coerceAtLeast(0) * cellGap
        } else {
            0f
        }

        val footerHeight = (outerPad + headerHeight + (if (rows > 0) sectionGap + gridHeight else 0f) + outerPad)
            .roundToInt()

        val resultBitmap = Bitmap.createBitmap(
            targetWidth,
            photoHeight + footerHeight,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(resultBitmap)

        // 1. Nền trắng toàn phần + vẽ ảnh chụp bài làm ở phía trên
        canvas.drawColor(Color.WHITE)
        val destPhotoRect = Rect(0, 0, targetWidth, photoHeight)
        val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(sourceBitmap, null, destPhotoRect, bitmapPaint)

        // 1b. Nếu là phiếu ô tròn đã qua model ONNX -> vẽ vòng màu trực tiếp lên từng ô
        if (evaluated.detectedBubbles.isNotEmpty() && sourceBitmap.width > 0 && sourceBitmap.height > 0) {
            val imgScaleX = targetWidth.toFloat() / sourceBitmap.width.toFloat()
            val imgScaleY = photoHeight.toFloat() / sourceBitmap.height.toFloat()
            val imgScaleAvg = (imgScaleX + imgScaleY) / 2f

            val detailByQuestion = evaluated.detailedQuestions.associateBy { it.displayLabel.toIntOrNull() }
            val ringCorrect = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#22C55E")
                style = Paint.Style.STROKE
                strokeWidth = 4.5f * scale
            }
            val ringWrong = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#EF4444")
                style = Paint.Style.STROKE
                strokeWidth = 4.5f * scale
            }
            val ringDuplicate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#EAB308")
                style = Paint.Style.STROKE
                strokeWidth = 4.5f * scale
            }
            val ringErased = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0284C7")
                style = Paint.Style.STROKE
                strokeWidth = 4.2f * scale
            }
            val ringEmpty = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * scale
            }

            for (bubble in evaluated.detectedBubbles) {
                val drawCx = bubble.cx * imgScaleX
                val drawCy = bubble.cy * imgScaleY
                val drawR = (bubble.radius * imgScaleAvg).coerceAtLeast(4f * scale)
                val detail = detailByQuestion[bubble.questionNumber]

                val paint = when (bubble.state) {
                    BubbleState.ERASED -> ringErased
                    BubbleState.EMPTY -> ringEmpty
                    BubbleState.FILLED -> when {
                        detail?.studentAns == "Lỗi" -> ringDuplicate
                        detail?.status == AnswerStatus.CORRECT -> ringCorrect
                        else -> ringWrong
                    }
                }
                canvas.drawCircle(drawCx, drawCy, drawR, paint)
            }
        }

        // Đường kẻ phân tách ảnh và bảng kết quả
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 3f * scale
        }
        canvas.drawLine(0f, photoHeight.toFloat(), targetWidth.toFloat(), photoHeight.toFloat(), dividerPaint)

        // 2. Khung Header tóm tắt điểm số
        val headerTop = photoHeight + outerPad
        val headerRect = RectF(outerPad, headerTop, targetWidth - outerPad, headerTop + headerHeight)
        val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E3A8A")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(headerRect, 18f * scale, 18f * scale, headerBgPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            textSize = 23f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val statPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FDE047")
            textSize = 23f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val scoreStr = String.format(Locale.US, "%.2f", evaluated.score)
        val headerPadX = outerPad + 24f * scale
        canvas.drawText(
            "KẾT QUẢ CHẤM AI  •  ĐIỂM: $scoreStr / 10",
            headerPadX,
            headerTop + 48f * scale,
            titlePaint
        )
        canvas.drawText(
            "Thí sinh: ${evaluated.studentName}  |  SBD: ${evaluated.sbd}  |  Mã đề: ${evaluated.examCode}",
            headerPadX,
            headerTop + 92f * scale,
            subPaint
        )
        canvas.drawText(
            "Đúng: ${evaluated.correctCount}   •   Sai: ${evaluated.wrongCount}   •   Trống: ${evaluated.blankCount}   (Tổng: ${evaluated.totalQuestions} câu)",
            headerPadX,
            headerTop + 132f * scale,
            statPaint
        )

        if (rows == 0) {
            return resultBitmap
        }

        // 3. Lưới chi tiết từng câu (4 cột)
        val gridTop = headerRect.bottom + sectionGap
        val availableWidth = targetWidth - 2f * outerPad
        val cellWidth = (availableWidth - (COLUMNS - 1) * cellGap) / COLUMNS.toFloat()

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
        }
        val cellTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 22f * scale
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        questions.forEachIndexed { index, item ->
            val row = index / COLUMNS
            val col = index % COLUMNS
            val left = outerPad + col * (cellWidth + cellGap)
            val top = gridTop + row * (cellHeight + cellGap)
            val cellRect = RectF(left, top, left + cellWidth, top + cellHeight)

            val qLabel = item.displayLabel.padStart(2, '0')
            val cellText: String
            when (item.status) {
                AnswerStatus.CORRECT -> {
                    fillPaint.color = Color.parseColor("#DCFCE7")
                    strokePaint.color = Color.parseColor("#22C55E")
                    cellTextPaint.color = Color.parseColor("#166534")
                    cellText = "$qLabel: ${item.studentAns} ✓"
                }
                AnswerStatus.WRONG -> {
                    fillPaint.color = Color.parseColor("#FEE2E2")
                    strokePaint.color = Color.parseColor("#EF4444")
                    cellTextPaint.color = Color.parseColor("#991B1B")
                    cellText = "$qLabel: ${item.studentAns} ✗ [${item.correctAns}]"
                }
                AnswerStatus.BLANK -> {
                    fillPaint.color = Color.parseColor("#FEF3C7")
                    strokePaint.color = Color.parseColor("#F59E0B")
                    cellTextPaint.color = Color.parseColor("#92400E")
                    cellText = "$qLabel: - [${item.correctAns}]"
                }
            }

            canvas.drawRoundRect(cellRect, 10f * scale, 10f * scale, fillPaint)
            canvas.drawRoundRect(cellRect, 10f * scale, 10f * scale, strokePaint)

            val fontMetrics = cellTextPaint.fontMetrics
            val baselineY = cellRect.centerY() - (fontMetrics.ascent + fontMetrics.descent) / 2f
            canvas.drawText(cellText, left + 14f * scale, baselineY, cellTextPaint)
        }

        return resultBitmap
    }
}
