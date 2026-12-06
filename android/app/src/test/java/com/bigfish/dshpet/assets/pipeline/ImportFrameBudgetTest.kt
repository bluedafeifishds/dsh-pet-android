package com.bigfish.dshpet.assets.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入期帧预算（56MB 红线，用户 2026-10-31 拍板）。
 *
 * 这些用例的核心价值不是"算得对"，而是把「60 帧」这个数字的真实含义钉死：
 * 它在 640×360 下是安全的，在 1080×608 下会爆，在 241 帧原素材下更爆。
 * 所以断言全部按**像素**给，而不是按帧数拍脑袋。
 */
class ImportFrameBudgetTest {

    private val shenshenW = 640
    private val shenshenH = 360

    @Test
    fun `bytesPerFrame matches ARGB_8888`() {
        assertEquals("640x360 RGBA = 921600", 921_600L, ImportFrameBudget.bytesPerFrame(640, 360))
        assertEquals("1080x608 RGBA", 2_626_560L, ImportFrameBudget.bytesPerFrame(1080, 608))
    }

    @Test
    fun `shenshen 241 frames at 24fps is capped to 60`() {
        val plan = ImportFrameBudget.plan(241, 24.0, shenshenW, shenshenH)
        // byDuration=240, byHeap=63, MAX_FRAMES=60 → 60 是帧数上限拦下的
        assertEquals("241 帧必须被砍到 60", 60, plan.acceptedFrames)
        assertEquals(ImportFrameBudget.DropReason.FRAME_CAP, plan.droppedBy)
        assertEquals(ImportFrameBudget.Strategy.TRIM_TAIL, plan.strategy)
        assertFalse("640x360 的 60 帧只有 52.7MB，不需要降分辨率", plan.needsDownscale)
        // 60 帧 × 0.88MB = 52.7MB，低于 56MB 预算
        assertTrue(
            "60 帧必须落在 56MB 预算内",
            60L * ImportFrameBudget.bytesPerFrame(shenshenW, shenshenH) <= ImportFrameBudget.HEAP_BUDGET_BYTES,
        )
    }

    @Test
    fun `the same 60 frames budget would blow up at 1080 wide`() {
        // 这条是 56MB 红线存在的全部理由：同一个帧数，换分辨率就不安全了
        val plan = ImportFrameBudget.plan(241, 24.0, 1080, 608)
        assertEquals("1080x608 下只能放 22 帧", 22, plan.acceptedFrames)
        assertEquals(ImportFrameBudget.DropReason.HEAP_CAP, plan.droppedBy)
        assertTrue(
            "22 帧必须落在预算内",
            22L * ImportFrameBudget.bytesPerFrame(1080, 608) <= ImportFrameBudget.HEAP_BUDGET_BYTES,
        )
        assertTrue(
            "23 帧就会超预算（证明 22 是紧的）",
            23L * ImportFrameBudget.bytesPerFrame(1080, 608) > ImportFrameBudget.HEAP_BUDGET_BYTES,
        )
    }

    @Test
    fun `exactly 60 frames is as-is`() {
        val plan = ImportFrameBudget.plan(60, 24.0, shenshenW, shenshenH)
        assertEquals(60, plan.acceptedFrames)
        assertEquals(ImportFrameBudget.Strategy.AS_IS, plan.strategy)
        assertEquals(ImportFrameBudget.DropReason.NONE, plan.droppedBy)
        assertEquals(24.0, plan.playbackFps, 0.0001)
    }

    @Test
    fun `long clip is capped by frame count not duration`() {
        // 12s @24fps = 288 帧：既不超时长（10s 闸门给 240），也不超字节（63），
        // 但 MAX_FRAMES=60 更小，所以结论是帧数闸门
        val plan = ImportFrameBudget.plan(288, 24.0, shenshenW, shenshenH)
        assertEquals(60, plan.acceptedFrames)
        assertEquals(ImportFrameBudget.DropReason.FRAME_CAP, plan.droppedBy)
    }

    @Test
    fun `low fps clip hits the duration gate`() {
        // 5fps 20 秒 = 100 帧：byDuration = 50 → 时长闸门最紧
        val plan = ImportFrameBudget.plan(100, 5.0, 320, 180)
        assertEquals("10 秒 @5fps = 50 帧", 50, plan.acceptedFrames)
        assertEquals(ImportFrameBudget.DropReason.DURATION_CAP, plan.droppedBy)
    }

    @Test
    fun `huge frame asks for downscale instead of silent truncation`() {
        // 4000x4000 = 64MB/帧 > 56MB 预算：连 1 帧都放不下
        val plan = ImportFrameBudget.plan(100, 24.0, 4000, 4000)
        assertTrue("必须明确要求降分辨率", plan.needsDownscale)
        assertEquals(1, plan.acceptedFrames)
    }

    @Test
    fun `resample keeps duration and lowers fps`() {
        val plan = ImportFrameBudget.plan(
            241, 24.0, shenshenW, shenshenH,
            ImportFrameBudget.Strategy.RESAMPLE_KEEP_DURATION,
        )
        assertEquals(60, plan.acceptedFrames)
        // 原片 10.04s 摊 60 帧 ≈ 6fps —— 这就是"保留完整动作"的代价
        assertEquals(5.98, plan.playbackFps, 0.05)
        assertEquals(
            "TRIM 策略不变 fps",
            24.0,
            ImportFrameBudget.plan(241, 24.0, shenshenW, shenshenH).playbackFps,
            0.01,
        )
    }

    @Test
    fun `pickFrames trim keeps a prefix`() {
        val plan = ImportFrameBudget.plan(241, 24.0, shenshenW, shenshenH)
        val picked = ImportFrameBudget.pickFrames(plan, 241)
        assertEquals(60, picked.size)
        assertEquals(1, picked.first())
        assertEquals(60, picked.last())
    }

    @Test
    fun `pickFrames resample keeps first and last`() {
        val plan = ImportFrameBudget.plan(
            241, 24.0, shenshenW, shenshenH,
            ImportFrameBudget.Strategy.RESAMPLE_KEEP_DURATION,
        )
        val picked = ImportFrameBudget.pickFrames(plan, 241)
        assertEquals(60, picked.size)
        assertEquals("首帧必取", 1, picked.first())
        assertEquals("末帧必取", 241, picked.last())
        assertTrue("下标必须严格递增", picked.toList().zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun `pickFrames returns everything when nothing is cut`() {
        val plan = ImportFrameBudget.plan(30, 24.0, shenshenW, shenshenH)
        val picked = ImportFrameBudget.pickFrames(plan, 30)
        assertEquals(30, picked.size)
        assertEquals(listOf(1, 30), listOf(picked.first(), picked.last()))
    }
}