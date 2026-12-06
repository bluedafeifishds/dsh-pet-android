package com.bigfish.dshpet.lifecycle

import com.bigfish.dshpet.lifecycle.SelfHealPolicy.Attempts
import com.bigfish.dshpet.lifecycle.SelfHealPolicy.Level
import com.bigfish.dshpet.lifecycle.WindowHealth.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自愈策略（P4 阶段 4）。
 *
 * 两条纪律必须钉死：
 * ① 健康时**什么都不做**——这是绝大多数唤醒的结局，做多了就是"每次唤醒闪一下"；
 * ② 失败要**升级**而不是原地重试到死，终点是发通知 + 放弃（国产 ROM 会强杀）。
 */
class SelfHealPolicyTest {

    private val fresh = Attempts()

    @Test
    fun `healthy does nothing`() {
        val d = SelfHealPolicy.decide(Verdict.OK, fresh)
        assertEquals(Level.NONE, d.level)
        assertFalse(d.actionable)
        assertFalse(d.giveUp)
    }

    @Test
    fun `each symptom maps to its own level`() {
        assertEquals(Level.L1_INVALIDATE, SelfHealPolicy.decide(Verdict.FROZEN, fresh).level)
        assertEquals(Level.L2_RESTORE, SelfHealPolicy.decide(Verdict.INVISIBLE, fresh).level)
        assertEquals(Level.L2_RESTORE, SelfHealPolicy.decide(Verdict.UNTOUCHABLE, fresh).level)
        assertEquals(Level.L3_INSETS, SelfHealPolicy.decide(Verdict.INSETS_MISSING, fresh).level)
        assertEquals(Level.L4_REMOUNT, SelfHealPolicy.decide(Verdict.DETACHED, fresh).level)
    }

    @Test
    fun `detached goes straight to remount`() {
        // 窗口都没了，L1/L2 一定无效，不该浪费两次尝试
        val d = SelfHealPolicy.decide(Verdict.DETACHED, fresh)
        assertEquals(Level.L4_REMOUNT, d.level)
        assertTrue(d.actionable)
    }

    @Test
    fun `frozen escalates after the attempt budget is spent`() {
        var attempts = fresh
        val l1 = SelfHealPolicy.decide(Verdict.FROZEN, attempts)
        assertEquals(Level.L1_INVALIDATE, l1.level)
        attempts = attempts.bump(Level.L1_INVALIDATE)

        val l1b = SelfHealPolicy.decide(Verdict.FROZEN, attempts)
        assertEquals(Level.L1_INVALIDATE, l1b.level)
        attempts = attempts.bump(Level.L1_INVALIDATE)

        val next = SelfHealPolicy.decide(Verdict.FROZEN, attempts)
        assertEquals("L1 试满 2 次后必须升级到 L2", Level.L2_RESTORE, next.level)
    }

    @Test
    fun `escalation chain ends at give up`() {
        var attempts = Attempts(l1 = 2, l2 = 2, l3 = 2, remounts = 1)
        val d = SelfHealPolicy.decide(Verdict.FROZEN, attempts)
        assertEquals("全部档位耗尽就必须放弃", Level.GIVE_UP, d.level)
        assertTrue(d.giveUp)
        assertFalse(d.actionable)
    }

    @Test
    fun `remount is limited to one per wake`() {
        val attempted = Attempts(remounts = 1)
        val d = SelfHealPolicy.decide(Verdict.DETACHED, attempted)
        assertEquals(Level.GIVE_UP, d.level)
    }

    @Test
    fun `insets missing escalates to remount`() {
        // L3 试满两次后，下一档就是 L4
        val attempts = Attempts(l3 = 2)
        val d = SelfHealPolicy.decide(Verdict.INSETS_MISSING, attempts)
        assertEquals(Level.L4_REMOUNT, d.level)
    }

    @Test
    fun `next level chain is monotonic`() {
        assertEquals(Level.L2_RESTORE, SelfHealPolicy.next(Level.L1_INVALIDATE))
        assertEquals(Level.L3_INSETS, SelfHealPolicy.next(Level.L2_RESTORE))
        assertEquals(Level.L4_REMOUNT, SelfHealPolicy.next(Level.L3_INSETS))
        assertEquals(Level.GIVE_UP, SelfHealPolicy.next(Level.L4_REMOUNT))
        assertEquals("GIVE_UP 是终点，不再上升", Level.GIVE_UP, SelfHealPolicy.next(Level.GIVE_UP))
    }

    @Test
    fun `attempts bump only touches its own counter`() {
        val a = Attempts().bump(Level.L2_RESTORE)
        assertEquals(1, a.l2)
        assertEquals(0, a.l1)
        assertEquals(0, a.l3)
        assertEquals(0, a.remounts)
    }

    @Test
    fun `dump key matches the level code`() {
        assertEquals("healL1", SelfHealPolicy.dumpKey(Level.L1_INVALIDATE))
        assertEquals("healL4", SelfHealPolicy.dumpKey(Level.L4_REMOUNT))
    }
}