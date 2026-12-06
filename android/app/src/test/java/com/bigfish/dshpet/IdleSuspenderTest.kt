package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 挂起冻结（dsh113「防扰民」口径）。
 *
 * 用户原话：「手机锁屏状态下（屏幕黑了），我们的桌宠居然还在后台继续播放碎碎念语音，
 * 半夜吓死个人！」以及明确的四条要求：
 * ①锁屏即冻结、不等 10 秒；②解锁自动恢复；③触摸兜底；④**亮屏正常使用时千万别冻**
 * （「待机状态下还有很多动作…你 10 秒钟后冻结会导致无法播放后续的动作」）。
 *
 * 第④条推翻了 dsh112 的"亮屏静止 10 秒也挂起"，所以这里专门钉死：
 * **亮屏时无论静止多久都不许挂**。
 */
class IdleSuspenderTest {

    private val t0 = 1_000_000L

    @Test
    fun `screen off freezes immediately without waiting ten seconds`() {
        val s = IdleSuspender()
        s.noteInteraction(t0)
        s.suspendForLock("screenOff")
        assertTrue("锁屏必须立刻挂起", s.suspended)
        assertEquals("原因要能进 dump", "suspended:screenOff", s.label())
        // 挂起态在帧回调里必须一直保持，不会被"又过了一帧"解掉
        assertTrue(s.tick(t0 + 16, still = true, screenOff = true))
    }

    @Test
    fun `screen on never auto suspends no matter how long it idles`() {
        val s = IdleSuspender()
        s.noteInteraction(t0)
        // 亮屏 + 静止 5 分钟：一次都不许挂（待机动画要能继续播）
        for (minutes in 1..5) {
            assertFalse("亮屏静止 ${minutes}min 不许挂",
                s.tick(t0 + minutes * 60_000L, still = true, screenOff = false))
        }
        assertFalse(s.suspended)
    }

    @Test
    fun `a missed screen off broadcast is backstopped after ten still seconds`() {
        val s = IdleSuspender()
        s.noteInteraction(t0)
        // 灭屏但广播丢了：10 秒静止后补挂（只在 screenOff=true 的路径上）
        assertFalse("还没满 10 秒", s.tick(t0 + 9_999, still = true, screenOff = true))
        assertTrue("满 10 秒补挂", s.tick(t0 + 10_000, still = true, screenOff = true))
        assertEquals("补挂原因要区分于锁屏广播", "suspended:stale", s.label())
    }

    @Test
    fun `anything still moving blocks the backstop`() {
        val s = IdleSuspender()
        s.noteInteraction(t0)
        assertFalse("白饭还在滚/宠物在走时不许挂",
            s.tick(t0 + 60_000, still = false, screenOff = true))
        // 判"静止"的那一帧重新起算
        assertFalse(s.tick(t0 + 60_100, still = true, screenOff = true))
        assertTrue(s.tick(t0 + 70_100, still = true, screenOff = true))
    }

    @Test
    fun `unlock or touch wakes it and restarts the clock`() {
        val s = IdleSuspender()
        s.noteInteraction(t0)
        s.suspendForLock("screenOff")
        s.resumeOnUnlock(t0 + 20_000)
        assertFalse("解锁立刻恢复", s.suspended)
        assertEquals("恢复后 dump 应显示 none", "none", s.label())
        // 触摸兜底：任何交互都走 noteInteraction
        s.suspendForLock("invisible")
        s.noteInteraction(t0 + 21_000)
        assertFalse("手指点一下也必须能解冻", s.suspended)
        assertFalse("亮屏下醒了就不会马上再挂", s.tick(t0 + 22_000, still = true, screenOff = false))
    }

    @Test
    fun `suspension keeps a heartbeat frame rate rather than stopping the loop`() {
        // 不能停帧：Choreographer 链断掉后重建代价极高（锁屏幽灵化的老坑）。
        assertEquals(1.0, IdleSuspender().frameRateWhileSuspended(), 1e-9)
    }

    @Test
    fun `a bogus clock never triggers the backstop`() {
        val s = IdleSuspender()
        s.noteInteraction(t0)
        assertFalse("时钟为 0 时宁可不省电也不能乱冻",
            s.tick(0L, still = true, screenOff = true))
    }
}