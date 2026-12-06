package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「限制顶部活动区域」的契约（用户 2026-10-25 三号问题）。
 *
 * 语义：开着时宠物不许飞进状态栏/挖孔区，顶部边界**动态测量**后由服务喂给引擎；
 * 关掉时 `topLimit = 0`，行为与改造前逐字节等价。这里钉死夹取方向与开关默认值。
 */
class TopAreaLimitTest {

    private val clips = listOf(
        ClipSpec("idle", "idle", 24.0, 24),
        ClipSpec("drag", "drag", 24.0, 24),
        ClipSpec("walk", "move", 24.0, 24, stride = 120.0),
    )

    private fun engine() = PetEngine(clips, random = kotlin.random.Random(7)).apply {
        resize(300.0, 600.0)
        restorePosition(.5, .5)
    }

    @Test
    fun `switch defaults to on so the pet never enters the status bar`() {
        assertTrue(PetOptions().limitTopArea)
    }

    @Test
    fun `normalizing does not flip the switch`() {
        assertFalse(PetOptions(limitTopArea = false).normalized().limitTopArea)
    }

    @Test
    fun `placing above the limit is clamped down`() {
        val e = engine()
        e.setTopLimit(90.0)
        e.placeAt(120.0, 0.0)
        assertEquals(90.0, e.y, 1e-9)
    }

    @Test
    fun `dragging above the limit is clamped down`() {
        val e = engine()
        e.setTopLimit(90.0)
        e.beginDrag()
        e.dragTo(120.0, -40.0)
        assertEquals(90.0, e.y, 1e-9)
    }

    @Test
    fun `turning the limit off lets the pet reach the very top`() {
        val e = engine()
        e.setTopLimit(0.0)
        e.placeAt(120.0, 0.0)
        assertEquals(0.0, e.y, 1e-9)
    }

    @Test
    fun `lowering the limit again pulls an already high pet back down`() {
        val e = engine()
        e.placeAt(120.0, 0.0)
        e.setTopLimit(90.0)
        assertEquals(90.0, e.y, 1e-9)
    }
}