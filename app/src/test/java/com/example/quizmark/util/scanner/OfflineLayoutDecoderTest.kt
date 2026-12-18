package com.example.quizmark.util.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLayoutDecoderTest {

    @Test
    fun letterboxComputesSymmetricPaddingForPortraitImage() {
        val tf = OfflineLayoutDecoder.computeLetterbox(srcW = 1000, srcH = 2000, targetSize = 640)
        assertEquals(0.32f, tf.scale, 1e-4f)
        assertEquals(320, tf.resizedW)
        assertEquals(640, tf.resizedH)
        assertEquals(160f, tf.padX, 1e-3f)
        assertEquals(0f, tf.padY, 1e-3f)
    }

    @Test
    fun decodesChannelsFirstYoloOutputAndAppliesPerClassNms() {
        val tf = OfflineLayoutDecoder.computeLetterbox(srcW = 1000, srcH = 1000, targetSize = 640)
        // 3 anchor: anchor 0 & 1 trùng nhau lớp ANSWER_BLOCK (giữ anchor 1 score cao hơn), anchor 2 lớp SBD_GRID
        val channels = Array(8) { FloatArray(3) }

        // Anchor 0: ANSWER_BLOCK score 0.72
        channels[0][0] = 320f; channels[1][0] = 400f; channels[2][0] = 200f; channels[3][0] = 300f
        channels[4 + LayoutRegionClass.ANSWER_BLOCK.classId][0] = 0.72f

        // Anchor 1: ANSWER_BLOCK chồng khít (IoU > 0.8), score 0.91 -> thắng NMS
        channels[0][1] = 324f; channels[1][1] = 402f; channels[2][1] = 202f; channels[3][1] = 298f
        channels[4 + LayoutRegionClass.ANSWER_BLOCK.classId][1] = 0.91f

        // Anchor 2: SBD_GRID nằm vùng riêng, score 0.85
        channels[0][2] = 200f; channels[1][2] = 160f; channels[2][2] = 140f; channels[3][2] = 160f
        channels[4 + LayoutRegionClass.SBD_GRID.classId][2] = 0.85f

        val detections = OfflineLayoutDecoder.decodeChannelsFirst(
            channels = channels,
            transform = tf,
            confThreshold = 0.30f,
            iouThreshold = 0.45f
        )

        assertEquals(2, detections.size)
        val ans = detections.first { it.regionClass == LayoutRegionClass.ANSWER_BLOCK }
        val sbd = detections.first { it.regionClass == LayoutRegionClass.SBD_GRID }
        assertEquals(0.91f, ans.confidence, 1e-4f)
        assertEquals(0.85f, sbd.confidence, 1e-4f)
        assertTrue(ans.left in 340f..360f)
        assertTrue(ans.right in 655f..675f)
    }

    @Test
    fun supportsNormalizedZeroToOneCoordinates() {
        val tf = OfflineLayoutDecoder.computeLetterbox(srcW = 640, srcH = 640, targetSize = 640)
        val channels = Array(8) { FloatArray(1) }
        channels[0][0] = 0.5f; channels[1][0] = 0.5f; channels[2][0] = 0.5f; channels[3][0] = 0.5f
        channels[4 + LayoutRegionClass.EXAM_CODE_GRID.classId][0] = 0.88f

        val detections = OfflineLayoutDecoder.decodeChannelsFirst(channels, tf)
        assertEquals(1, detections.size)
        assertEquals(LayoutRegionClass.EXAM_CODE_GRID, detections[0].regionClass)
        assertEquals(160f, detections[0].left, 1f)
        assertEquals(480f, detections[0].right, 1f)
    }
}
