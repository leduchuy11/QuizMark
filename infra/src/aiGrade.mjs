const DEFAULT_PRIMARY_MODEL = "gemini-4-hydrogen";
const DEFAULT_FALLBACK_MODEL = "gemini-3.8-flash";
const MAX_IMAGE_BYTES = 5 * 1024 * 1024; // 5 MB
const ALLOWED_MIME_TYPES = new Set(["image/jpeg", "image/png", "image/webp"]);
const VALID_CHOICES = new Set(["A", "B", "C", "D"]);

const GRADE_RESPONSE_SCHEMA = {
  type: "OBJECT",
  required: ["sbd", "studentName", "examCode", "answers"],
  properties: {
    sbd: {
      type: "STRING",
      nullable: true,
      description: "Số báo danh hoặc mã học sinh ghi trên bài (giữ nguyên số 0 ở đầu nếu có), null nếu không có."
    },
    studentName: {
      type: "STRING",
      nullable: true,
      description: "Họ và tên thí sinh ghi trên bài, null nếu không có."
    },
    examCode: {
      type: "STRING",
      nullable: true,
      description: "Mã đề thi ghi trên bài (giữ nguyên số 0 ở đầu nếu có), null nếu không tìm thấy."
    },
    answers: {
      type: "ARRAY",
      description: "Danh sách kết quả từ câu 1 đến questionCount.",
      items: {
        type: "OBJECT",
        required: ["questionNumber", "selectedAnswer", "correctAnswer", "isCorrect", "isError"],
        properties: {
          questionNumber: { type: "INTEGER" },
          selectedAnswer: {
            type: "STRING",
            nullable: true,
            description: "Đáp án thí sinh chọn ('A', 'B', 'C', hoặc 'D'), null nếu bỏ trống hoặc lỗi khoanh nhiều đáp án."
          },
          correctAnswer: {
            type: "STRING",
            nullable: true,
            description: "Đáp án đúng theo mã đề tương ứng trong JSON đề thi."
          },
          isCorrect: { type: "BOOLEAN" },
          isError: {
            type: "BOOLEAN",
            description: "true nếu thí sinh khoanh từ 2 đáp án trở lên mà không gạch bỏ rõ ràng, hoặc tẩy xóa nhòe không đọc được."
          }
        }
      }
    }
  }
};

const SYSTEM_PROMPT = [
  "Bạn là hệ thống chấm bài thi trắc nghiệm chính xác cao của ứng dụng QuizMark.",
  "Nhiệm vụ: Đọc ảnh chụp bài làm 1 mặt giấy của thí sinh (có thể khoanh tròn trực tiếp lên đề in, tô vào bảng/phiếu tự thiết kế, hoặc viết tay dạng 1A, 2B...) và đối chiếu với JSON đáp án đúng được cung cấp.",
  "Quy tắc bắt buộc:",
  "1. Đọc chính xác Mã đề (examCode), Số báo danh/Mã HS (sbd) và Họ tên (studentName). Tuyệt đối KHÔNG tự bịa Mã đề nếu trên giấy không ghi hoặc không đọc được (trả về null).",
  "2. Giữ nguyên các chữ số 0 đứng đầu của sbd và examCode (ví dụ '012').",
  "3. Với từng câu từ 1 đến questionCount:",
  "   - Nếu thí sinh chọn rõ 1 đáp án trong A, B, C, D (kể cả đã gạch chéo/tẩy bỏ rõ đáp án cũ và chọn lại 1 đáp án mới): trả selectedAnswer là chữ in hoa đó ('A'|'B'|'C'|'D') và isError = false.",
  "   - Nếu thí sinh bỏ trống không làm: selectedAnswer = null, isError = false.",
  "   - Nếu thí sinh khoanh/chọn từ 2 đáp án trở lên mà không gạch bỏ, hoặc viết đè/tẩy xóa không thể phân biệt chữ nào: selectedAnswer = null, isError = true.",
  "4. Tra đáp án đúng theo examCode trong JSON đề thi để điền correctAnswer và isCorrect (chỉ true khi isError = false và selectedAnswer trùng khớp correctAnswer)."
].join("\n");

let cachedApiKey = null;
let defaultSsmClient = null;

function jsonResponse(statusCode, payload) {
  return {
    statusCode,
    headers: { "content-type": "application/json; charset=utf-8" },
    body: JSON.stringify(payload)
  };
}

function cleanNullableString(value) {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  if (!trimmed || trimmed.toLowerCase() === "null") return null;
  return trimmed;
}

