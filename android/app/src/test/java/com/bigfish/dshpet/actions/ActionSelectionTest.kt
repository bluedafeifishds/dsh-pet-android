package com.bigfish.dshpet.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动作勾选纯逻辑（dsh251）。
 *
 * 三条用户看不见但决定体验的语义：
 * 1. 撞上限**不许静默丢**（旧实现 `take(24)` 直接把第 25 个吃掉）；
 * 2. 一键全选超限**整体拒绝**，不许"选到上限为止"（勾一半最坏：用户以为全选了）；
 * 3. 拒绝时**列表一个字都不许变**。
 */
class ActionSelectionTest {

    @Test
    fun toggleAddsAndRemoves() {
        assertEquals(
            listOf("a", "b"),
            (ActionSelection.toggle(listOf("a"), "b") as ActionSelection.Outcome.Applied).ids,
        )
        assertEquals(
            listOf("b"),
            (ActionSelection.toggle(listOf("a", "b"), "a") as ActionSelection.Outcome.Applied).ids,
        )
    }

    @Test
    fun toggleAtTheCapIsRejectedAndKeepsTheListUntouched() {
        val full = (1..ActionConfig.MAX_CLIPS).map { "c$it" }
        val r = ActionSelection.toggle(full, "extra")
        assertTrue("必须拒绝", r is ActionSelection.Outcome.Rejected)
        r as ActionSelection.Outcome.Rejected
        assertEquals(ActionSelection.Reason.AT_CAP, r.reason)
        assertEquals("一个都加不进去", 0, r.free)
        assertEquals("用户点的是 1 个", 1, r.missing)
        // 拒绝时调用方拿不到新列表 ⇒ 原列表不可能被改（这里同时钉住"没有偷偷替换"）
        assertEquals(ActionConfig.MAX_CLIPS, full.size)
    }

    @Test
    fun selectGroupOnlyAddsTheMissingOnesAndKeepsOrder() {
        val r = ActionSelection.selectGroup(listOf("x", "a"), listOf("a", "b", "c"))
        r as ActionSelection.Outcome.Applied
        assertEquals("只在尾部追加缺的，不重排已有的", listOf("x", "a", "b", "c"), r.ids)
    }

    @Test
    fun selectGroupThatWouldExceedTheCapIsRejectedAsAWhole() {
        // 上限 5：已选 4 个，这时全选一个 5 个的分类 ⇒ 缺 5 个、只剩 1 个位置
        val r = ActionSelection.selectGroup(
            selected = listOf("a", "b", "c", "d"),
            groupIds = listOf("g1", "g2", "g3", "g4", "g5"),
            cap = 5,
        )
        assertTrue("必须整体拒绝", r is ActionSelection.Outcome.Rejected)
        r as ActionSelection.Outcome.Rejected
        assertEquals(ActionSelection.Reason.GROUP_EXCEEDS_CAP, r.reason)
        assertEquals("这个分类还缺 5 个", 5, r.missing)
        assertEquals("只剩 1 个位置", 1, r.free)
    }

    @Test
    fun selectGroupThatExactlyFitsIsApplied() {
        val r = ActionSelection.selectGroup(
            selected = listOf("a"),
            groupIds = listOf("g1", "g2"),
            cap = 3,
        )
        r as ActionSelection.Outcome.Applied
        assertEquals(listOf("a", "g1", "g2"), r.ids)
    }

    @Test
    fun selectGroupWhenAlreadyAllSelectedChangesNothing() {
        val r = ActionSelection.selectGroup(listOf("g1", "g2"), listOf("g1", "g2"))
        r as ActionSelection.Outcome.Applied
        assertEquals(listOf("g1", "g2"), r.ids)
    }

    @Test
    fun clearGroupOnlyTouchesThatGroup() {
        assertEquals(
            listOf("x", "y"),
            ActionSelection.clearGroup(listOf("x", "g1", "y", "g2"), listOf("g1", "g2")),
        )
    }

    @Test
    fun isGroupAllSelectedIgnoresOtherGroups() {
        assertTrue(ActionSelection.isGroupAllSelected(listOf("g1", "x", "g2"), listOf("g1", "g2")))
        assertFalse(ActionSelection.isGroupAllSelected(listOf("g1", "x"), listOf("g1", "g2")))
    }

    @Test
    fun anEmptyGroupIsNotAllSelectedAndSelectingItChangesNothing() {
        // 空组返回 false：true 会让按钮显示「全不选」却点了没反应（更怪）。
        assertFalse(
            "空分组不许算全选",
            ActionSelection.isGroupAllSelected(listOf("x"), emptyList()),
        )
        val r = ActionSelection.selectGroup(listOf("x"), emptyList(), cap = 5)
        r as ActionSelection.Outcome.Applied
        assertEquals("空组全选 = 原样返回", listOf("x"), r.ids)
    }

    @Test
    fun theCapWasRaisedBecauseTwentyFourHadNoTechnicalReason() {
        assertEquals("dsh251：24 → 200（内置全量动作 106 条）", 200, ActionConfig.MAX_CLIPS)
    }
}
