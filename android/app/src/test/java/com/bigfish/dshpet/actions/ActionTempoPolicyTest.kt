package com.bigfish.dshpet.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 216：四类权重的归一化/空类/零权重必须可预测（纯函数）。 */
class ActionTempoPolicyTest {

    private val all = ActionTempoKind.entries.toSet()

    @Test
    fun defaultsMatchDesktopParity() {
        val w = ActionWeights()
        assertEquals(30, w.idle)
        assertEquals(20, w.move)
        assertEquals(10, w.turn)
        assertEquals(40, w.action)
        // 累计：0.30 待机 / 0.50 漫游 / 0.60 转向 / 1.00 动作
        assertEquals(ActionTempoKind.IDLE, ActionTempoPolicy.pick(w, all, 0.0))
        assertEquals(ActionTempoKind.IDLE, ActionTempoPolicy.pick(w, all, 0.299))
        assertEquals(ActionTempoKind.MOVE, ActionTempoPolicy.pick(w, all, 0.30))
        assertEquals(ActionTempoKind.TURN, ActionTempoPolicy.pick(w, all, 0.50))
        assertEquals(ActionTempoKind.ACTION, ActionTempoPolicy.pick(w, all, 0.60))
        assertEquals(ActionTempoKind.ACTION, ActionTempoPolicy.pick(w, all, 0.999))
    }

    @Test
    fun emptyCategoryIsRemovedInsteadOfRetried() {
        // turn 不可用：30/20/0/40 总 90 ⇒ 待机 0.333、漫游 0.222、动作 0.444
        val w = ActionWeights(idle = 30, move = 20, turn = 0, action = 40)
        val available = setOf(
            ActionTempoKind.IDLE, ActionTempoKind.MOVE, ActionTempoKind.ACTION,
        )
        assertEquals(ActionTempoKind.IDLE, ActionTempoPolicy.pick(w, available, 0.0))
        assertEquals(ActionTempoKind.MOVE, ActionTempoPolicy.pick(w, available, 0.34))
        assertEquals(ActionTempoKind.ACTION, ActionTempoPolicy.pick(w, available, 0.56))
        assertEquals(ActionTempoKind.ACTION, ActionTempoPolicy.pick(w, available, 0.999))
    }

    @Test
    fun zeroWeightNeverGetsPicked() {
        val w = ActionWeights(idle = 0, move = 100, turn = 0, action = 0)
        repeat(100) {
            assertEquals(ActionTempoKind.MOVE, ActionTempoPolicy.pick(w, all, it / 100.0))
        }
    }

    @Test
    fun allZeroFallsBackToIdleInsteadOfFreezing() {
        val w = ActionWeights(0, 0, 0, 0)
        assertEquals(ActionTempoKind.IDLE, ActionTempoPolicy.pick(w, all, 0.5))
        assertNull(ActionTempoPolicy.pick(w, setOf(ActionTempoKind.MOVE), 0.5))
        assertNull(ActionTempoPolicy.pick(w, emptySet(), 0.5))
    }

    @Test
    fun weightsAreClampedToZeroHundred() {
        val w = ActionWeights(-5, 120, 0, 999).sanitized()
        assertEquals(0, w.idle)
        assertEquals(100, w.move)
        assertEquals(0, w.turn)
        assertEquals(100, w.action)
    }

    @Test
    fun rawWeightsStayIndependent() {
        // A 方案：调一项不改其他三项；归一化只发生在 pick 内部。
        val start = ActionWeights(60, 20, 10, 40)
        val changed = start.copy(idle = 0)
        assertEquals(0, changed.idle)
        assertEquals(20, changed.move)
        assertEquals(10, changed.turn)
        assertEquals(40, changed.action)
        assertEquals(60, start.idle)
    }
}
