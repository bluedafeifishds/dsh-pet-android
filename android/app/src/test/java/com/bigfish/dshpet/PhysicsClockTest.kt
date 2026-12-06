package com.bigfish.dshpet

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 固定步长物理时钟（宪法第一部分第 2 条）。
 *
 * 这组断言钉的是「手感与屏幕刷新率无关」这条红线：同一段真实时间，不论按 60Hz、
 * 120Hz 还是 144Hz 喂给时钟，**累计物理步数必须相同**，插值余量必须落在 0..1。
 */
class PhysicsClockTest {

    private fun stepsOver(clock: PhysicsClock, frameSeconds: Double, seconds: Double): Int {
        var total = 0
        var elapsed = 0.0
        // 用 1e-12 的容差累加，避免浮点把最后一帧挤掉（与真机帧时间同量级）。
        while (elapsed < seconds - 1e-12) {
            total += clock.advance(frameSeconds)
            elapsed += frameSeconds
        }
        return total
    }

    @Test
    fun sixtyHertzScreenRunsOneStepPerFrame() {
        val clock = PhysicsClock()
        repeat(10) { assertEquals(1, clock.advance(1.0 / 60)) }
        assertTrue("alpha 应停在 0 附近，实际 ${clock.alpha}", abs(clock.alpha) < 1e-6)
    }

    @Test
    fun oneTwentyHertzAlternatesZeroAndOne() {
        val clock = PhysicsClock()
        var steps = 0
        repeat(20) { steps += clock.advance(1.0 / 120) }
        // 20 帧 @120Hz = 10 个物理步（0.1667s）
        assertEquals(10, steps)
    }

    @Test
    fun cumulativeStepsAreIdenticalAcrossRefreshRates() {
        val at60 = stepsOver(PhysicsClock(), 1.0 / 60, 1.0)
        val at120 = stepsOver(PhysicsClock(), 1.0 / 120, 1.0)
        val at144 = stepsOver(PhysicsClock(), 1.0 / 144, 1.0)
        assertEquals("60Hz 一秒应正好 60 步", 60, at60)
        assertEquals("120Hz 一秒也必须 60 步", at60, at120)
        assertEquals("144Hz 一秒也必须 60 步", at60, at144)
    }

    @Test
    fun alphaStaysInsideUnitInterval() {
        val clock = PhysicsClock()
        for (frame in listOf(0.001, 0.008, 0.0166, 0.033, 0.049)) {
            clock.advance(frame)
            assertTrue("alpha 越界：${clock.alpha}", clock.alpha in 0.0..1.0)
        }
    }

    @Test
    fun longStallIsCappedAndRecorded() {
        val clock = PhysicsClock()
        // 卡顿 1 秒：最多补 5 步，其余丢弃并记账（不允许一次快进几百步）。
        val steps = clock.advance(1.0)
        assertEquals(5, steps)
        assertTrue("丢弃时间应被记账，实际 ${clock.droppedSeconds}", clock.droppedSeconds > 0.9)
    }

    @Test
    fun nonPositiveOrNonFiniteTimeAdvancesNothing() {
        val clock = PhysicsClock()
        assertEquals(0, clock.advance(0.0))
        assertEquals(0, clock.advance(-0.5))
        assertEquals(0, clock.advance(Double.NaN))
        assertEquals(0, clock.advance(Double.POSITIVE_INFINITY))
    }

    @Test
    fun resetDropsTheRemainder() {
        val clock = PhysicsClock()
        clock.advance(1.0 / 60)
        clock.advance(0.01)   // 留一点余量
        clock.reset()
        assertEquals(1.0, clock.alpha, 1e-9)
        assertEquals(1, clock.advance(1.0 / 60))
    }
}