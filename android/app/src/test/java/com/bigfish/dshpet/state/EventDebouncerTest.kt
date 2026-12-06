package com.bigfish.dshpet.state

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 事实去重 + 边缘滞后（P4 阶段 D）。
 *
 * 最要紧的一条是「抖动不刷状态」：宠物停在边缘阈值附近时，
 * 没有滞后就会每帧 ATTACHED ↔ MOVE 来回跳，渲染层看到的就是"宠物在抖"。
 * 项目里踩过同类坑（灵动岛双驱动），所以这里必须有用例钉死。
 */
class EventDebouncerTest {

    private var now = 0L
    private fun debouncer(quietMs: Long = 120L) = EventDebouncer(clock = { now }, quietMs = quietMs)

    private val idle = PetState.of(PetState.Base.IDLE)
    private val attached = PetState.of(PetState.Base.IDLE, PetState.Overlay.ATTACHED)

    @Test
    fun `first fact always passes`() {
        assertTrue(debouncer().accept(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f), idle))
    }

    @Test
    fun `same fact within the quiet window is dropped`() {
        val d = debouncer()
        assertTrue(d.accept(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f), idle))
        now += 50
        assertFalse("静默窗口内重复撞墙必须丢弃", d.accept(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f), idle))
        now += 100
        assertTrue("窗口过去后可以再放行", d.accept(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f), idle))
    }

    @Test
    fun `different pets do not share the quiet window`() {
        val d = debouncer()
        assertTrue(d.accept(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f), idle))
        assertTrue("另一只宠物不该被牵连", d.accept(PhysicalFact.HitWall(1, PhysicalFact.Side.LEFT, 300f), idle))
    }

    @Test
    fun `edge entry requires enough depth`() {
        val d = debouncer()
        assertFalse("压入 39px 不够", d.accept(PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, 39f), idle))
        assertTrue("压入 40px 才算贴上", d.accept(PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, 40f), idle))
    }

    @Test
    fun `edge entry is ignored when already attached`() {
        val d = debouncer()
        assertFalse(d.accept(PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, 99f), attached))
    }

    @Test
    fun `edge exit requires the deeper threshold`() {
        val d = debouncer()
        assertFalse("退到 60px 还没算离开", d.accept(PhysicalFact.LeftEdge(0, 60f), attached))
        assertTrue("退到 59px 才算离开", d.accept(PhysicalFact.LeftEdge(0, 59f), attached))
    }

    @Test
    fun `edge exit is ignored when not attached`() {
        val d = debouncer()
        assertFalse(d.accept(PhysicalFact.LeftEdge(0, 0f), idle))
    }

    @Test
    fun `hysteresis prevents state flapping around the threshold`() {
        // 关键用例：在 39/41 之间抖动时，状态跳变必须为 0 次
        val machine = PetStateMachine(clock = { now })
        val d = debouncer()
        var accepted = 0
        for (i in 0 until 20) {
            now += 200        // 每次都过了静默窗口，只让滞后起作用
            val depth = if (i % 2 == 0) 39f else 41f
            val fact = PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, depth)
            if (d.accept(fact, machine.state.value)) {
                accepted++
                machine.dispatch(fact)
            }
        }
        assertTrue("标签在阈值附近抖动时只该进一次", accepted <= 1)
        assertTrue("必须已经贴上", machine.state.value.has(PetState.Overlay.ATTACHED))
    }

    @Test
    fun `reset forgets history for one pet`() {
        val d = debouncer()
        assertTrue(d.accept(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f), idle))
        d.reset(0)
        assertTrue("重置后同一宠物可以立刻再触发", d.accept(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f), idle))
    }
}