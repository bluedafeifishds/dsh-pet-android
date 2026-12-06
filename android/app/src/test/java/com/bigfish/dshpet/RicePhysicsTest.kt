package com.bigfish.dshpet

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 白饭的物理（需求 5）。
 *
 * 这里锁的是三件事：**掉得下来**（重力 + 落地收尾）、**停得住**（贴地判定）、
 * **跟着手机歪**（重力方向 = 屏幕坐标系下的倾斜方向）。数值与宠物同源，
 * 所以顺带保证碗和宠物落在同一条地板线上。
 */
class RicePhysicsTest {

    private val right = 600.0
    private val bottom = 400.0

    @Test
    fun `falls straight down when the phone is upright`() {
        // 1400 px/s²：0.6 秒后走过约 250px、速度约 840 px/s（还没到底）。
        var y = 0.0
        var vy = 0.0
        for (index in 0 until 12) {
            val step = RicePhysics.step(0.0, y, 0.0, vy, .05, right, bottom, 0.0, 1.0)
            y = step.y
            vy = step.vy
        }
        assertTrue("应该往下掉：y=$y", y > 200.0)
        assertTrue("应该往下加速：vy=$vy", vy > 700.0)
    }

    @Test
    fun `lands on the floor and stops bouncing`() {
        var y = 0.0
        var vy = 0.0
        var settled = false
        for (index in 0 until 400) {
            val step = RicePhysics.step(0.0, y, 0.0, vy, 1.0 / 60, right, bottom, 0.0, 1.0)
            y = step.y
            vy = step.vy
            if (RicePhysics.atRest(y, vy, 0.0, bottom)) { settled = true; break }
        }
        assertTrue("最终必须贴地静止", settled)
        assertEquals(bottom, y, .5)
        assertEquals(0.0, vy, .001)
    }

    @Test
    fun `a hard landing bounces first`() {
        // 从高处落到地板：第一下必须反弹（速度反向），这正是「真实物理」的观感来源。
        var y = 0.0
        var vy = 0.0
        var bouncedUp = false
        for (index in 0 until 400) {
            val step = RicePhysics.step(0.0, y, 0.0, vy, 1.0 / 60, right, bottom, 0.0, 1.0)
            y = step.y
            vy = step.vy
            if (step.bounced && vy < 0.0) { bouncedUp = true; break }
        }
        assertTrue(bouncedUp)
    }

    @Test
    fun `tilted phone drags the bowl downhill`() {
        // 手机右侧压低 → 屏幕坐标系重力 +x → 碗一路往右滑。
        var x = 100.0
        var y = bottom
        var vx = 0.0
        var vy = 0.0
        for (index in 0 until 600) {
            val step = RicePhysics.step(x, y, vx, vy, 1.0 / 60, right, bottom, 1.0, 1.0)
            x = step.x
            y = step.y
            vx = step.vx
            vy = step.vy
        }
        assertTrue("应该滑到右边去：x=$x", x > right - 150)
    }

    @Test
    fun `an upright phone never moves a resting bowl sideways`() {
        var x = 0.0
        var y = bottom
        var vx = 0.0
        var vy = 0.0
        for (index in 0 until 120) {
            val step = RicePhysics.step(x, y, vx, vy, 1.0 / 60, right, bottom, 0.0, 1.0)
            x = step.x
            y = step.y
            vx = step.vx
            vy = step.vy
        }
        assertEquals("直立时不该横着漂", 0.0, x, 1e-9)
        assertTrue(RicePhysics.atRest(y, vy, vx, bottom))
    }

    @Test
    fun `a shake cannot fling the bowl harder than gravity`() {
        // 长度超过 1 的倾斜向量会被归一化：晃手机只是改变方向，不会加大重力。
        val shaken = RicePhysics.step(0.0, 0.0, 0.0, 0.0, .05, right, bottom, 40.0, 40.0)
        val upright = RicePhysics.step(0.0, 0.0, 0.0, 0.0, .05, right, bottom, 0.0, 1.0)
        assertEquals(hypot(upright.vx, upright.vy), hypot(shaken.vx, shaken.vy), 1e-9)
        assertEquals(1.0, shaken.vx / shaken.vy, 1e-3)
    }

    @Test
    fun `release below the dead zone is not a throw`() {
        assertEquals(null, ThrowMath.released(120.0, 200.0))
        val thrown = ThrowMath.released(900.0, 0.0)
        assertTrue(thrown != null && thrown[0] > 0.0)
        // 软上限：无论多快都不会超过 4800。
        val insane = ThrowMath.released(90_000.0, 0.0)!!
        assertTrue(insane[0] < 4800.0)
        assertTrue(insane[0] > 4000.0)
    }

    @Test
    fun `a bowl empties as it is eaten and is gone at zero`() {
        val rice = Rice(1)
        rice.resize(right, bottom)
        rice.placeAt(10.0, 10.0)
        assertFalse(rice.settled)
        assertTrue(!rice.eaten)

        var guard = 0
        while (!rice.settled && guard++ < 1000) rice.step(1.0 / 60, 0.0, 1.0)
        assertTrue(rice.settled)

        rice.bite(.5)
        assertEquals(.5, rice.remaining, 1e-9)
        assertFalse(rice.eaten)
        rice.bite(0.0)
        assertTrue(rice.eaten)
    }

