package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 帧节奏（用户 2026-10-18 红牌：动画严重卡顿）。
 *
 * 锁的是「24fps 的素材在 60Hz 的 vsync 上必须还是 24fps」——老的墙钟闸门
 * （距上次 ≥ 41.7ms 才出帧）只会出到 20fps，而且每帧都是同一个 50ms 步长。
 */
class FramePacingTest {

    private val vsync = 16_666_667L

    @Test
    fun `a 24fps clip keeps its cadence on a 60Hz vsync`() {
        val interval = (FramePacing.intervalSeconds(24.0) * 1e9).toLong()
        var due = 0L
        var fires = 0
        var lastFire = 0L
        val gaps = ArrayList<Long>()
        for (frame in 1..600) {
            val now = frame * vsync
            val next = FramePacing.due(now, due, interval)
            if (next != null) {
                fires++
                if (lastFire > 0L) gaps += now - lastFire
                lastFire = now
                due = next
            }
        }
        assertEquals("10 秒该出 240 帧（旧写法只有 200）", 240.0, fires.toDouble(), 3.0)
        assertTrue("帧间隔要落在 2~3 个 vsync（33~50ms）：$gaps",
            gaps.all { it >= vsync * 2 && it <= vsync * 3 + 1 })
    }

    @Test
    fun `a stall is not replayed as a burst of catch-up frames`() {
        val interval = 100_000_000L
        // 被挂起了 1 秒：只出这一帧，到期时刻推到「现在 + 一个间隔」，不补 10 帧。
        val next = FramePacing.due(1_000_000_000L, 0L, interval)!!
        assertEquals(1_100_000_000L, next)
        assertNull("还没到期就不许出帧", FramePacing.due(1_050_000_000L, next, interval))
    }

    @Test
    fun `a walking pet follows every vsync`() {
        val interval = (FramePacing.intervalSeconds(60.0) * 1e9).toLong()
        var due = 0L
        var fires = 0
        for (frame in 1..120) {
            FramePacing.due(frame * vsync, due, interval)?.let { due = it; fires++ }
        }
        assertTrue("跑动时该贴着 vsync：2 秒出了 $fires 帧", fires >= 118)
    }

    @Test
    fun `nonsense frame rates fall back instead of stalling`() {
        assertEquals(1.0 / 24.0, FramePacing.intervalSeconds(Double.NaN), 1e-12)
        assertTrue(FramePacing.intervalSeconds(0.0) <= 1.0)
        assertTrue(FramePacing.intervalSeconds(9999.0) >= 1.0 / 60)
    }
}