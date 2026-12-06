package com.bigfish.dshpet.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 临界阻尼弹簧（P4 阶段 E）。
 *
 * 用于两处 130ms 过渡：滑块松手后的碰撞盒、解除吸附时的倾斜回正。
 */
class SpringSolverTest {

    @Test
    fun `omega derives from the target duration`() {
        // 130ms 用 5 个时间常数到位 → ω ≈ 5/0.13 ≈ 38.46
        assertEquals(38.46f, SpringSolver.omegaFor(SpringSolver.CLIP_BOX_TRANSITION_MS), 0.1f)
    }

    @Test
    fun `converges without overshoot`() {
        val omega = SpringSolver.omegaFor(SpringSolver.CLIP_BOX_TRANSITION_MS)
        var value = 1f
        val target = 2f
        repeat(8) {                       // 130ms ≈ 8 帧 @60fps
            value = SpringSolver.step(value, target, omega, 1f / 60f)
            assertTrue("临界阻尼不允许过冲", value <= target + 0.001f)
        }
        assertTrue("130ms 后应基本到位", SpringSolver.settled(value, target, epsilon = 0.1f))
    }

    @Test
    fun `converges downward too`() {
        val omega = SpringSolver.omegaFor(130L)
        var value = 3f
        repeat(10) { value = SpringSolver.step(value, 1f, omega, 1f / 60f) }
        assertTrue("向下同样不过冲", value >= 1f - 0.001f)
        assertTrue(SpringSolver.settled(value, 1f, epsilon = 0.1f))
    }

    @Test
    fun `same duration at different frame rates reaches the same place`() {
        val omega = SpringSolver.omegaFor(130L)
        var a = 0f
        var b = 0f
        repeat(8) { a = SpringSolver.step(a, 100f, omega, 1f / 60f) }      // 133ms
        repeat(16) { b = SpringSolver.step(b, 100f, omega, 1f / 120f) }    // 133ms
        assertEquals("不同帧率必须到达同一位置", a, b, 1.0f)
    }

    @Test
    fun `settled uses a visible epsilon`() {
        assertTrue(SpringSolver.settled(100f, 100.2f))
        assertFalse(SpringSolver.settled(100f, 103f))
    }

    @Test
    fun `bad input returns the target instead of NaN`() {
        assertEquals(5f, SpringSolver.step(Float.NaN, 5f, 40f, 1f / 60f), 0.001f)
        assertEquals(5f, SpringSolver.step(1f, 5f, 0f, 1f / 60f), 0.001f)
        assertEquals(1f, SpringSolver.step(1f, 5f, 40f, 0f), 0.001f)
    }
}