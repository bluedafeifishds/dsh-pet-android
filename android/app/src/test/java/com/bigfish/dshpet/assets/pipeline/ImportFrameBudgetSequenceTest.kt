package com.bigfish.dshpet.assets.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 序列帧红线（用户 2026-11-07 拍板）：
 *
 * - 单文件动图（GIF/APNG/单 WebP）维持 60 帧 / 10 秒截断；
 * - 专业序列帧（`f_0001.webp … f_0242.webp`）放宽到 **1500 帧 / 60 秒**；
 * - 序列帧**绝对禁止抽帧、截断、变速**：241 帧 @24fps 必须原速播完（10.04s）；
 * - 超限的唯一合法处置是**整段拒收**（让用户看见少了哪段），不是偷偷砍一半。
 */
class ImportFrameBudgetSequenceTest {

    private val w = 640
    private val h = 360

    private fun sequence(frames: Int, fps: Double, width: Int = w, height: Int = h) =
        ImportFrameBudget.plan(frames, fps, width, height, profile = ImportFrameBudget.Profile.FRAME_SEQUENCE)

    @Test
    fun `241 frames at 24 fps keep every frame and the source fps`() {
        val plan = sequence(241, 24.0)
        assertEquals("241 帧一帧都不能少", 241, plan.acceptedFrames)
        assertEquals("不许变速", 24.0, plan.playbackFps, 1e-9)
        assertEquals(ImportFrameBudget.Strategy.AS_IS, plan.strategy)
        assertFalse(plan.rejected)
        assertFalse("逐帧解码不需要降分辨率", plan.needsDownscale)
        // 241 / 24 * 1000 = 10041.67ms → 原速播完只要 10.04 秒
        assertEquals(10_041L, plan.sourceDurationMs)
    }

    @Test
    fun `pickFrames keeps the whole 1-based sequence in order`() {
        val plan = sequence(241, 24.0)
        val picked = ImportFrameBudget.pickFrames(plan, 241)
        assertEquals(241, picked.size)
        assertEquals(1, picked.first())
        assertEquals(241, picked.last())
        assertTrue("必须是连续递增，不能抽帧", (0 until picked.size - 1).all { picked[it + 1] == picked[it] + 1 })
    }

    @Test
    fun `more than 1500 frames is rejected instead of trimmed`() {
        val plan = sequence(1501, 24.0)
        assertTrue(plan.rejected)
        assertEquals(0, plan.acceptedFrames)
        assertEquals(ImportFrameBudget.DropReason.FRAME_CAP, plan.droppedBy)
        assertEquals(24.0, plan.playbackFps, 1e-9)
    }

    @Test
    fun `longer than 60 seconds is rejected`() {
        // 1200 帧 @15fps = 80 秒：帧数没超，时长超了
        val plan = sequence(1200, 15.0)
        assertTrue(plan.rejected)
        assertEquals(ImportFrameBudget.DropReason.DURATION_CAP, plan.droppedBy)
    }

    @Test
    fun `exactly 1500 frames at 25 fps is the inclusive boundary`() {
        val plan = sequence(1500, 25.0) // 正好 60.0 秒
        assertFalse("边界值必须放行", plan.rejected)
        assertEquals(1500, plan.acceptedFrames)
    }

    @Test
    fun `the heap gate does not truncate sequences because playback is streaming`() {
        // 4K 序列帧：1440 帧 @24fps 正好 60 秒；整段同时驻留早就爆了，
        // 但播放只驻留 lookahead 几帧，所以不按字节预算砍帧
        val plan = sequence(1440, 24.0, 2160, 1215)
        assertFalse(plan.rejected)
        assertEquals("不得因字节预算截断", 1440, plan.acceptedFrames)
        assertEquals(ImportFrameBudget.Strategy.AS_IS, plan.strategy)
    }

    @Test
    fun `single file animation keeps the old 60 frames cap`() {
        val plan = ImportFrameBudget.plan(241, 24.0, w, h, profile = ImportFrameBudget.Profile.ANIMATED_FILE)
        assertEquals("单文件动图仍然 60 帧硬截断", 60, plan.acceptedFrames)
        assertFalse("截断不是拒收", plan.rejected)
    }
}