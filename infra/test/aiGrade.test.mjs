import test from "node:test";
import assert from "node:assert/strict";

// Để test chạy độc lập bằng Node.js mà không bắt buộc cài @aws-sdk/client-ssm trước,
// ta import trực tiếp aiGrade.mjs sau khi kiểm tra hoặc truyền mock ssmClient + fetchImpl.
const {
  createAiGradeHandler,
  validateRequestPayload,
  normalizeGeminiResult,
  computeGroqMaxTokens,
  resetCachedApiKeyForTest
} = await import("../src/aiGrade.mjs");

const sampleExam = {
  name: "Kiểm tra 15p",
  questionCount: 3,
  codes: [
    {
      code: "101",
      answers: { "1": "A", "2": "C", "3": "D" }
    }
  ]
};

test("validateRequestPayload từ chối số câu ngoài khoảng 1..100", () => {
  const res = validateRequestPayload({
    exam: { ...sampleExam, questionCount: 150 },
    imageBase64: "QUJD",
    mimeType: "image/jpeg"
  });
  assert.match(res.error, /1 đến 100/);
});

test("createAiGradeHandler tự động fallback sang gemini-3.8-flash khi gemini-4-hydrogen trả HTTP 429", async () => {
  resetCachedApiKeyForTest();
  const calledModels = [];

  const mockSsm = {
    send: async () => ({ Parameter: { Value: "test-secret-key" } })
  };

  const mockFetch = async (url, init) => {
    assert.equal(init.headers["x-goog-api-key"], "test-secret-key");
    const match = url.match(/models\/([^:]+):generateContent/);
    const model = decodeURIComponent(match[1]);
    calledModels.push(model);

    if (model === "gemini-4-hydrogen") {
      return new Response("Quota exceeded", { status: 429 });
    }

    return new Response(
      JSON.stringify({
        candidates: [
          {
            content: {
              parts: [
                {
                  text: JSON.stringify({
                    sbd: "00123",
                    studentName: "Trần Thị B",
                    examCode: "101",
                    answers: [
                      { questionNumber: 1, selectedAnswer: "a", correctAnswer: "A", isCorrect: true, isError: false },
                      { questionNumber: 2, selectedAnswer: "B", correctAnswer: "C", isCorrect: false, isError: false },
                      { questionNumber: 3, selectedAnswer: "X", correctAnswer: "D", isCorrect: false, isError: false }
                    ]
                  })
                }
              ]
            }
          }
        ]
      }),
      { status: 200 }
    );
  };

  const handler = createAiGradeHandler({
    ssmClient: mockSsm,
    fetchImpl: mockFetch,
    env: {
      GEMINI_MODEL: "gemini-4-hydrogen",
      GEMINI_FALLBACK_MODEL: "gemini-3.8-flash",
      GEMINI_API_KEY_SSM_PATH: "/quizmark/gemini-api-key"
    }
  });

  const response = await handler({
    body: JSON.stringify({
      exam: sampleExam,
      imageBase64: Buffer.from("fake-jpeg-bytes").toString("base64"),
      mimeType: "image/jpeg"
    })
  });

  assert.equal(response.statusCode, 200);
  assert.deepEqual(calledModels, ["gemini-4-hydrogen", "gemini-3.8-flash"]);

  const payload = JSON.parse(response.body);
  assert.equal(payload.modelUsed, "gemini-3.8-flash");
  assert.equal(payload.sbd, "00123");
  assert.equal(payload.examCode, "101");
  assert.equal(payload.answers[0].selectedAnswer, "A");
  assert.equal(payload.answers[2].isError, true);
  assert.equal(payload.answers[2].selectedAnswer, null);
});

