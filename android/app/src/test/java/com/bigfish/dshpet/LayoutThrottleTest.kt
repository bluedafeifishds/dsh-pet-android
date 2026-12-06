package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 窗口重排节流（2026-10-24 回炉·问题 4 的守门测试）。
 *
 * 用户原话：「ACTION_MOVE 里的 updateViewLayout 必须做 16ms（60fps）的节流，
 * 避免高频刷新阻塞主线程。」
 *
 * 这条规则在 JVM 里没法用真实 WindowManager 验证（`updateViewLayout` 是跨进程 IPC，
 * 单测里拿不到），所以把节流逻辑抽成纯类 [LayoutThrottle]，在这里把语义钉死：
 * ①同一 16ms 窗口只放行一次；②被挡的那次**不是丢掉**而是记 pending（否则手指停下时
 * 窗口会停在旧位置）；③松手等必须精确的时刻用 force 直接放行。
 */
class LayoutThrottleTest {

    @Test
    fun theFirstLayoutAlwaysPasses() {
        val throttle = LayoutThrottle()
        assertTrue("还没排过，第一次必须放行", throttle.allow(1_000))
        assertFalse("没有待办", throttle.pending)
    }

    @Test
    fun movesWithinTheSameFrameAreDeferredNotDropped() {
        val throttle = LayoutThrottle()
        assertTrue(throttle.allow(1_000))
        // 120Hz 屏：8ms 后就来下一条 MOVE，此时不该再 IPC 一次。
        assertFalse("8ms 内不许第二次重排", throttle.allow(1_008))
        assertTrue("被挡下的那次要记成 pending，交给帧循环补", throttle.pending)
        // 到点补最后一跳，窗口才不会落后于引擎。
        assertTrue("满 16ms 必须放行", throttle.allow(1_016))
        assertFalse("放行后待办清空", throttle.pending)
    }

    @Test
    fun forceBypassesTheInterval() {
        val throttle = LayoutThrottle()
        assertTrue(throttle.allow(1_000))
        assertFalse(throttle.allow(1_004))
        assertTrue("松手/点击这类必须精确的时刻要能强制放行", throttle.allow(1_005, force = true))
        assertFalse("强制放行也算清掉待办", throttle.pending)
        // 强制放行之后，节奏重新从这个时刻开始算。
        assertFalse(throttle.allow(1_015))
        assertTrue(throttle.allow(1_021))
    }

    @Test
    fun theIntervalIsExactlySixtyFps() {
        val throttle = LayoutThrottle()
        assertTrue(throttle.allow(0))
        assertFalse("15ms 还不够", throttle.allow(15))
        assertTrue("16ms 就是 60fps 的那一帧", throttle.allow(16))
    }

    @Test
    fun resetForgetsTheRhythm() {
        val throttle = LayoutThrottle()
        assertTrue(throttle.allow(1_000))
        assertFalse(throttle.allow(1_001))
        throttle.reset()
        assertTrue("窗口重挂后第一帧必须立刻排", throttle.allow(1_002))
        assertFalse(throttle.pending)
    }

    @Test
    fun theDefaultIntervalIsSixteenMilliseconds() {
        assertEquals("60fps 的一帧", 16L, LayoutThrottle.DEFAULT_INTERVAL_MS)
    }

    /**
     * 用户 2026-10-24（拖拽第一瞬间卡顿）要的「频率」证据：**高刷屏的 MOVE 流必须被压到 60/s**。
     *
     * 120Hz 屏上手指一动每 8ms 就有一条 ACTION_MOVE，每条都会走一次 render。旧代码
     * 「每个 MOVE 一次 updateViewLayout」，也就是每秒 ~120 次跨进程 IPC，主线程预算
     * 全花在 `system_server` 往返上——表现就是「刚按下、刚开始动」的那一下发涩。
     * 这里按真实的 126 条输入（0..1000ms，步长 8ms）跑一遍，钉死上限与下限：
     * 上限 63（1000/16 = 62.5，首帧免计），下限 60（别为了省 IPC 掉成 30fps）。
     */
    @Test
    fun aBoostedRefreshMoveStreamIsCappedAtSixtyLayoutsPerSecond() {
        val throttle = LayoutThrottle()
        var passed = 0
        for (step in 0..125) {
            val now = step * 8L          // 120Hz：每 8ms 一条 MOVE
            if (throttle.allow(now)) passed++
        }
        assertTrue("120Hz 输入 1 秒最多 63 次重排（16ms 一格），实测 $passed", passed <= 63)
        assertTrue("也不能压过头掉到 60fps 以下，实测 $passed", passed >= 60)
    }

    /**
     * 换动画段（按下起手 idle→drag）必须**立刻**落地，不许被节流延后一帧。
     *
     * 窗口尺寸跟着当前 clip 走：idle crop 252×274、drag crop 264×308，换段时 x/y/宽/高
     * 会整块变。服务层用 `force`（换段也算必须精确的时刻）走的就是这条路径——
     * 如果被挡下，画面已经按新 clip 画了、窗口还是旧尺寸，第一帧就错位再跳。
     */
    @Test
    fun aPoseChangeIsNeverDelayedByTheThrottle() {
        val throttle = LayoutThrottle()
        assertTrue("常规一帧", throttle.allow(1_000))
        assertFalse("8ms 后的普通 MOVE 要等", throttle.allow(1_008))
        assertTrue("同一毫秒内换姿势也必须立刻放行", throttle.allow(1_008, force = true))
        assertFalse("放行后待办清空", throttle.pending)
        assertFalse("换姿势之后重新按 16ms 计时", throttle.allow(1_016))
        assertTrue(throttle.allow(1_024))
    }
}
