package com.bigfish.dshpet.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 状态转换表（P4 阶段 D）。
 *
 * 这是整套状态机里**唯一能穷举**的部分，所以每条规则都要有用例。
 * 特别钉死一条：未命中规则必须返回 null，禁止兜底跳 IDLE——
 * 否则状态机的 bug 会伪装成"宠物偶尔发呆"，永远查不出来。
 */
class TransitionTableTest {

    private val start = PetState.of(PetState.Base.IDLE)

    private fun fact(f: PhysicalFact) = f

    @Test
    fun `state renders as dump friendly string`() {
        assertEquals("idle", start.toString())
        val busy = PetState.of(PetState.Base.MOVE, PetState.Overlay.ANGRY, PetState.Overlay.ATTACHED)
        assertEquals("move+angry+attached", busy.toString())
    }

    @Test
    fun `drag begins from idle`() {
        val next = TransitionTable.reduce(start, PhysicalFact.DragBegan(0))
        assertEquals(PetState.Base.DRAG, next!!.base)
    }

    @Test
    fun `drag clears click and attach overlays`() {
        val busy = PetState.of(PetState.Base.IDLE, PetState.Overlay.CLICK, PetState.Overlay.ATTACHED)
        val next = TransitionTable.reduce(busy, PhysicalFact.DragBegan(0))!!
        assertEquals(PetState.Base.DRAG, next.base)
        assertFalse("拖动中不该还挂着 CLICK", next.has(PetState.Overlay.CLICK))
        assertFalse("拖动必须解除贴边", next.has(PetState.Overlay.ATTACHED))
    }

    @Test
    fun `drag began is ignored when already dragging`() {
        val dragging = PetState.of(PetState.Base.DRAG)
        assertNull("重复 DragBegan 不该产生跳变", TransitionTable.reduce(dragging, PhysicalFact.DragBegan(0)))
    }

    @Test
    fun `slow release returns to idle`() {
        val dragging = PetState.of(PetState.Base.DRAG)
        val next = TransitionTable.reduce(dragging, PhysicalFact.Released(0, flingSpeed = 100f))!!
        assertEquals(PetState.Base.IDLE, next.base)
    }

    @Test
    fun `fast release throws the pet`() {
        val dragging = PetState.of(PetState.Base.DRAG)
        val next = TransitionTable.reduce(dragging, PhysicalFact.Released(0, flingSpeed = 900f))!!
        assertEquals(PetState.Base.THROWN, next.base)
    }

    @Test
    fun `release threshold is exact`() {
        val dragging = PetState.of(PetState.Base.DRAG)
        val atThreshold = TransitionTable.reduce(dragging, PhysicalFact.Released(0, 700f))!!
        assertEquals("恰好 700 算被甩出去", PetState.Base.THROWN, atThreshold.base)
        val justBelow = TransitionTable.reduce(dragging, PhysicalFact.Released(0, 699f))!!
        assertEquals(PetState.Base.IDLE, justBelow.base)
    }

    @Test
    fun `release is ignored when not dragging`() {
        assertNull(TransitionTable.reduce(start, PhysicalFact.Released(0, 500f)))
    }

    @Test
    fun `landing ends the throw`() {
        val flying = PetState.of(PetState.Base.THROWN)
        val next = TransitionTable.reduce(flying, PhysicalFact.Landed(0, impactSpeed = 300f))!!
        assertEquals(PetState.Base.IDLE, next.base)
    }

    @Test
    fun `landing is ignored when not thrown`() {
        assertNull(TransitionTable.reduce(start, PhysicalFact.Landed(0, 300f)))
    }

