import test from "node:test";
import assert from "node:assert/strict";

// Để test chạy độc lập bằng Node.js mà không bắt buộc cài @aws-sdk/client-ssm trước,
// ta import trực tiếp aiGrade.mjs sau khi kiểm tra hoặc truyền mock ssmClient + fetchImpl.
const { createAiGradeHandler, validateRequestPayload, resetCachedApiKeyForTest } = await import("../src/aiGrade.mjs");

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