test("createAiGradeHandler trượt qua chuỗi 5 model Free Tier khi gặp 503, TimeoutError và 429 liên tiếp", async () => {
  resetCachedApiKeyForTest();
  const calledModels = [];

  const mockSsm = {
    send: async () => ({ Parameter: { Value: "test-secret-key" } })
  };

  const mockFetch = async (url) => {
    const match = url.match(/models\/([^:]+):generateContent/);
    const model = decodeURIComponent(match[1]);
    calledModels.push(model);

    if (model === "gemini-4-hydrogen" || model === "gemini-3.8-flash") {
      return new Response("Service Unavailable", { status: 503 });
    }
    if (model === "gemini-3.6-flash") {
      const timeoutErr = new Error("The operation was aborted due to timeout");
      timeoutErr.name = "TimeoutError";
      throw timeoutErr;
    }
    if (model === "gemini-3.5-flash-lite") {
      return new Response("Quota exceeded", { status: 429 });
    }

    return new Response(
      JSON.stringify({
        candidates: [
          {
            content: {
              parts: [
                {
                  text: JSON.stringify({
                    sbd: "1001",
                    studentName: "Nguyễn Văn An",
                    examCode: "101",
                    sheetStyle: "freeform_text",
                    answerBlocks: [],
                    answers: [
                      { questionNumber: 1, selectedAnswer: "A", correctAnswer: "A", isCorrect: true, isError: false },
                      { questionNumber: 2, selectedAnswer: "C", correctAnswer: "C", isCorrect: true, isError: false },
                      { questionNumber: 3, selectedAnswer: "D", correctAnswer: "D", isCorrect: true, isError: false }
                    ]
                  })
                }
              ]
            }
          }
        ]
      }),
      { status: 200 }
    );
  };

  const handler = createAiGradeHandler({
    ssmClient: mockSsm,
    fetchImpl: mockFetch,
    env: {
      GEMINI_MODEL: "gemini-4-hydrogen",
      GEMINI_FALLBACK_MODELS: "gemini-3.8-flash,gemini-3.6-flash,gemini-3.5-flash-lite,gemini-flash-lite-latest"
    }
  });

  const response = await handler({
    body: JSON.stringify({
      exam: sampleExam,
      imageBase64: Buffer.from("fake-jpeg-bytes").toString("base64"),
      mimeType: "image/jpeg"
    })
  });

  assert.equal(response.statusCode, 200);
  assert.deepEqual(calledModels, [
    "gemini-4-hydrogen",
    "gemini-3.8-flash",
    "gemini-3.6-flash",
    "gemini-3.5-flash-lite",
    "gemini-flash-lite-latest"
  ]);
  const payload = JSON.parse(response.body);
  assert.equal(payload.modelUsed, "gemini-flash-lite-latest");
});

test("normalizeGeminiResult giữ đúng sheetStyle bubble_grid và lọc answerBlocks hợp lệ", () => {
  const normalized = normalizeGeminiResult(
    {
      sbd: "1001",
      studentName: "An",
      examCode: "101",
      sheetStyle: "bubble_grid",
      answerBlocks: [
        { startQuestion: 1, endQuestion: 10, box2d: [200, 100, 800, 450] },
        { startQuestion: 11, endQuestion: 25, box2d: [200, 500, 800, 850] }, // vượt questionCount=20 -> bị lọc
        { startQuestion: 11, endQuestion: 20, box2d: [800, 500, 200, 850] } // ymax <= ymin -> bị lọc
      ],
      answers: []
    },
    20
  );

  assert.equal(normalized.sheetStyle, "bubble_grid");
  assert.equal(normalized.answerBlocks.length, 1);
  assert.deepEqual(normalized.answerBlocks[0], {
    startQuestion: 1,
    endQuestion: 10,
    box2d: [200, 100, 800, 450]
  });

  const freeform = normalizeGeminiResult(
    {
      sheetStyle: "freeform_text",
      answerBlocks: [{ startQuestion: 1, endQuestion: 5, box2d: [100, 100, 500, 500] }],
      answers: []
    },
    5
  );
  assert.equal(freeform.sheetStyle, "freeform_text");
  assert.deepEqual(freeform.answerBlocks, []);
});

