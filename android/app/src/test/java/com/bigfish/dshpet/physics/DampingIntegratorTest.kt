package com.bigfish.dshpet.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阻尼积分（P4 阶段 E）。
 *
 * 最值钱的一条是「帧率无关」：同一段时长、不同帧率切分，衰减结果必须一致。
 * 写成 `v *= damping`（每帧）会让 120Hz 机器比 60Hz 更粘，这是最经典的手感 bug。
 */
class DampingIntegratorTest {

    private fun state(x: Float = 0f, y: Float = 0f, vx: Float = 0f, vy: Float = 0f) =
        MotionState(x = x, y = y, vx = vx, vy = vy)

    @Test
    fun `decay is frame rate independent`() {
        val fast = state(vx = 100f)
        val slow = state(vx = 100f)
        val fastSleep = IntArray(1)
        val slowSleep = IntArray(1)

        // 同一秒：60 帧 vs 120 帧
        repeat(60) { DampingIntegrator.step(fast, 1f / 60f, 0f, 0.9f, fastSleep) }
        repeat(120) { DampingIntegrator.step(slow, 1f / 120f, 0f, 0.9f, slowSleep) }

        assertEquals("60Hz 与 120Hz 的衰减必须一致", fast.vx, slow.vx, 0.5f)
    }

    @Test
    fun `gravity accelerates downward`() {
        val m = state()
        val sleep = IntArray(1)
        repeat(10) { DampingIntegrator.step(m, 1f / 60f, 1000f, 0.99f, sleep) }
        assertTrue("重力必须让 vy 变正（向下）", m.vy > 0f)
        assertTrue("y 必须增加", m.y > 0f)
    }

    @Test
    fun `no gravity means constant velocity straight line`() {
        val m = state(vx = 120f)
        val sleep = IntArray(1)
        repeat(30) { DampingIntegrator.step(m, 1f / 60f, 0f, 0.99f, sleep) }
        assertTrue("vx 应基本不变", kotlin.math.abs(m.vx - 120f) < 15f)
        assertEquals("关重力时 y 不该动", 0f, m.y, 0.001f)
    }

    @Test
    fun `pet falls asleep after sustained low speed`() {
        // 已经快停下（低于 SLEEP_SPEED）：连续 3 帧就该入睡
        val m = state(vx = 0.5f)
        val sleep = IntArray(1)
        repeat(DampingIntegrator.SLEEP_FRAMES + 2) {
            DampingIntegrator.step(m, 1f / 60f, 0f, 0.9f, sleep)
        }
        assertTrue("持续低速必须入睡", m.sleeping)
        assertEquals("入睡必须把速度清零", 0f, m.vx, 0.001f)
    }

    @Test
    fun `decay eventually crosses the sleep threshold`() {
        // 从 1.2 衰减到 1.0 以下：damping=0.9/s 下约需 100+ 帧
        val m = state(vx = 1.2f)
        val sleep = IntArray(1)
        repeat(200) { DampingIntegrator.step(m, 1f / 60f, 0f, 0.9f, sleep) }
        assertTrue("正常速度最终也会衰减入睡", m.sleeping)
    }

    @Test
    fun `sleeping pet does not move`() {
        val m = state(x = 100f, vx = 500f)
        m.sleeping = true
        val sleep = IntArray(1)
        val result = DampingIntegrator.step(m, 1f / 60f, 1000f, 0.9f, sleep)
        assertFalse(result.moved)
        assertEquals("睡着就不该动", 100f, m.x, 0.001f)
    }

    @Test
    fun `nan velocity is zeroed instead of propagating`() {
        val m = state(vx = Float.NaN)
        val sleep = IntArray(1)
        DampingIntegrator.step(m, 1f / 60f, 0f, 0.9f, sleep)
        assertEquals("NaN 必须被清掉", 0f, m.vx, 0.001f)
    }

    @Test
    fun `single frame displacement is capped`() {
        val m = state(x = 0f, vx = 100000f)
        val sleep = IntArray(1)
        // 极端丢帧：dt = 3s
        DampingIntegrator.step(m, 3f, 0f, 1f, sleep)
        assertTrue(
            "单帧位移必须被限幅，否则锁屏回来会瞬移穿墙",
            kotlin.math.abs(m.x) <= DampingIntegrator.MAX_STEP_PER_FRAME + 0.01f,
        )
    }

    @Test
    fun `bounce speed respects restitution ceiling`() {
        val bounced = DampingIntegrator.bounceSpeed(impact = 1000f, restitution = 0.5f, minBounce = 10f)
        assertEquals("弹性被夹到 0.2", 200f, bounced, 0.01f)
    }

    @Test
    fun `min bounce keeps the pet bouncing forever`() {
        // 连续撞击：靠 minBounce 保证速度不衰减到 0，这才是"无限弹跳"
        var speed = 100f
        repeat(20) {
            speed = DampingIntegrator.bounceSpeed(speed, restitution = 0.2f, minBounce = 60f)
        }
        assertEquals("若干次后稳定在 minBounce，不会停", 60f, speed, 0.01f)
        assertTrue("必须仍然在动", speed > 0f)
    }

    @Test
    fun `zero impact yields min bounce`() {
        assertEquals(60f, DampingIntegrator.bounceSpeed(0f, 0.2f, 60f), 0.01f)
    }
}