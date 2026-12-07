const DEFAULT_PRIMARY_MODEL = "gemini-4-hydrogen";
const DEFAULT_FALLBACK_MODELS = ["gemini-3.6-flash"];
const DEFAULT_GROQ_MODELS = ["qwen/qwen3.8-27b"];
const TOTAL_DEADLINE_MS = 27500; // Dưới ngưỡng 30s của API Gateway HTTP API
const GEMINI_PER_MODEL_CAP_MS = [8500, 7500];
const GROQ_PER_MODEL_CAP_MS = [10000];
const MIN_ATTEMPT_BUDGET_MS = 2500;
const MAX_IMAGE_BYTES = 5 * 1024 * 1024; // 5 MB
const ALLOWED_MIME_TYPES = new Set(["image/jpeg", "image/png", "image/webp"]);
const VALID_CHOICES = new Set(["A", "B", "C", "D"]);

const GROQ_RESPONSE_SCHEMA = {
  type: "object",
  additionalProperties: false,
  required: ["sbd", "studentName", "examCode", "answers"],
  properties: {
    sbd: { type: ["string", "null"] },
    studentName: { type: ["string", "null"] },
    examCode: { type: ["string", "null"] },
    answers: {
      type: "array",
      items: {
        type: "object",
        additionalProperties: false,
        required: ["questionNumber", "selectedAnswer", "correctAnswer", "isCorrect", "isError"],
        properties: {
          questionNumber: { type: "integer" },
          selectedAnswer: { type: ["string", "null"] },
          correctAnswer: { type: ["string", "null"] },
          isCorrect: { type: "boolean" },
          isError: { type: "boolean" }
        }
      }
    }
  }
};

const GROQ_SYSTEM_PROMPT = [
  "Bạn là hệ thống chấm bài thi trắc nghiệm chính xác cao của ứng dụng QuizMark.",
  "Nhiệm vụ: Đọc ảnh chụp bài làm 1 mặt giấy của thí sinh (khoanh tròn A/B/C/D, tô ô tròn, hoặc viết tay 1A, 2B...) và trả về DUY NHẤT một JSON object hợp lệ khớp cấu trúc { sbd, studentName, examCode, answers }.",
  "Quy tắc bắt buộc:",
  "1. Đọc chính xác Mã đề (examCode), Số báo danh/Mã HS (sbd) và Họ tên (studentName). Tuyệt đối KHÔNG bịa Mã đề nếu không thấy trên giấy (trả null). Giữ nguyên số 0 ở đầu (VD: '012').",
  "2. Với từng câu từ 1 đến questionCount:",
  "   - Chọn rõ 1 đáp án A, B, C, D (kể cả gạch bỏ đáp án cũ và chọn lại đáp án mới): selectedAnswer = 'A'|'B'|'C'|'D', isError = false.",
  "   - Bỏ trống không làm: selectedAnswer = null, isError = false.",
  "   - Khoanh/tô từ 2 đáp án trở lên mà không gạch bỏ, hoặc tẩy xóa nhòe không đọc được: selectedAnswer = null, isError = true.",
  "3. Tra đúng mã đề examCode trong JSON đáp án để điền correctAnswer và isCorrect."
].join("\n");

