package com.bigfish.dshpet.lifecycle

import com.bigfish.dshpet.lifecycle.ScreenPowerPolicy.PowerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 屏幕电源策略（P4 阶段 4）。
 *
 * 用户定案：`SCREEN_OFF` 降频到 1fps（不停帧，保住 Choreographer 链），
 * 且**必须同步冻结物理积分**（防时间戳跳跃把宠物甩飞）。
 */
class ScreenPowerPolicyTest {

    @Test
    fun `interactive uses the display refresh rate`() {
        assertEquals(16L, ScreenPowerPolicy.frameIntervalMs(PowerState.INTERACTIVE, 60))
        assertEquals(8L, ScreenPowerPolicy.frameIntervalMs(PowerState.INTERACTIVE, 120))
    }

    @Test
    fun `throttled drops to one frame per second`() {
        assertEquals(1000L, ScreenPowerPolicy.frameIntervalMs(PowerState.THROTTLED, 60))
        assertEquals(1000L, ScreenPowerPolicy.frameIntervalMs(PowerState.THROTTLED, 120))
    }

    @Test
    fun `throttled never returns an infinite interval`() {
        // 返回 Long.MAX_VALUE 就等于停帧，会断开 Choreographer 链 —— 用户明确否决
        val interval = ScreenPowerPolicy.frameIntervalMs(PowerState.THROTTLED, 60)
        assertTrue("必须有界且有限", interval in 1..10_000L)
    }

    @Test
    fun `bad refresh rate falls back to default`() {
        assertEquals(16L, ScreenPowerPolicy.frameIntervalMs(PowerState.INTERACTIVE, 0))
        assertEquals(16L, ScreenPowerPolicy.frameIntervalMs(PowerState.INTERACTIVE, -5))
        assertEquals(16L, ScreenPowerPolicy.frameIntervalMs(PowerState.INTERACTIVE, 99_999))
    }

    @Test
    fun `physics only steps while interactive`() {
        assertTrue(ScreenPowerPolicy.shouldStepPhysics(PowerState.INTERACTIVE))
        assertFalse("锁屏期间绝不许推进物理", ScreenPowerPolicy.shouldStepPhysics(PowerState.THROTTLED))
    }

    @Test
    fun `physics delta is zeroed while throttled`() {
        assertEquals(0.0, ScreenPowerPolicy.physicsDelta(PowerState.THROTTLED, 1_200_000.0), 1e-9)
        assertEquals(0.0, ScreenPowerPolicy.physicsDelta(PowerState.THROTTLED, 0.016), 1e-9)
    }

    @Test
    fun `physics delta passes through while interactive`() {
        assertEquals(0.016, ScreenPowerPolicy.physicsDelta(PowerState.INTERACTIVE, 0.016), 1e-9)
    }

    @Test
    fun `bad delta never reaches the engine`() {
        assertEquals(0.0, ScreenPowerPolicy.physicsDelta(PowerState.INTERACTIVE, Double.NaN), 1e-9)
        assertEquals(0.0, ScreenPowerPolicy.physicsDelta(PowerState.INTERACTIVE, -1.0), 1e-9)
        assertEquals(0.0, ScreenPowerPolicy.physicsDelta(PowerState.INTERACTIVE, 0.0), 1e-9)
    }

    @Test
    fun `labels are dump friendly`() {
        assertEquals("on", ScreenPowerPolicy.label(PowerState.INTERACTIVE))
        assertEquals("1fps", ScreenPowerPolicy.label(PowerState.THROTTLED))
    }

    /**
     * 用户 2026-10-31 的真机 bug：锁屏解锁后画面还在、物理却像被主动暂停，
     * 点一次「暂停/继续」才复活。
     *
     * 根因是解锁瞬间 `KeyguardManager.isKeyguardLocked` 还滞后，`!interactive()`
     * 把 `engine.paused` 卡死在 true。语义上应该只有**用户显式暂停**才算暂停。
     */
    @Test
    fun `unlock never inherits the temporary lock pause`() {
        assertFalse(
            "锁屏造成的临时暂停不许带回解锁后",
            ScreenPowerPolicy.enginePausedAfterUnlock(userPaused = false),
        )
    }

    @Test
    fun `unlock respects an explicit user pause`() {
        assertTrue(
            "用户手动暂停过的，解锁后仍应保持暂停",
            ScreenPowerPolicy.enginePausedAfterUnlock(userPaused = true),
        )
    }

    // ---- dsh113 补刀：锁屏（屏亮但未解锁）也必须冻结 ---------------------------------

    @Test
    fun `screen off always freezes`() {
        assertTrue(ScreenPowerPolicy.shouldFreeze(interactive = false, keyguardLocked = false))
        assertTrue(
            "灭屏时锁屏标志是什么都无所谓",
            ScreenPowerPolicy.shouldFreeze(interactive = false, keyguardLocked = true),
        )
        assertEquals(
            "screenOff",
            ScreenPowerPolicy.freezeReason(interactive = false, keyguardLocked = false),
        )
    }

    @Test
    fun `a lit but locked screen stays frozen`() {
        // 这就是本轮真机 Bug：屏亮着 + 锁屏界面 → 之前被当成"解锁"放了行，
        // 用户原话「在锁屏状态下会出现碎碎念现象…让他在锁屏状态下也是保持冻结的」。
        assertTrue(
            "锁屏（屏亮但未解锁）必须冻",
            ScreenPowerPolicy.shouldFreeze(interactive = true, keyguardLocked = true),
        )
        assertEquals(
            "keyguard",
            ScreenPowerPolicy.freezeReason(interactive = true, keyguardLocked = true),
        )
    }

    @Test
    fun `only a truly unlocked screen may run`() {
        assertFalse(
            "屏亮 + 已解锁 = 唯一允许跑的组合",
            ScreenPowerPolicy.shouldFreeze(interactive = true, keyguardLocked = false),
        )
        assertEquals(
            "none",
            ScreenPowerPolicy.freezeReason(interactive = true, keyguardLocked = false),
        )
    }
}