package com.example.quizmark.data.remote

import android.graphics.Bitmap
import android.util.Base64
import com.example.quizmark.BuildConfig
import com.example.quizmark.data.model.AiErrorPayload
import com.example.quizmark.data.model.AiExamCodePayload
import com.example.quizmark.data.model.AiExamPayload
import com.example.quizmark.data.model.AiGradeRequest
import com.example.quizmark.data.model.AiGradeResponse
import com.example.quizmark.data.model.ExamModel
import com.google.firebase.auth.FirebaseAuth
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

@Singleton
class AiGradingApiClient @Inject constructor(
    private val auth: FirebaseAuth
) {
    private val gson = Gson()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    suspend fun gradeExamSheet(exam: ExamModel, sheetBitmap: Bitmap): AiGradeResponse {
        val baseUrl = BuildConfig.AI_API_BASE_URL.trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            throw IllegalStateException(
                "Chưa cấu hình AI_API_BASE_URL trong local.properties. Hãy thêm URL API Gateway sau khi deploy AWS!"
            )
        }

        val currentUser = auth.currentUser
            ?: throw IllegalStateException("Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại!")

        val idToken = currentUser.getIdToken(false).await().token
            ?: throw IllegalStateException("Không lấy được mã xác thực Firebase ID Token.")

        return withContext(Dispatchers.IO) {
            val imageBase64 = encodeSheetBitmapToBase64(sheetBitmap)
            val payload = AiGradeRequest(
                exam = AiExamPayload(
                    name = exam.name,
                    questionCount = exam.questionCount,
                    codes = exam.codes.map { codeModel ->
                        AiExamCodePayload(
                            code = codeModel.code,
                            answers = codeModel.answers
                        )
                    }
                ),
                imageBase64 = imageBase64,
                mimeType = "image/jpeg"
            )

            val requestJson = gson.toJson(payload)
            val request = Request.Builder()
                .url("$baseUrl/ai/grade")
                .addHeader("Authorization", "Bearer $idToken")
                .addHeader("Accept", "application/json")
                .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val serverMsg = runCatching {
                            gson.fromJson(rawBody, AiErrorPayload::class.java)?.message
                        }.getOrNull()?.takeIf { it.isNotBlank() }

                        val friendlyError = when (response.code) {
                            401, 403 -> "Xác thực không hợp lệ (${response.code}). Vui lòng đăng nhập lại!"
                            429 -> serverMsg ?: "Đã chạm giới hạn lượt gọi miễn phí của Gemini API. Vui lòng đợi khoảng 1 phút rồi thử lại!"
                            else -> serverMsg ?: "Máy chủ chấm AI báo lỗi (HTTP ${response.code})."
                        }
                        throw IllegalStateException(friendlyError)
                    }

                    gson.fromJson(rawBody, AiGradeResponse::class.java)
                        ?: throw IllegalStateException("Dữ liệu JSON trả về từ máy chủ AI bị rỗng.")
                }
            } catch (e: IOException) {
                throw IllegalStateException(
                    "Không kết nối được tới máy chủ chấm AI. Vui lòng kiểm tra mạng Internet rồi thử lại!",
                    e
                )
            }
        }
    }

    private fun encodeSheetBitmapToBase64(source: Bitmap): String {
        val longestSide = max(source.width, source.height)
        val targetBitmap = if (longestSide > MAX_DIMENSION_PX) {
            val ratio = MAX_DIMENSION_PX.toFloat() / longestSide.toFloat()
            val targetWidth = (source.width * ratio).roundToInt().coerceAtLeast(1)
            val targetHeight = (source.height * ratio).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
        } else {
            source
        }

        return try {
            val out = ByteArrayOutputStream()
            check(targetBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                "Không thể nén ảnh bài làm sang JPEG."
            }
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (targetBitmap !== source) {
                targetBitmap.recycle()
            }
        }
    }

    companion object {
        private const val MAX_DIMENSION_PX = 1600
        private const val JPEG_QUALITY = 85
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