const GRADE_RESPONSE_SCHEMA = {
  type: "OBJECT",
  required: ["sbd", "studentName", "examCode", "sheetStyle", "answerBlocks", "answers"],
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
    sheetStyle: {
      type: "STRING",
      enum: ["bubble_grid", "freeform_text"],
      description:
        "'bubble_grid' nếu tờ giấy là phiếu trả lời có các hàng/cột ô tròn (hoặc bầu dục) A B C D để thí sinh tô kín bên trong; 'freeform_text' nếu là tờ đề chữ in thường thí sinh khoanh bút bi quanh chữ A./B./C./D. hoặc tự viết tay đáp án."
    },
    answerBlocks: {
      type: "ARRAY",
      description:
        "Chỉ dùng khi sheetStyle là 'bubble_grid' (nếu 'freeform_text' thì trả mảng rỗng []). Mỗi phần tử là 1 khối cột dọc liên tiếp chứa lưới 4 cột bóng tròn A, B, C, D từ startQuestion đến endQuestion.",
      items: {
        type: "OBJECT",
        required: ["startQuestion", "endQuestion", "box2d"],
        properties: {
          startQuestion: { type: "INTEGER" },
          endQuestion: { type: "INTEGER" },
          box2d: {
            type: "ARRAY",
            description:
              "Khung tọa độ chuẩn hóa [ymin, xmin, ymax, xmax] theo thang 0..1000 bao khít CHỈ riêng lưới 4 cột bóng tròn A, B, C, D (KHÔNG bao gồm số thứ tự câu ở bên trái và KHÔNG bao gồm dòng tiêu đề A B C D ở phía trên).",
            items: { type: "INTEGER" }
          }
        }
      }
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
  "Nhiệm vụ: Đọc ảnh chụp bài làm 1 mặt giấy của thí sinh (có thể là phiếu tô ô tròn tự thiết kế, tờ đề in khoanh tròn, hoặc viết tay dạng 1A, 2B...) và đối chiếu với JSON đáp án đúng được cung cấp.",
  "Quy tắc bắt buộc:",
  "1. Đọc chính xác Mã đề (examCode), Số báo danh/Mã HS (sbd) và Họ tên (studentName). Tuyệt đối KHÔNG tự bịa Mã đề nếu trên giấy không ghi hoặc không đọc được (trả về null).",
  "2. Giữ nguyên các chữ số 0 đứng đầu của sbd và examCode (ví dụ '012').",
  "3. Phân loại sheetStyle:",
  "   - Trả 'bubble_grid' CHỈ khi trên giấy có bảng lưới các ô tròn/bầu dục A, B, C, D xếp thẳng hàng thẳng cột để thí sinh tô kín bên trong. Khi đó, trả về answerBlocks gồm các khối cột dọc liên tiếp (startQuestion..endQuestion) với box2d = [ymin, xmin, ymax, xmax] thang 0..1000 bao khít CHỈ vùng 4 cột bóng tròn A..D (loại bỏ cột số thứ tự câu ở bên trái và dòng tiêu đề ở trên).",
  "   - Trả 'freeform_text' và answerBlocks = [] nếu là tờ đề có nội dung câu hỏi/phương án chữ (thí sinh khoanh vòng bút bi quanh A./B./C./D.) hoặc viết tay tự do.",
  "4. Với từng câu từ 1 đến questionCount:",
  "   - Nếu thí sinh chọn rõ 1 đáp án trong A, B, C, D (kể cả đã gạch chéo/tẩy bỏ rõ đáp án cũ và chọn lại 1 đáp án mới): trả selectedAnswer là chữ in hoa đó ('A'|'B'|'C'|'D') và isError = false.",
  "   - Nếu thí sinh bỏ trống không làm: selectedAnswer = null, isError = false.",
  "   - Nếu thí sinh khoanh/chọn từ 2 đáp án trở lên mà không gạch bỏ, hoặc viết đè/tẩy xóa không thể phân biệt chữ nào: selectedAnswer = null, isError = true.",
  "5. Tra đáp án đúng theo examCode trong JSON đề thi để điền correctAnswer và isCorrect (chỉ true khi isError = false và selectedAnswer trùng khớp correctAnswer)."
].join("\n");

let cachedApiKey = null;
let cachedGroqApiKey = null;
let groqKeyLookedUp = false;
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

export function normalizeGeminiResult(raw, questionCount, { forceFreeform = false } = {}) {
  const sbd = cleanNullableString(raw?.sbd);
  const studentName = cleanNullableString(raw?.studentName);
  const examCode = cleanNullableString(raw?.examCode);
  const rawStyle = cleanNullableString(raw?.sheetStyle)?.toLowerCase();
  const sheetStyle = !forceFreeform && rawStyle === "bubble_grid" ? "bubble_grid" : "freeform_text";

  const rawBlocks = sheetStyle === "bubble_grid" && Array.isArray(raw?.answerBlocks) ? raw.answerBlocks : [];
  const answerBlocks = rawBlocks
    .map((block) => {
      const startQuestion = Number(block?.startQuestion);
      const endQuestion = Number(block?.endQuestion);
      const box = Array.isArray(block?.box2d) ? block.box2d.map((n) => Math.round(Number(n))) : [];
      if (
        !Number.isInteger(startQuestion) ||
        !Number.isInteger(endQuestion) ||
        startQuestion < 1 ||
        endQuestion < startQuestion ||
        endQuestion > questionCount ||
        box.length !== 4 ||
        box.some((v) => !Number.isFinite(v))
      ) {
        return null;
      }
      const ymin = Math.max(0, Math.min(1000, box[0]));
      const xmin = Math.max(0, Math.min(1000, box[1]));
      const ymax = Math.max(0, Math.min(1000, box[2]));
      const xmax = Math.max(0, Math.min(1000, box[3]));
      if (ymax <= ymin || xmax <= xmin) {
        return null;
      }
      return {
        startQuestion,
        endQuestion,
        box2d: [ymin, xmin, ymax, xmax]
      };
    })
    .filter(Boolean);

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

  return { sbd, studentName, examCode, sheetStyle, answerBlocks, answers };
}

async function fetchSsmParameter({ ssmClient, parameterPath }) {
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
  return resp?.Parameter?.Value?.trim() || null;
}

async function resolveGeminiApiKey({ ssmClient, env }) {
  if (env.GEMINI_API_KEY && env.GEMINI_API_KEY.trim()) {
    return env.GEMINI_API_KEY.trim();
  }
  if (cachedApiKey) {
    return cachedApiKey;
  }

  const parameterPath = env.GEMINI_API_KEY_SSM_PATH || "/quizmark/gemini-api-key";
  const key = await fetchSsmParameter({ ssmClient, parameterPath });
  if (!key) {
    throw new Error(`Không đọc được GEMINI_API_KEY tại SSM path: ${parameterPath}`);
  }
  cachedApiKey = key;
  return key;
}

async function resolveGroqApiKey({ ssmClient, env }) {
  if (env.GROQ_API_KEY && env.GROQ_API_KEY.trim()) {
    return env.GROQ_API_KEY.trim();
  }
  if (groqKeyLookedUp) {
    return cachedGroqApiKey;
  }

  const parameterPath = env.GROQ_API_KEY_SSM_PATH || "/quizmark/groq-api-key";
  groqKeyLookedUp = true;
  try {
    const key = await fetchSsmParameter({ ssmClient, parameterPath });
    cachedGroqApiKey = key;
    return key;
  } catch (err) {
    console.warn(`Không đọc được GROQ_API_KEY tại ${parameterPath} (bỏ qua phao Groq):`, err?.message || err);
    cachedGroqApiKey = null;
    return null;
  }
}

function buildUserPrompt(exam) {
  return [
    "Hãy quét ảnh bài làm của thí sinh và chấm theo JSON đáp án đúng dưới đây.",
    `Tổng số câu cần chấm: ${exam.questionCount} (từ câu 1 đến câu ${exam.questionCount}).`,
    `Danh sách mã đề hợp lệ: ${exam.codes.map((c) => c.code).join(", ")}.`,
    "JSON đề thi và đáp án đúng:",
    JSON.stringify(exam)
  ].join("\n");
}

function parseJsonFromModelText(rawContent, providerName) {
  const cleaned = String(rawContent || "")
    .trim()
    .replace(/^```(?:json)?\s*/i, "")
    .replace(/\s*```$/, "")
    .trim();
  if (!cleaned) {
    throw new Error(`${providerName} không trả về nội dung kết quả.`);
  }
  try {
    return JSON.parse(cleaned);
  } catch {
    throw new Error(`Nội dung JSON bài chấm từ ${providerName} bị lỗi cú pháp.`);
  }
}

async function invokeGeminiModel({ model, apiKey, exam, cleanBase64, mimeType, fetchImpl, timeoutMs }) {
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;
  const userPrompt = buildUserPrompt(exam);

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

  return parseJsonFromModelText(modelJsonText, "Gemini");
}

async function invokeGroqModel({ model, apiKey, exam, cleanBase64, mimeType, fetchImpl, timeoutMs }) {
  const url = "https://api.groq.com/openai/v1/chat/completions";
  const userPrompt = buildUserPrompt(exam);
  const dataUrl = `data:${mimeType};base64,${cleanBase64}`;

  const sendWithFormat = async (responseFormat, { disableReasoning = true } = {}) => {
    const requestPayload = {
      model,
      temperature: 0,
      max_completion_tokens: 4096,
      messages: [
        { role: "system", content: GROQ_SYSTEM_PROMPT },
        {
          role: "user",
          content: [
            { type: "text", text: userPrompt },
            { type: "image_url", image_url: { url: dataUrl } }
          ]
        }
      ],
      response_format: responseFormat
    };
    if (disableReasoning) {
      requestPayload.reasoning_effort = "none";
    }

    const response = await fetchImpl(url, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        authorization: `Bearer ${apiKey}`
      },
      body: JSON.stringify(requestPayload),
      signal: AbortSignal.timeout(timeoutMs)
    });

    const rawText = await response.text();
    return { ok: response.ok, status: response.status, rawText };
  };

  let res = await sendWithFormat(
    {
      type: "json_schema",
      json_schema: {
        name: "quizmark_grade",
        strict: true,
        schema: GROQ_RESPONSE_SCHEMA
      }
    },
    { disableReasoning: true }
  );

  // Nếu model Groq từ chối strict json_schema hoặc reasoning_effort (HTTP 400) -> thử lại bằng json_object chuẩn
  if (!res.ok && res.status === 400) {
    res = await sendWithFormat({ type: "json_object" }, { disableReasoning: false });
  }

  if (!res.ok) {
    const err = new Error(`Groq API HTTP ${res.status}`);
    err.status = res.status;
    err.details = res.rawText.slice(0, 500);
    throw err;
  }

  let parsedEnvelope;
  try {
    parsedEnvelope = JSON.parse(res.rawText);
  } catch {
    throw new Error("Phản hồi từ Groq API không phải JSON hợp lệ.");
  }

  const content = parsedEnvelope?.choices?.[0]?.message?.content;
  return parseJsonFromModelText(content, "Groq");
}