export function validateRequestPayload(body) {
  if (!body || typeof body !== "object") {
    return { error: "Body JSON không hợp lệ." };
  }

  const { exam, imageBase64, mimeType } = body;
  if (!exam || typeof exam !== "object") {
    return { error: "Thiếu thông tin đề thi (exam)." };
  }

  const questionCount = Number(exam.questionCount);
  if (!Number.isInteger(questionCount) || questionCount < 1 || questionCount > 100) {
    return { error: "Số câu hỏi (questionCount) phải là số nguyên từ 1 đến 100." };
  }

  if (!Array.isArray(exam.codes) || exam.codes.length < 1 || exam.codes.length > 24) {
    return { error: "Đề thi phải có từ 1 đến 24 mã đề." };
  }

  const sanitizedCodes = [];
  for (const item of exam.codes) {
    const code = typeof item?.code === "string" ? item.code.trim() : "";
    if (!code || code.length > 16) {
      return { error: "Mã đề không hợp lệ." };
    }
    const rawAnswers = item?.answers && typeof item.answers === "object" ? item.answers : {};
    const cleanAnswers = {};
    for (let q = 1; q <= questionCount; q += 1) {
      const key = String(q);
      const ans = typeof rawAnswers[key] === "string" ? rawAnswers[key].trim().toUpperCase() : "";
      if (VALID_CHOICES.has(ans)) {
        cleanAnswers[key] = ans;
      }
    }
    sanitizedCodes.push({ code, answers: cleanAnswers });
  }

  const resolvedMime = typeof mimeType === "string" ? mimeType.trim().toLowerCase() : "image/jpeg";
  if (!ALLOWED_MIME_TYPES.has(resolvedMime)) {
    return { error: "Định dạng ảnh không được hỗ trợ (chỉ nhận JPEG, PNG, WEBP)." };
  }

  if (typeof imageBase64 !== "string" || imageBase64.trim().length === 0) {
    return { error: "Thiếu dữ liệu ảnh bài làm (imageBase64)." };
  }

  const cleanBase64 = imageBase64.replace(/^data:[^;]+;base64,/i, "").replace(/\s+/g, "");
  const approxBytes = Math.floor((cleanBase64.length * 3) / 4);
  if (approxBytes <= 0 || approxBytes > MAX_IMAGE_BYTES) {
    return { error: "Kích thước ảnh vượt quá giới hạn 5 MB." };
  }

  return {
    value: {
      exam: {
        name: typeof exam.name === "string" ? exam.name.trim().slice(0, 200) : "",
        questionCount,
        codes: sanitizedCodes
      },
      cleanBase64,
      mimeType: resolvedMime
    }
  };
}

export function normalizeGeminiResult(raw, questionCount) {
  const sbd = cleanNullableString(raw?.sbd);
  const studentName = cleanNullableString(raw?.studentName);
  const examCode = cleanNullableString(raw?.examCode);
  const rawAnswers = Array.isArray(raw?.answers) ? raw.answers : [];

  const answers = rawAnswers
    .filter((item) => Number.isInteger(Number(item?.questionNumber)))
    .map((item) => {
      const questionNumber = Number(item.questionNumber);
      const candidate = cleanNullableString(item?.selectedAnswer)?.toUpperCase() ?? null;
      const isInvalidChoice = candidate !== null && !VALID_CHOICES.has(candidate);
      const isError = Boolean(item?.isError) || isInvalidChoice;
      const selectedAnswer = isError ? null : candidate;
      const correctAnswer = cleanNullableString(item?.correctAnswer)?.toUpperCase() ?? null;
      const isCorrect = !isError && selectedAnswer !== null && selectedAnswer === correctAnswer;

      return {
        questionNumber,
        selectedAnswer,
        correctAnswer,
        isCorrect,
        isError
      };
    })
    .filter((item) => item.questionNumber >= 1 && item.questionNumber <= questionCount);

  return { sbd, studentName, examCode, answers };
}

async function resolveGeminiApiKey({ ssmClient, env }) {
  if (env.GEMINI_API_KEY && env.GEMINI_API_KEY.trim()) {
    return env.GEMINI_API_KEY.trim();
  }
  if (cachedApiKey) {
    return cachedApiKey;
  }

  const parameterPath = env.GEMINI_API_KEY_SSM_PATH || "/quizmark/gemini-api-key";
  let client = ssmClient || defaultSsmClient;
  let getParamCmd;
  if (!client) {
    const ssmPkg = await import("@aws-sdk/client-ssm");
    client = defaultSsmClient = new ssmPkg.SSMClient({});
    getParamCmd = new ssmPkg.GetParameterCommand({
      Name: parameterPath,
      WithDecryption: true
    });
  } else {
    try {
      const ssmPkg = await import("@aws-sdk/client-ssm");
      getParamCmd = new ssmPkg.GetParameterCommand({
        Name: parameterPath,
        WithDecryption: true
      });
    } catch {
      getParamCmd = { input: { Name: parameterPath, WithDecryption: true } };
    }
  }
  const resp = await client.send(getParamCmd);
  const key = resp?.Parameter?.Value?.trim();
  if (!key) {
    throw new Error(`Không đọc được GEMINI_API_KEY tại SSM path: ${parameterPath}`);
  }
  cachedApiKey = key;
  return key;
}