test("createAiGradeHandler trượt sang Groq Vision (qwen/qwen3.8-27b) khi cả 2 model Gemini đều 503", async () => {
  resetCachedApiKeyForTest();
  const calledTargets = [];

  const mockSsm = {
    send: async (cmd) => {
      const name = cmd?.input?.Name;
      if (name === "/quizmark/gemini-api-key") {
        return { Parameter: { Value: "gemini-key" } };
      }
      if (name === "/quizmark/groq-api-key") {
        return { Parameter: { Value: "gsk_test_groq_key" } };
      }
      throw new Error(`Unexpected SSM parameter: ${name}`);
    }
  };

  const mockFetch = async (url, init) => {
    if (url.includes("generativelanguage.googleapis.com")) {
      const match = url.match(/models\/([^:]+):generateContent/);
      calledTargets.push(`gemini:${decodeURIComponent(match[1])}`);
      return new Response("Service Unavailable", { status: 503 });
    }

    if (url === "https://api.groq.com/openai/v1/chat/completions") {
      assert.equal(init.headers.authorization, "Bearer gsk_test_groq_key");
      const reqBody = JSON.parse(init.body);
      calledTargets.push(`groq:${reqBody.model}`);
      assert.equal(reqBody.reasoning_effort, "none");
      assert.equal(reqBody.max_completion_tokens, computeGroqMaxTokens(sampleExam.questionCount));
      // Xác nhận prompt KHÔNG gửi bảng đáp án đúng lên cho AI
      const userText = reqBody.messages[1].content[0].text;
      assert.equal(userText.includes('"answers"'), false);

      return new Response(
        JSON.stringify({
          choices: [
            {
              message: {
                content: JSON.stringify({
                  sbd: "1001",
                  studentName: "Nguyễn Văn An",
                  examCode: "101",
                  sheetStyle: "bubble_grid", // phải bị ép về freeform_text khi đến từ Groq
                  answerBlocks: [{ startQuestion: 1, endQuestion: 3, box2d: [100, 100, 500, 500] }],
                  answersCompact: "1:A,2:C,3:-"
                })
              }
            }
          ]
        }),
        { status: 200 }
      );
    }

    throw new Error(`Unexpected URL: ${url}`);
  };

  const handler = createAiGradeHandler({
    ssmClient: mockSsm,
    fetchImpl: mockFetch,
    env: {
      GEMINI_API_KEY_SSM_PATH: "/quizmark/gemini-api-key",
      GEMINI_MODEL: "gemini-4-hydrogen",
      GEMINI_FALLBACK_MODELS: "gemini-3.6-flash",
      GROQ_API_KEY_SSM_PATH: "/quizmark/groq-api-key",
      GROQ_FALLBACK_MODELS: "qwen/qwen3.8-27b"
    }
  });

  const response = await handler({
    body: JSON.stringify({
      exam: sampleExam,
      imageBase64: Buffer.from("fake-jpeg-bytes").toString("base64"),
      mimeType: "image/jpeg"
    })
  });

  assert.equal(response.statusCode, 200);
  assert.deepEqual(calledTargets, [
    "gemini:gemini-4-hydrogen",
    "gemini:gemini-3.6-flash",
    "groq:qwen/qwen3.8-27b"
  ]);

  const payload = JSON.parse(response.body);
  assert.equal(payload.modelUsed, "groq/qwen/qwen3.8-27b");
  assert.equal(payload.sheetStyle, "freeform_text");
  assert.deepEqual(payload.answerBlocks, []);
  assert.equal(payload.examCode, "101");
  assert.equal(payload.answers.length, 3);
  assert.deepEqual(payload.answers[0], {
    questionNumber: 1,
    selectedAnswer: "A",
    correctAnswer: "A",
    isCorrect: true,
    isError: false
  });
  assert.deepEqual(payload.answers[2], {
    questionNumber: 3,
    selectedAnswer: null,
    correctAnswer: "D",
    isCorrect: false,
    isError: false
  });
});

test("computeGroqMaxTokens luôn giữ dưới trần 1000 OTPM cho cả đề 5, 50 và 100 câu", () => {
  assert.equal(computeGroqMaxTokens(5), 160);
  assert.equal(computeGroqMaxTokens(50), 420);
  assert.equal(computeGroqMaxTokens(100), 720);
  assert.ok(computeGroqMaxTokens(100) < 1000);
});

