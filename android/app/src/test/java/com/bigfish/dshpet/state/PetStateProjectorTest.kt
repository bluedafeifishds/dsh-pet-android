package com.bigfish.dshpet.state

import com.bigfish.dshpet.PetMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 并行投影器（P4 阶段 D 唯一被接线的部分）。
 *
 * 它必须**只是翻译**：把现有的 `PetMode` / `isAngry` / `isFeeding` / `isMenuOpen` /
 * `isIslanded` / `edgePinned` 翻成一个 `PetState`，不参与任何决策。
 * 所以这些用例的价值是"翻译表正确"，而不是"行为正确"。
 */
class PetStateProjectorTest {

    @Test
    fun `idle mode projects to idle`() {
        val s = PetStateProjector.project(PetMode.IDLE)
        assertEquals(PetState.Base.IDLE, s.base)
        assertTrue(s.overlays.isEmpty())
    }

    @Test
    fun `move and turn both project to move`() {
        assertEquals(PetState.Base.MOVE, PetStateProjector.project(PetMode.MOVE).base)
        assertEquals(PetState.Base.MOVE, PetStateProjector.project(PetMode.TURN).base)
    }

    @Test
    fun `click mode projects to idle plus click overlay`() {
        val s = PetStateProjector.project(PetMode.CLICK)
        assertEquals("点击不该变成常驻主状态", PetState.Base.IDLE, s.base)
        assertTrue(s.has(PetState.Overlay.CLICK))
    }

    @Test
    fun `drag and thrown are main states`() {
        assertEquals(PetState.Base.DRAG, PetStateProjector.project(PetMode.DRAG).base)
        assertEquals(PetState.Base.THROWN, PetStateProjector.project(PetMode.THROWN).base)
    }

    @Test
    fun `drag beats everything else`() {
        // 拖动中即使同时在吃、在生气、贴着边，主状态也必须是 DRAG
        val s = PetStateProjector.project(
            PetMode.DRAG,
            isAngry = true,
            isFeeding = true,
            isMenuOpen = true,
            isIslanded = true,
            isAttached = true,
        )
        assertEquals(PetState.Base.DRAG, s.base)
        assertTrue("叠加位仍然保留，但它们不改变主状态", s.has(PetState.Overlay.ANGRY))
        assertTrue(s.has(PetState.Overlay.EAT))
    }

    @Test
    fun `sleeping only wins over idle and move`() {
        assertEquals(PetState.Base.ASLEEP, PetStateProjector.project(PetMode.IDLE, isSleeping = true).base)
        assertEquals(PetState.Base.ASLEEP, PetStateProjector.project(PetMode.MOVE, isSleeping = true).base)
        assertEquals(
            "拖动优先于睡眠",
            PetState.Base.DRAG,
            PetStateProjector.project(PetMode.DRAG, isSleeping = true).base,
        )
    }

    @Test
    fun `overlays reflect each flag independently`() {
        val all = PetStateProjector.project(
            PetMode.IDLE,
            isAngry = true,
            isFeeding = true,
            isMenuOpen = true,
            isIslanded = true,
            isAttached = true,
        )
        assertTrue(all.has(PetState.Overlay.ANGRY))
        assertTrue(all.has(PetState.Overlay.EAT))
        assertTrue(all.has(PetState.Overlay.MENU))
        assertTrue(all.has(PetState.Overlay.ISLAND))
        assertTrue(all.has(PetState.Overlay.ATTACHED))
    }

    @Test
    fun `projection is a pure function`() {
        val a = PetStateProjector.project(PetMode.MOVE, isAngry = true, isAttached = true)
        val b = PetStateProjector.project(PetMode.MOVE, isAngry = true, isAttached = true)
        assertEquals("同输入必须同输出", a, b)
        assertEquals("move+angry+attached", a.toString())
    }

    @Test
    fun `dump string is stable and lowercase`() {
        assertEquals("drag", PetStateProjector.project(PetMode.DRAG).toString())
        assertEquals(
            "idle+angry",
            PetStateProjector.project(PetMode.IDLE, isAngry = true).toString(),
        )
    }

    @Test
    fun `consistency check catches impossible combinations`() {
        assertTrue(PetStateProjector.isConsistent(PetStateProjector.project(PetMode.IDLE)))
        assertTrue(
            PetStateProjector.isConsistent(
                PetStateProjector.project(PetMode.DRAG, isAngry = true, isFeeding = true),
            ),
        )
        assertFalse(
            "DRAG + CLICK 不可能（拖动中的点击不算点击）",
            PetStateProjector.isConsistent(
                PetState.of(PetState.Base.DRAG, PetState.Overlay.CLICK),
            ),
        )
        assertFalse(
            "THROWN + MENU 不可能（飞行中开不了菜单）",
            PetStateProjector.isConsistent(
                PetState.of(PetState.Base.THROWN, PetState.Overlay.MENU),
            ),
        )
        assertFalse(
            "ASLEEP + CLICK 不可能",
            PetStateProjector.isConsistent(
                PetState.of(PetState.Base.ASLEEP, PetState.Overlay.CLICK),
            ),
        )
    }

    @Test
    fun `all projector outputs are consistent`() {
        val modes = PetMode.entries
        for (mode in modes) {
            for (angry in listOf(false, true)) {
                for (attached in listOf(false, true)) {
                    val s = PetStateProjector.project(mode, isAngry = angry, isAttached = attached)
                    assertTrue("投影结果必须自洽: mode=$mode angry=$angry attached=$attached -> $s",
                        PetStateProjector.isConsistent(s))
                }
            }
        }
    }
}