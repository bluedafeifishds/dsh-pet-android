package com.bigfish.dshpet.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 状态机本体（P4 阶段 D）。
 *
 * 关心三件事：跳变计数准、时间驱动的自动摘除生效、随机事实轰炸后状态始终合法。
 */
class PetStateMachineTest {

    private var now = 0L

    private fun machine() = PetStateMachine(clock = { now })

    @Test
    fun `starts idle with no overlays`() {
        val m = machine()
        assertEquals(PetState.Base.IDLE, m.state.value.base)
        assertTrue(m.state.value.overlays.isEmpty())
        assertEquals(0L, m.transitions.get())
    }

    @Test
    fun `dispatch moves the state and counts the transition`() {
        val m = machine()
        m.dispatch(PhysicalFact.DragBegan(0))
        assertEquals(PetState.Base.DRAG, m.state.value.base)
        assertEquals(1L, m.transitions.get())
    }

    @Test
    fun `repeated identical facts do not inflate the counter`() {
        val m = machine()
        repeat(100) { now += 500; m.dispatch(PhysicalFact.DragBegan(0)) }
        assertEquals("只在第一次 IDLE -> DRAG 时跳变", 1L, m.transitions.get())
        assertTrue("被挡掉的事实要计数", m.filtered.get() >= 99L)
    }

    @Test
    fun `click overlay is removed by tick`() {
        val m = machine()
        m.dispatch(PhysicalFact.Tapped(0))
        assertTrue(m.state.value.has(PetState.Overlay.CLICK))

        now += TransitionTable.CLICK_OVERLAY_MS - 1
        m.tick()
        assertTrue("还没到点", m.state.value.has(PetState.Overlay.CLICK))

        now += 1
        m.tick()
        assertFalse("到点必须自动摘掉", m.state.value.has(PetState.Overlay.CLICK))
    }

    @Test
    fun `anger overlay is removed after cooldown`() {
        val m = machine()
        m.dispatch(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f))
        assertTrue(m.state.value.has(PetState.Overlay.ANGRY))

        now += TransitionTable.ANGRY_COOLDOWN_MS - 1
        m.tick()
        assertTrue(m.state.value.has(PetState.Overlay.ANGRY))

        now += 1
        m.tick()
        assertFalse(m.state.value.has(PetState.Overlay.ANGRY))
    }

    @Test
    fun `anger is suppressed during its cooldown`() {
        val m = machine()
        m.dispatch(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f))
        now += 1_000
        // 冷却期内再撞：debouncer 已过窗口，但 machine 的冷却必须挡住
        m.dispatch(PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f))
        assertEquals("冷却期内不该重复跳变", 1L, m.transitions.get())
    }

    @Test
    fun `random facts never produce an illegal state`() {
        val m = machine()
        val facts = listOf<PhysicalFact>(
            PhysicalFact.DragBegan(0),
            PhysicalFact.Released(0, 900f),
            PhysicalFact.Released(0, 100f),
            PhysicalFact.Landed(0, 200f),
            PhysicalFact.HitWall(0, PhysicalFact.Side.TOP, 400f),
            PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, 80f),
            PhysicalFact.LeftEdge(0, 10f),
            PhysicalFact.Tapped(0),
            PhysicalFact.SleepTick(0, 999_999L),
            PhysicalFact.WentAirborne(0),
        )
        val random = java.util.Random(42)
        repeat(2000) {
            now += random.nextInt(400).toLong()
            m.dispatch(facts[random.nextInt(facts.size)])
            m.tick()
            val s = m.state.value
            assertTrue("主状态必须合法", s.base in PetState.Base.entries)
            assertTrue("叠加位数量不可能超过枚举数", s.overlays.size <= PetState.Overlay.entries.size)
            assertTrue("投影一致性必须始终成立: $s", PetStateProjector.isConsistent(s))
        }
    }

    @Test
    fun `reset returns to the initial state`() {
        val m = machine()
        m.dispatch(PhysicalFact.DragBegan(0))
        m.reset(0)
        assertEquals(PetState.Base.IDLE, m.state.value.base)
        assertTrue(m.state.value.overlays.isEmpty())
    }
}