test("normalizeGeminiResult giải nén đủ đề 100 câu từ answersCompact và tự đối chiếu đáp án gốc trên Lambda", () => {
  const letters = ["A", "B", "C", "D"];
  const masterAnswers = {};
  const compactTokens = [];

  for (let q = 1; q <= 100; q += 1) {
    const key = letters[(q - 1) % 4];
    masterAnswers[String(q)] = key;
    if (q === 50) {
      compactTokens.push("50:-"); // bỏ trống
    } else if (q === 75) {
      compactTokens.push("75:X"); // lỗi khoanh đúp
    } else if (q === 80) {
      compactTokens.push("80:A,80:C"); // trùng số câu mâu thuẫn -> lỗi
    } else if (q === 99) {
      // Cố tình bỏ sót câu 99 trong chuỗi -> phải tự bù thành bỏ trống
    } else if (q === 100) {
      compactTokens.push("100:a"); // chữ thường & sai đáp án (đáp án đúng là D)
    } else {
      compactTokens.push(`${q}:${key}`);
    }
  }

  const exam100 = {
    name: "Thi thử 100 câu",
    questionCount: 100,
    codes: [{ code: "202", answers: masterAnswers }]
  };

  const result = normalizeGeminiResult(
    {
      sbd: "00999",
      studentName: "Trần Minh",
      examCode: "202",
      sheetStyle: "freeform_text",
      answerBlocks: [],
      answersCompact: compactTokens.join(",")
    },
    100,
    { exam: exam100 }
  );

  assert.equal(result.answers.length, 100);
  assert.equal(result.answers[0].isCorrect, true);
  assert.equal(result.answers[49].selectedAnswer, null); // câu 50 trống
  assert.equal(result.answers[49].isError, false);
  assert.equal(result.answers[74].isError, true); // câu 75 lỗi X
  assert.equal(result.answers[74].selectedAnswer, null);
  assert.equal(result.answers[79].isError, true); // câu 80 mâu thuẫn
  assert.equal(result.answers[98].selectedAnswer, null); // câu 99 thiếu -> tự bù trống
  assert.equal(result.answers[98].isError, false);
  assert.equal(result.answers[99].selectedAnswer, "A"); // câu 100 chọn A, đáp án đúng D -> sai
  assert.equal(result.answers[99].correctAnswer, "D");
  assert.equal(result.answers[99].isCorrect, false);

  const correctCount = result.answers.filter((a) => a.isCorrect).length;
  assert.equal(correctCount, 95);
});

test("createAiGradeHandler không crash khi chưa tạo GROQ_API_KEY trên SSM mà trả lỗi 503 của Gemini", async () => {
  resetCachedApiKeyForTest();

  const mockSsm = {
    send: async (cmd) => {
      if (cmd?.input?.Name === "/quizmark/gemini-api-key") {
        return { Parameter: { Value: "gemini-key" } };
      }
      const err = new Error("ParameterNotFound");
      err.name = "ParameterNotFound";
      throw err;
    }
  };

  const mockFetch = async () => new Response("Overloaded", { status: 503 });

  const handler = createAiGradeHandler({
    ssmClient: mockSsm,
    fetchImpl: mockFetch,
    env: {
      GEMINI_API_KEY_SSM_PATH: "/quizmark/gemini-api-key",
      GEMINI_MODEL: "gemini-4-hydrogen",
      GEMINI_FALLBACK_MODELS: "gemini-3.6-flash",
      GROQ_API_KEY_SSM_PATH: "/quizmark/groq-api-key"
    }
  });

  const response = await handler({
    body: JSON.stringify({
      exam: sampleExam,
      imageBase64: Buffer.from("fake-jpeg-bytes").toString("base64"),
      mimeType: "image/jpeg"
    })
  });

  assert.equal(response.statusCode, 503);
  const payload = JSON.parse(response.body);
  assert.match(payload.message, /503/);
});