    @Test
    fun `light wall hit does not anger`() {
        assertNull("轻撞不该生气", TransitionTable.reduce(start, PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 50f)))
    }

    @Test
    fun `hard wall hit adds anger overlay`() {
        val next = TransitionTable.reduce(start, PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f))!!
        assertTrue(next.has(PetState.Overlay.ANGRY))
        assertEquals("撞墙不改变主状态", PetState.Base.IDLE, next.base)
    }

    @Test
    fun `anger is not stacked twice`() {
        val angry = PetState.of(PetState.Base.IDLE, PetState.Overlay.ANGRY)
        assertNull(TransitionTable.reduce(angry, PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f)))
    }

    @Test
    fun `touching an edge attaches`() {
        val next = TransitionTable.reduce(start, PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, 45f))!!
        assertTrue(next.has(PetState.Overlay.ATTACHED))
    }

    @Test
    fun `leaving an edge detaches`() {
        val attached = PetState.of(PetState.Base.MOVE, PetState.Overlay.ATTACHED)
        val next = TransitionTable.reduce(attached, PhysicalFact.LeftEdge(0, 10f))!!
        assertFalse(next.has(PetState.Overlay.ATTACHED))
    }

    @Test
    fun `attach and detach are ignored when already in that state`() {
        val attached = PetState.of(PetState.Base.IDLE, PetState.Overlay.ATTACHED)
        assertNull(TransitionTable.reduce(attached, PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, 99f)))
        assertNull(TransitionTable.reduce(start, PhysicalFact.LeftEdge(0, 0f)))
    }

    @Test
    fun `sleep tick only applies after the idle threshold`() {
        assertNull(
            "没到阈值不该睡",
            TransitionTable.reduce(start, PhysicalFact.SleepTick(0, idleMs = 10_000L)),
        )
        val next = TransitionTable.reduce(start, PhysicalFact.SleepTick(0, TransitionTable.SLEEP_AFTER_IDLE_MS))!!
        assertEquals(PetState.Base.ASLEEP, next.base)
    }

    @Test
    fun `sleep tick is ignored while moving`() {
        val moving = PetState.of(PetState.Base.MOVE)
        assertNull(TransitionTable.reduce(moving, PhysicalFact.SleepTick(0, 999_999L)))
    }

    @Test
    fun `tap wakes a sleeping pet`() {
        val asleep = PetState.of(PetState.Base.ASLEEP)
        val next = TransitionTable.reduce(asleep, PhysicalFact.Tapped(0))!!
        assertEquals(PetState.Base.IDLE, next.base)
        assertFalse("唤醒不等于点击反馈", next.has(PetState.Overlay.CLICK))
    }

    @Test
    fun `tap adds click overlay from idle`() {
        val next = TransitionTable.reduce(start, PhysicalFact.Tapped(0))!!
        assertTrue(next.has(PetState.Overlay.CLICK))
    }

    @Test
    fun `tap is ignored while dragging or thrown`() {
        assertNull(TransitionTable.reduce(PetState.of(PetState.Base.DRAG), PhysicalFact.Tapped(0)))
        assertNull(TransitionTable.reduce(PetState.of(PetState.Base.THROWN), PhysicalFact.Tapped(0)))
    }

    @Test
    fun `airborne does not change behaviour`() {
        assertNull(TransitionTable.reduce(start, PhysicalFact.WentAirborne(0)))
    }

    @Test
    fun `overlays can coexist`() {
        // 生气着吃东西、同时又贴边：三个叠加位必须能同时存在
        val angry = TransitionTable.reduce(start, PhysicalFact.HitWall(0, PhysicalFact.Side.LEFT, 300f))!!
        val attached = TransitionTable.reduce(angry, PhysicalFact.TouchedEdge(0, PhysicalFact.Side.LEFT, 50f))!!
        val eating = attached.with(PetState.Overlay.EAT)
        assertTrue(eating.has(PetState.Overlay.ANGRY))
        assertTrue(eating.has(PetState.Overlay.ATTACHED))
        assertTrue(eating.has(PetState.Overlay.EAT))
        assertEquals(PetState.Base.IDLE, eating.base)
    }
}