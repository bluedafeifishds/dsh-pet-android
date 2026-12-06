package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 闲置态自定义动作（dsh115，用户 2026-11-07）。
 *
 * 用户原话：「可以给不同状态自定义动作（比如闲置默认生气等动作…想要桌宠长时间闲置
 * 加个自动喂食功能，随后就在闲置那里加个长时间待机吃白饭，又或者是素材包中的其他喂食等）」。
 *
 * 判定要防三件事：
 * ①没到点就播（阈值形同虚设）；②播完还一直重播（刷屏）；
 * ③不在闲置态（在走/在点/在拖）也计数——那样"点一下立刻接着播旧动作"。
 */
class IdleActionPolicyTest {

    private val t0 = 1_000_000L

    private fun tick(p: IdleActionPolicy, ms: Long, clip: String = "eat_clip",
                     after: Float = 30f, idling: Boolean = true, now: Long = t0) =
        p.tick(dtMs = ms, clipId = clip, afterSeconds = after, idling = idling, nowMs = now)

    @Test
    fun `it fires exactly once when the threshold is reached`() {
        val p = IdleActionPolicy()
        var fired = false
        repeat(299) { if (tick(p, 100)) fired = true }   // 29.9 秒
        assertFalse("29.9 秒还不许播", fired)
        assertTrue("满 30 秒要播", tick(p, 100))
        assertFalse("同一轮闲置里不许重播", tick(p, 100))
        assertFalse(tick(p, 60_000, now = t0 + 60_000))
    }

    @Test
    fun `leaving idle resets the streak`() {
        val p = IdleActionPolicy()
        repeat(250) { tick(p, 100) }          // 25 秒
        tick(p, 100, idling = false)          // 走了一步
        assertEquals("离开闲置态立刻清零", 0L, p.idleMs())
        var fired = false
        repeat(299) { if (tick(p, 100)) fired = true }
        assertFalse("重新计满 30 秒之前不许播", fired)
        assertTrue(tick(p, 100))
    }

    @Test
    fun `an interaction restarts the count but keeps the cooldown`() {
        val p = IdleActionPolicy(cooldownMs = 5 * 60_000L)
        var firstFire = 0
        repeat(300) { if (tick(p, 100)) firstFire++ }
        assertEquals("满 30 秒那一帧要触发，且只触发一次", 1, firstFire)
        p.noteInteraction()
        // 立刻又静坐满 30 秒：冷却还没过，不许立刻再播
        var fired = false
        repeat(300) { if (tick(p, 100, now = t0 + 31_000)) fired = true }
        assertFalse("5 分钟冷却期内不许重播", fired)
        assertTrue("冷却过后可以再播", tick(p, 100, now = t0 + 6 * 60_000L))
    }

    @Test
    fun `a blank clip or a zero threshold disables it entirely`() {
        assertFalse("没绑定动作 = 关闭", tick(IdleActionPolicy(), 10_000, clip = ""))
        assertFalse("阈值 0 = 关闭", tick(IdleActionPolicy(), 10_000, after = 0f))
        assertFalse("阈值非法", tick(IdleActionPolicy(), 10_000, after = Float.NaN))
    }

    @Test
    fun `a bogus frame delta never advances the clock`() {
        val p = IdleActionPolicy()
        repeat(400) { tick(p, 0) }
        assertEquals("0ms 帧不该累计", 0L, p.idleMs())
        tick(p, -100)
        assertEquals("负 dt 也不许把计数拖回去", 0L, p.idleMs())
    }
}