async function invokeGeminiModel({ model, apiKey, exam, cleanBase64, mimeType, fetchImpl, timeoutMs }) {
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;
  const userPrompt = [
    "Hãy quét ảnh bài làm của thí sinh và chấm theo JSON đáp án đúng dưới đây.",
    `Tổng số câu cần chấm: ${exam.questionCount} (từ câu 1 đến câu ${exam.questionCount}).`,
    `Danh sách mã đề hợp lệ: ${exam.codes.map((c) => c.code).join(", ")}.`,
    "JSON đề thi và đáp án đúng:",
    JSON.stringify(exam)
  ].join("\n");

  const response = await fetchImpl(url, {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "x-goog-api-key": apiKey
    },
    body: JSON.stringify({
      systemInstruction: {
        parts: [{ text: SYSTEM_PROMPT }]
      },
      contents: [
        {
          role: "user",
          parts: [
            { text: userPrompt },
            {
              inlineData: {
                mimeType,
                data: cleanBase64
              }
            }
          ]
        }
      ],
      generationConfig: {
        temperature: 0,
        responseMimeType: "application/json",
        responseSchema: GRADE_RESPONSE_SCHEMA
      }
    }),
    signal: AbortSignal.timeout(timeoutMs)
  });

  const rawText = await response.text();
  if (!response.ok) {
    const err = new Error(`Gemini API HTTP ${response.status}`);
    err.status = response.status;
    err.details = rawText.slice(0, 500);
    throw err;
  }

  let parsedEnvelope;
  try {
    parsedEnvelope = JSON.parse(rawText);
  } catch {
    throw new Error("Phản hồi từ Gemini API không phải JSON hợp lệ.");
  }

  const modelJsonText = parsedEnvelope?.candidates?.[0]?.content?.parts
    ?.map((p) => p?.text || "")
    .join("")
    .trim();

  if (!modelJsonText) {
    throw new Error("Gemini không trả về nội dung kết quả (có thể ảnh quá mờ hoặc bị chặn safety).");
  }

  try {
    return JSON.parse(modelJsonText);
  } catch {
    throw new Error("Nội dung JSON bài chấm từ Gemini bị lỗi cú pháp.");
  }
}

function shouldFallback(error) {
  const status = error?.status;
  return status === 429 || status === 503 || status === 404;
}

export function createAiGradeHandler({ ssmClient = null, fetchImpl = fetch, env = process.env } = {}) {
  return async (event) => {
    try {
      const rawBody = event?.body
        ? event.isBase64Encoded
          ? Buffer.from(event.body, "base64").toString("utf8")
          : event.body
        : "";

      let parsedBody;
      try {
        parsedBody = JSON.parse(rawBody);
      } catch {
        return jsonResponse(400, { message: "Request body phải là chuỗi JSON hợp lệ." });
      }

      const validation = validateRequestPayload(parsedBody);
      if (validation.error) {
        return jsonResponse(400, { message: validation.error });
      }

      const { exam, cleanBase64, mimeType } = validation.value;
      const apiKey = await resolveGeminiApiKey({ ssmClient, env });

      const primaryModel = (env.GEMINI_MODEL || DEFAULT_PRIMARY_MODEL).trim();
      const fallbackModel = (env.GEMINI_FALLBACK_MODEL || DEFAULT_FALLBACK_MODEL).trim();

      let rawGeminiJson;
      let modelUsed = primaryModel;

      try {
        rawGeminiJson = await invokeGeminiModel({
          model: primaryModel,
          apiKey,
          exam,
          cleanBase64,
          mimeType,
          fetchImpl,
          timeoutMs: 18000
        });
      } catch (primaryErr) {
        if (fallbackModel && fallbackModel !== primaryModel && shouldFallback(primaryErr)) {
          console.warn(
            `Model ${primaryModel} gặp lỗi HTTP ${primaryErr.status}, chuyển sang fallback ${fallbackModel}`
          );
          modelUsed = fallbackModel;
          rawGeminiJson = await invokeGeminiModel({
            model: fallbackModel,
            apiKey,
            exam,
            cleanBase64,
            mimeType,
            fetchImpl,
            timeoutMs: 10000
          });
        } else {
          throw primaryErr;
        }
      }

      const normalized = normalizeGeminiResult(rawGeminiJson, exam.questionCount);
      return jsonResponse(200, {
        modelUsed,
        ...normalized
      });
    } catch (error) {
      console.error("AiGradingFunction error:", error?.message, error?.details || "");
      if (error?.status === 429) {
        return jsonResponse(429, {
          message: "Đã chạm giới hạn lượt gọi miễn phí của Gemini API (429). Vui lòng đợi khoảng 1 phút rồi thử lại."
        });
      }
      return jsonResponse(502, {
        message: error?.message || "Lỗi máy chủ khi gọi Gemini chấm bài."
      });
    }
  };
}

export function resetCachedApiKeyForTest() {
  cachedApiKey = null;
}

export const handler = createAiGradeHandler();
