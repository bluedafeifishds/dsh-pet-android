package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Bug-06：任何屏幕旋转下重力都要指向**屏幕下方**。
 *
 * 用例的物理前提：直立拿着手机（屏幕顶边朝上）时，加速度计读数 `a = -g`，
 * 于是不管当前是哪种旋转，算出来的重力都必须是 (0, +1)。
 */
class TiltTest {

    private val g = 9.81

    /** 「屏幕顶边朝上」时加速度计在各旋转下的读数（见 Tilt 的推导）。 */
    private fun uprightReading(rotation: Int): DoubleArray = when (Tilt.normalize(rotation)) {
        0 -> doubleArrayOf(0.0, g)
        90 -> doubleArrayOf(g, 0.0)
        180 -> doubleArrayOf(0.0, -g)
        270 -> doubleArrayOf(-g, 0.0)
        else -> doubleArrayOf(0.0, g)
    }

    @Test
    fun gravityPointsDownAtEveryRotation() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val (ax, ay) = uprightReading(rotation).let { it[0] to it[1] }
            val gravity = Tilt.fromDevice(ax, ay, rotation)
            assertEquals("rotation=$rotation 的横向重力应为 0", 0.0, gravity[0], 1e-9)
            assertEquals("rotation=$rotation 的重力应指向屏幕下方", g, gravity[1], 1e-9)
        }
    }

    /** 横屏（90°）时把手机「往下压」——重力必须落在屏幕 y 上，而不是屏幕 x 上。 */
    @Test
    fun landscapeTiltLandsOnTheScreenVertical() {
        // 真实读数：手机顶边朝左、屏幕竖直（正对用户），a ≈ (g, 0)。
        val flat = Tilt.fromDevice(g, 0.0, 90)
        assertEquals("重力只该在屏幕竖轴上", 0.0, flat[0], 1e-9)
        assertEquals(g, flat[1], 1e-9)
    }

    /** 屏幕转 180°（倒着拿）时，旧实现会把重力翻成「向上」——这一条钉住它。 */
    @Test
    fun upsideDownIsNotUpwards() {
        val gravity = Tilt.fromDevice(0.0, -g, 180)
        assertTrue("倒着拿时旧公式给出 (0,-g)（重力朝上）", gravity[1] > 0.0)
        assertEquals(g, gravity[1], 1e-9)
    }

    /** 四种旋转的横向都成对反号：右倾与左倾必须分得清。 */
    @Test
    fun rollingThePhoneMovesGravityAlongTheScreenHorizontal() {
        // 竖屏：把右侧压低 → 设备 x 轴读到 -g。
        val portrait = Tilt.fromDevice(-g, 0.0, 0)
        assertTrue("竖屏右倾 → 重力朝屏幕右", portrait[0] > 0.0)
        assertEquals("竖屏右倾时竖轴几乎不动", 0.0, portrait[1], 1e-9)
        // 180°：同一个「压低设备右侧」在屏幕上正好反向。
        val upside = Tilt.fromDevice(-g, 0.0, 180)
        assertTrue("倒置时同一个动作朝屏幕左", upside[0] < 0.0)
        // 90°/270°：手机被横过来拿，同一个动作落在屏幕竖轴上，两支互为反向。
        val ninety = Tilt.fromDevice(-g, 0.0, 90)
        val twoSeventy = Tilt.fromDevice(-g, 0.0, 270)
        assertEquals("横屏时这个动作不该落在屏幕横轴上", 0.0, ninety[0], 1e-9)
        assertEquals(-ninety[1], twoSeventy[1], 1e-9)
    }

    @Test
    fun normalizeSnapsAndWraps() {
        assertEquals(0, Tilt.normalize(0))
        assertEquals(90, Tilt.normalize(90))
        assertEquals(180, Tilt.normalize(180))
        assertEquals(270, Tilt.normalize(270))
        assertEquals(0, Tilt.normalize(360))
        assertEquals(270, Tilt.normalize(-90))
        assertEquals(90, Tilt.normalize(450))
        // 脏输入也要落到最近的一档，不能越界。
        assertEquals(0, Tilt.normalize(10))
        assertEquals(90, Tilt.normalize(80))
    }

    /**
     * `Display.getRotation()` 给的是 **0..3 四分之一圈**，不是度数。
     * 真机抓到的坑：把 Surface.ROTATION_90（=1）当成 1 度，横屏时旋转口径永远是 0。
     */
    @Test
    fun surfaceRotationConstantsAreQuarterTurns() {
        assertEquals(0, Tilt.normalize(0))
        assertEquals(90, Tilt.normalize(1))
        assertEquals(180, Tilt.normalize(2))
        assertEquals(270, Tilt.normalize(3))
        // 两种口径必须得到同一答案。
        for (quarter in 0..3) assertEquals(Tilt.normalize(quarter * 90), Tilt.normalize(quarter))
        // 横屏那一刻（rotation=1）重力也必须朝屏幕下。
        val landscape = Tilt.fromDevice(g, 0.0, 1)
        assertEquals("Surface.ROTATION_90 也要按 90° 算", g, landscape[1], 1e-9)
        assertEquals(0.0, landscape[0], 1e-9)
    }

    @Test
    fun theGateIgnoresShortRotationFlaps() {
        val gate = RotationGate(delayMs = 500)
        assertEquals(0, gate.settle(0, 0))
        // 手上抖一下：立刻又转回来了，500ms 内不许生效。
        assertEquals(0, gate.settle(90, 100))
        assertEquals(0, gate.settle(0, 200))
        assertEquals(0, gate.settle(90, 300))
        assertEquals("才稳定 400ms", 0, gate.settle(90, 700))
        assertEquals("才稳定 499ms", 0, gate.settle(90, 799))
        assertEquals("稳定满 500ms 才换方向", 90, gate.settle(90, 800))
        assertEquals(90, gate.current())
    }

    @Test
    fun theGateSwitchesAfterARealRotation() {
        val gate = RotationGate(delayMs = 500)
        gate.settle(0, 1_000)
        assertEquals(0, gate.settle(180, 2_000))
        assertEquals(180, gate.settle(180, 2_500))
    }

    /** 低通之后的量级不该被旋转映射放大（单位仍是 ≈9.81）。 */
    @Test
    fun theRemapPreservesMagnitude() {
        val source = doubleArrayOf(3.0, -8.0)
        for (rotation in listOf(0, 90, 180, 270)) {
            val mapped = Tilt.fromDevice(source[0], source[1], rotation)
            assertEquals(hypot(source[0], source[1]), hypot(mapped[0], mapped[1]), 1e-9)
            assertTrue(abs(mapped[0]) <= 8.0001)
        }
    }
}