function shouldFallback(error) {
  const status = error?.status;
  if (status === 429 || status === 500 || status === 502 || status === 503 || status === 504 || status === 404) {
    return true;
  }
  const errName = error?.name || "";
  return errName === "TimeoutError" || errName === "AbortError";
}

function buildModelChain(env) {
  const primary = (env.GEMINI_MODEL || DEFAULT_PRIMARY_MODEL).trim();
  const rawFallbacks = env.GEMINI_FALLBACK_MODELS ?? env.GEMINI_FALLBACK_MODEL;
  const fallbacks =
    typeof rawFallbacks === "string"
      ? rawFallbacks
          .split(",")
          .map((m) => m.trim())
          .filter(Boolean)
      : DEFAULT_FALLBACK_MODELS;

  const uniqueChain = [];
  for (const model of [primary, ...fallbacks]) {
    if (model && !uniqueChain.includes(model)) {
      uniqueChain.push(model);
    }
  }
  return uniqueChain;
}

function buildGroqChain(env) {
  const raw = env.GROQ_FALLBACK_MODELS;
  const models =
    typeof raw === "string"
      ? raw
          .split(",")
          .map((m) => m.trim())
          .filter(Boolean)
      : DEFAULT_GROQ_MODELS;

  const unique = [];
  for (const model of models) {
    if (model && !unique.includes(model)) {
      unique.push(model);
    }
  }
  return unique;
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
      const geminiApiKey = await resolveGeminiApiKey({ ssmClient, env });

      const geminiChain = buildModelChain(env);
      const groqChain = buildGroqChain(env);
      const deadline = Date.now() + TOTAL_DEADLINE_MS;

      let rawResultJson = null;
      let modelUsed = geminiChain[0];
      let usedGroq = false;
      let lastError = null;

      // Chặng 1: Thử chuỗi Gemini Free Tier (ngân sách gọn để luôn dư thời gian cho phao Groq)
      for (let i = 0; i < geminiChain.length; i += 1) {
        const currentModel = geminiChain[i];
        const remainingMs = deadline - Date.now();
        if (i > 0 && remainingMs < MIN_ATTEMPT_BUDGET_MS) {
          break;
        }

        const capMs = GEMINI_PER_MODEL_CAP_MS[i] ?? 6000;
        const attemptTimeoutMs = Math.max(MIN_ATTEMPT_BUDGET_MS, Math.min(capMs, remainingMs));

        try {
          rawResultJson = await invokeGeminiModel({
            model: currentModel,
            apiKey: geminiApiKey,
            exam,
            cleanBase64,
            mimeType,
            fetchImpl,
            timeoutMs: attemptTimeoutMs
          });
          modelUsed = currentModel;
          lastError = null;
          break;
        } catch (attemptErr) {
          lastError = attemptErr;
          if (!shouldFallback(attemptErr)) {
            throw attemptErr;
          }
          const nextTarget = geminiChain[i + 1] || (groqChain.length > 0 ? `groq/${groqChain[0]}` : null);
          const reason = attemptErr?.status ? `HTTP ${attemptErr.status}` : attemptErr?.name || "timeout";
          if (nextTarget) {
            console.warn(`Model ${currentModel} gặp lỗi (${reason}), chuyển sang fallback ${nextTarget}`);
          }
        }
      }

      // Chặng 2: Phao dự phòng Groq Vision miễn phí khi Gemini gặp 503/429/Timeout
      if (!rawResultJson && groqChain.length > 0 && deadline - Date.now() >= MIN_ATTEMPT_BUDGET_MS) {
        const groqApiKey = await resolveGroqApiKey({ ssmClient, env });
        if (groqApiKey) {
          for (let i = 0; i < groqChain.length; i += 1) {
            const currentGroq = groqChain[i];
            const remainingMs = deadline - Date.now();
            if (remainingMs < MIN_ATTEMPT_BUDGET_MS) {
              break;
            }

            const isLastGroq = i === groqChain.length - 1;
            const capMs = GROQ_PER_MODEL_CAP_MS[i] ?? 7500;
            const attemptTimeoutMs = isLastGroq
              ? Math.max(MIN_ATTEMPT_BUDGET_MS, remainingMs)
              : Math.max(MIN_ATTEMPT_BUDGET_MS, Math.min(capMs, remainingMs));

            try {
              rawResultJson = await invokeGroqModel({
                model: currentGroq,
                apiKey: groqApiKey,
                exam,
                cleanBase64,
                mimeType,
                fetchImpl,
                timeoutMs: attemptTimeoutMs
              });
              modelUsed = `groq/${currentGroq}`;
              usedGroq = true;
              lastError = null;
              break;
            } catch (groqErr) {
              lastError = groqErr;
              const nextGroq = groqChain[i + 1];
              const reason = groqErr?.status ? `HTTP ${groqErr.status}` : groqErr?.name || "timeout";
              if (nextGroq && shouldFallback(groqErr) && deadline - Date.now() >= MIN_ATTEMPT_BUDGET_MS) {
                console.warn(`Model groq/${currentGroq} gặp lỗi (${reason}), chuyển sang fallback groq/${nextGroq}`);
                continue;
              }
              break;
            }
          }
        }
      }

      if (!rawResultJson) {
        throw lastError || new Error("Không nhận được kết quả từ cả Gemini lẫn Groq Vision.");
      }

      const normalized = normalizeGeminiResult(rawResultJson, exam.questionCount, { forceFreeform: usedGroq });
      return jsonResponse(200, {
        modelUsed,
        ...normalized
      });
    } catch (error) {
      console.error("AiGradingFunction error:", error?.message, error?.details || "");
      if (error?.status === 429) {
        return jsonResponse(429, {
          message: "Đã chạm giới hạn lượt gọi miễn phí tạm thời (429). Vui lòng đợi khoảng 1 phút rồi thử lại."
        });
      }
      if (error?.status === 503) {
        return jsonResponse(503, {
          message: "Máy chủ AI miễn phí đang quá tải tạm thời (503). Vui lòng bấm chấm lại sau vài giây!"
        });
      }
      return jsonResponse(502, {
        message: error?.message || "Lỗi máy chủ khi gọi AI chấm bài."
      });
    }
  };
}

export function resetCachedApiKeyForTest() {
  cachedApiKey = null;
  cachedGroqApiKey = null;
  groqKeyLookedUp = false;
}

export const handler = createAiGradeHandler();
