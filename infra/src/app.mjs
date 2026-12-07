/**
 * Placeholder handler cho ImagesApiFunction (lưu ảnh S3).
 * Tách biệt hoàn toàn với aiGrade.mjs để sam build hoạt động ngay.
 */
export const handler = async () => ({
  statusCode: 501,
  headers: { "content-type": "application/json; charset=utf-8" },
  body: JSON.stringify({
    message: "S3 image routes are not implemented yet."
  })
});
