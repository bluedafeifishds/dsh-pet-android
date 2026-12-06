package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameBudgetTest {
    @Test
    fun bytesAreCountedAndNothingIsDroppedWhileUnderBudget() {
        val budget = FrameBudget(100)
        budget.record("a", 30)
        budget.record("b", 30)
        budget.record("c", 30)
        assertEquals(90, budget.bytes)
        assertEquals(3, budget.size)
        assertEquals(emptyList<String>(), budget.overflow(0, emptySet()))
    }

    @Test
    fun theLeastRecentlyUsedEntryGoesFirst() {
        val budget = FrameBudget(100)
        budget.record("a", 30)
        budget.record("b", 30)
        budget.record("c", 30)
        budget.markUsed("a")
        assertEquals(listOf("b"), budget.overflow(20, emptySet()))
    }

    @Test
    fun theFramesAPetIsShowingAreNeverDropped() {
        val budget = FrameBudget(100)
        budget.record("a", 30)
        budget.record("b", 30)
        budget.record("c", 30)
        // "a" is the oldest, but the current frame of a pet must survive.
        assertEquals(listOf("b"), budget.overflow(30, setOf("a")))
    }

    @Test
    fun anEntryLargerThanTheBudgetIsStillKeptWhenItIsTheLastResort() {
        val budget = FrameBudget(100)
        budget.record("huge", 500)
        assertEquals(listOf("huge"), budget.overflow(0, emptySet()))
        // The just-decoded frame is protected, so the budget stays soft instead
        // of re-decoding the same frame forever.
        assertTrue(budget.overflow(0, setOf("huge")).isEmpty())
    }

    @Test
    fun replacingAKeyUpdatesItsWeight() {
        val budget = FrameBudget(100)
        budget.record("a", 90)
        budget.record("a", 10)
        assertEquals(10, budget.bytes)
        assertEquals(1, budget.size)
        budget.remove("a")
        assertEquals(0, budget.bytes)
    }

    @Test
    fun `keyframes are evicted only after plain frames`() {
        val budget = FrameBudget(100)
        budget.record("k0", 30) // 最老，但是关键帧
        budget.record("p1", 30)
        budget.record("p2", 30)
        budget.markUsed("p1") // 访问序变成 k0 < p2 < p1
        // 需要再挤 20 字节：最老的是关键帧 k0，但淘汰先动普通帧（p2），保住 k0
        assertEquals(listOf("p2"), budget.overflow(20, emptySet(), setOf("k0")))
    }

    @Test
    fun `keyframes are still evicted when plain frames are not enough`() {
        val budget = FrameBudget(100)
        budget.record("k0", 30)
        budget.record("k1", 30)
        budget.record("p2", 30)
        // 需要再挤 50：普通帧只有 p2（→110）不够，第二轮才动关键帧
        assertEquals(listOf("p2", "k0"), budget.overflow(50, emptySet(), setOf("k0", "k1")))
    }
}