    @Test
    fun `the gravity slider scales the fall speed`() {
        // 需求 5 的滑动条：2× 重力应该明显比 1× 掉得快，且方向不变（不横向漂）。
        fun fall(gravity: Double): Double {
            var y = 0.0
            var vy = 0.0
            for (index in 0 until 10) {
                val step = RicePhysics.step(0.0, y, 0.0, vy, .05, right, bottom, 0.0, 1.0, gravity)
                y = step.y
                vy = step.vy
            }
            return y
        }
        val normal = fall(1.0)
        val heavy = fall(2.0)
        assertTrue("2× 要掉得更远：$heavy > $normal", heavy > normal * 1.8)
        // 范围外会被夹住，设置里怎么拖都不会出现零重力或瞬移。
        assertEquals(fall(RicePhysics.GRAVITY_MIN), fall(-5.0), 1e-9)
        assertEquals(fall(RicePhysics.GRAVITY_MAX), fall(900.0), 1e-9)
    }

    @Test
    fun `the bowl lands on the world floor line, the same one every pet walks on`() {
        // 世界坐标的地板线：碗落在屏幕底，宠物（含分身）也落在同一条线上，
        // 所以「米饭落不到底」「分身吃不到」这两个真机反馈都不会再出现。
        val rice = Rice(3)
        rice.resize(right, bottom)
        rice.placeAt(50.0, 0.0)
        var guard = 0
        while (!rice.settled && guard++ < 1000) rice.step(1.0 / 60, 0.0, 1.0)
        assertTrue("要一路掉到地板线上", rice.settled)
        assertEquals(bottom, rice.y, .5)
    }

    @Test
    fun `a dragged bowl ignores physics until it is dropped`() {
        val rice = Rice(2)
        rice.resize(right, bottom)
        rice.placeAt(0.0, 0.0)
        rice.dragging = true
        rice.dragTo(300.0, 50.0)
        rice.step(1.0 / 60, 0.0, 1.0)
        assertEquals(300.0, rice.x, 1e-9)
        assertEquals("按住时不该被重力拽走", 50.0, rice.y, 1e-9)

        rice.drop(null)
        assertTrue(!rice.dragging)
        assertTrue(abs(rice.vy) < 1e-9)
        var guard = 0
        while (!rice.settled && guard++ < 1000) rice.step(1.0 / 60, 0.0, 1.0)
        assertEquals(bottom, rice.y, .5)
    }

    // ---- 用户 2026-10-18 红牌：角落死锁（速度被磨成 0）--------------------------------

    /** 手机一直往左倾斜，把宠物按在左墙上 3 秒；返回它离墙的最远距离。 */
    private fun grindAwayFromTheWall(kick: Double): Double {
        var x = 0.0
        var y = bottom
        var vx = 0.0
        var vy = 0.0
        var furthest = 0.0
        repeat(180) {
            val step = RicePhysics.step(x, y, vx, vy, 1.0 / 60, right, bottom, -1.0, 1.0,
                minWallBounce = kick)
            x = step.x; y = step.y; vx = step.vx; vy = step.vy
            furthest = maxOf(furthest, x)
        }
        return furthest
    }

    @Test
    fun `without a wall kick the pet stays pinned in the corner`() {
        // 反证（= 改造前的行为）：贴上墙之后速度只会被 BOUNCE 反复磨掉，宠物只在原地
        // 亚像素级抖动（**实测 3 秒内 1.15px**），肉眼就是用户报的「在角落里卡死不动」。
        val pinned = grindAwayFromTheWall(0.0)
        assertTrue("不给最小逃离速度时它会一直贴着墙：最远离墙 ${"%.2f".format(pinned)}px",
            pinned < 2.0)
    }

    @Test
    fun `a wall kick keeps the pet moving along a wall it is pressed against`() {
        val moved = grindAwayFromTheWall(WALL_BOUNCE)
        assertTrue("贴墙时必须持续弹开：最远离墙 ${"%.1f".format(moved)}px", moved > 8.0)
    }

    @Test
    fun `the wall kick is off by default so the bowl keeps its old numbers`() {
        // 白饭不参与这条：默认 0 时贴墙行为与改造前逐位一致（纯 BOUNCE 衰减）。
        // 在半空测（y=0），避开地面的摩擦，只看墙那一下。
        val step = RicePhysics.step(0.0, 0.0, -10.0, 0.0, 1.0 / 60, right, bottom, 0.0, 1.0)
        assertEquals(10.0 * RicePhysics.BOUNCE, step.vx, 1e-9)
    }

    @Test
    fun `the floor never bounces the pet back up with the wall kick`() {
        // 地板必须排除在最小反弹之外，否则宠物永远静不下来（护头姿势也退不掉）。
        var y = 0.0
        var vy = 0.0
        var settled = false
        repeat(600) {
            val step = RicePhysics.step(0.0, y, 0.0, vy, 1.0 / 60, right, bottom, 0.0, 1.0,
                minWallBounce = WALL_BOUNCE)
            y = step.y; vy = step.vy
            if (RicePhysics.atRest(y, vy, 0.0, bottom)) settled = true
        }
        assertTrue("必须能落在地板上静止", settled)
        assertEquals(bottom, y, .5)
    }
}