package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 落脚面几何（批1）：照 PC `sprite_collision` 的 static member 语义移植——
 * 「脚底以下、水平重叠的最高那个面」就是这一帧的地板线，没有就退回世界地面。
 */
class SupportTest {

    private val floor = 1861.0

    private fun surface(top: Double, left: Double = 0.0, right: Double = 800.0) =
        Support("test", left, right, top)

    @Test
    fun withNoSupportsTheWorldFloorWins() {
        // 空列表 = 改造前行为：只有世界底边（现有单测与真机数值都不该变）。
        assertEquals(floor, Supports.effectiveFloor(1800.0, 100.0, 316.0, emptyList(), floor), 1e-9)
    }

    @Test
    fun aSupportUnderTheFeetBecomesTheFloor() {
        // 脚底 300、面在 500：往下掉时会被面接住（不是掉到 1861 的世界地面）。
        assertEquals(500.0,
            Supports.effectiveFloor(300.0, 100.0, 316.0, listOf(surface(500.0)), floor), 1e-9)
    }

    @Test
    fun standingOnASupportKeepsStandingOnIt() {
        // 已经站在面上（脚底 == top）：继续踩着，不会被底边吸走。
        assertEquals(500.0,
            Supports.effectiveFloor(500.0, 100.0, 316.0, listOf(surface(500.0)), floor), 1e-9)
        // 浮点残差 1px 以内也算站着。
        assertEquals(500.0,
            Supports.effectiveFloor(500.9, 100.0, 316.0, listOf(surface(500.0)), floor), 1e-9)
    }

    @Test
    fun aPetBelowTheSupportIsNotLiftedUp() {
        // 关键防误吸：宠物已经在面**下方**（脚底 900 > 面 500）时不能把它吸上去，
        // 否则从下面路过就被瞬移——只有「面不低于脚底」的面才算数。
        assertEquals(floor,
            Supports.effectiveFloor(900.0, 100.0, 316.0, listOf(surface(500.0)), floor), 1e-9)
    }

    @Test
    fun walkingOffTheEdgeDropsThePet() {
        // 水平不再重叠 → 面不参与 → 自然掉向世界地面（不需要单独的「掉出边缘」逻辑）。
        assertEquals(floor,
            Supports.effectiveFloor(500.0, 900.0, 1116.0, listOf(surface(500.0)), floor), 1e-9)
    }

    @Test
    fun theHighestReachableSurfaceWins() {
        // 两个面都在脚下：接住它的是**先遇到的那个**（y 更小 = 更高）。
        val platforms = listOf(surface(500.0), surface(1200.0))
        assertEquals(500.0,
            Supports.effectiveFloor(300.0, 100.0, 316.0, platforms, floor), 1e-9)
        // 站在 500 上（脚底 500）：1200 仍在脚下，但最高可达的还是 500。
        assertEquals(500.0,
            Supports.effectiveFloor(500.0, 100.0, 316.0, platforms, floor), 1e-9)
        // 已经在 500 之下（脚底 800）：只剩下 1200 那个面，落在它上面。
        assertEquals(1200.0,
            Supports.effectiveFloor(800.0, 100.0, 316.0, platforms, floor), 1e-9)
    }

    @Test
    fun nonsenseInputFallsBackToTheWorldFloor() {
        assertEquals(floor, Supports.effectiveFloor(Double.NaN, 0.0, 1.0,
            listOf(surface(500.0)), floor), 1e-9)
        assertEquals(floor, Supports.effectiveFloor(500.0, 900.0, 1116.0,
            listOf(surface(Double.NaN)), floor), 1e-9)
    }
}