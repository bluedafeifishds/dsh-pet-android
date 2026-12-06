package com.bigfish.dshpet.physics

import com.bigfish.dshpet.physics.EdgeAttachController.AxisLock
import com.bigfish.dshpet.physics.EdgeAttachController.Edge
import com.bigfish.dshpet.physics.EdgeAttachController.Guard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 吸附域（P4 阶段 E）。
 *
 * 核心是一条双重控制逻辑（用户 2026-10-31 补充）：
 * - 【头部完整度保护】**关** → 滑块说多少就出界多少，无视 head_box；
 * - 【头部完整度保护】**开** → 出界 = `min(滑块像素, 头部安全底线)`。
 *
 * 8px 不是写死的默认值，而是 shenshen 的 `headGuardPx`
 * （头左右两侧多出身体的较小者）。换素材这个值会变。
 */
class EdgeAttachControllerTest {

    /** shenshen 的真实几何（源像素，来自 4.4 素材包 manifest.json）。 */
    private val geometry = EdgeAttachController.Geometry(
        bodyBox = listOf(212, 60, 428, 330),
        headBox = listOf(185, 60, 436, 195),
    )

    @Test
    fun `geometry reads the real boxes`() {
        assertEquals("身宽 216", 216, geometry.bodyWidth)
        assertEquals("头宽 251", 251, geometry.headWidth)
        assertEquals("头比身体左出 27px", 27, geometry.headBulge(Edge.LEFT))
        assertEquals("头比身体右出 8px", 8, geometry.headBulge(Edge.RIGHT))
    }

    @Test
    fun `head guard is the smaller of the two bulges`() {
        // 左右都窄的一侧决定上限：27 与 8 取 8
        assertEquals("头部安全底线 = 8px", 8, EdgeAttachController.headGuardPx(geometry))
    }

    @Test
    fun `head guard is zero when the head is narrower than the body`() {
        // 头比身体窄的素材：任何出界都会切头
        val wide = EdgeAttachController.Geometry(
            bodyBox = listOf(200, 60, 440, 330),
            headBox = listOf(230, 60, 410, 195),
        )
        assertEquals("头比身体窄时不允许出界", 0, EdgeAttachController.headGuardPx(wide))
    }

    @Test
    fun `guard off uses the slider literally`() {
        val out = EdgeAttachController.overhang(
            geometry = geometry,
            bodyWidthEngine = 216f,
            ratio = 0.20f,
            guard = Guard.SLIDER_ONLY,
        )
        assertEquals("20% × 216 = 43.2px", 43.2f, out, 0.01f)
    }

    @Test
    fun `guard on maps the slider into the guard range`() {
        // 关键修正（真机 bug）：不能写成 min(滑块像素, 天花板)。
        // 滑块 10% 就已经是 21.6px > 8，那样永远被夹死，拉滑块毫无反应。
        // 也不能用 (ratio-10%)/30% 映射，那会让 10% 算出 0px（用户「离大谱」）。
        // 现公式：视觉天花板(8×6.25=50) × ratio/40% → 10%→12.5、20%→25、40%→50。
        val atMin = EdgeAttachController.overhang(geometry, 216f, 0.10f, Guard.HEAD_GUARD)
        val atMid = EdgeAttachController.overhang(geometry, 216f, 0.20f, Guard.HEAD_GUARD)
        val atMax = EdgeAttachController.overhang(geometry, 216f, 0.40f, Guard.HEAD_GUARD)
        assertEquals("10% → 12.5px（不是 0）", 12.5f, atMin, 0.05f)
        assertEquals("20% → 25px", 25f, atMid, 0.05f)
        assertEquals("40% → 50px 满档", 50f, atMax, 0.05f)
        assertTrue("两端必须明显不同", atMax - atMin >= 37f)
    }

    @Test
    fun `ceiling is scaled up from the geometric guard`() {
        // 几何安全值 8px，视觉天花板 8 × 6.25 = 50px
        assertEquals(8, EdgeAttachController.headGuardPx(geometry))
        assertEquals(50, EdgeAttachController.headGuardCeilingPx(geometry))
    }

    /**
     * 用户明确要求的那条断言（2026-10-31）：
     * 「关闭保护时，滑块 10% 的物理出界量 < 40% 的物理出界量」。
     *
     * 这条防的是真机 Bug 1 那一类：公式写对了但被下层 clamp 夹住，
     * 于是滑块越大反而越往里缩。这里钉死**单调递增**。
     */
    @Test
    fun `guard off overhang increases monotonically with the slider`() {
        var prev = -1f
        for (ratio in listOf(0.10f, 0.20f, 0.30f, 0.40f)) {
            val out = EdgeAttachController.overhang(geometry, 216f, ratio, Guard.SLIDER_ONLY)
            assertTrue("$ratio 档出界量必须大于上一档（prev=$prev out=$out）", out > prev)
            prev = out
        }
        val ten = EdgeAttachController.overhang(geometry, 216f, 0.10f, Guard.SLIDER_ONLY)
        val forty = EdgeAttachController.overhang(geometry, 216f, 0.40f, Guard.SLIDER_ONLY)
        assertTrue("10% 必须严格小于 40%", ten < forty)
        assertEquals("40% 要能深陷 86.4px", 86.4f, forty, 0.01f)
    }

    @Test
    fun `guard on also increases monotonically`() {
        var prev = -1f
        for (ratio in listOf(0.10f, 0.20f, 0.30f, 0.40f)) {
            val out = EdgeAttachController.overhang(geometry, 216f, ratio, Guard.HEAD_GUARD)
            assertTrue("$ratio 档出界量必须大于上一档", out > prev)
            prev = out
        }
    }

    @Test
    fun `guard on stays at the limit even at max slider`() {
        val out = EdgeAttachController.overhang(geometry, 216f, 0.40f, Guard.HEAD_GUARD)
        assertEquals("滑块拉到 40% 就是天花板 50px", 50f, out, 0.01f)
        val off = EdgeAttachController.overhang(geometry, 216f, 0.40f, Guard.SLIDER_ONLY)
        assertEquals("保护关时 40% 就是 86.4px", 86.4f, off, 0.01f)
    }

    @Test
    fun `guard never exceeds the head limit`() {
        // 任何档位都不许超过视觉天花板 50px
        for (ratio in listOf(0.10f, 0.15f, 0.20f, 0.30f, 0.40f)) {
            val out = EdgeAttachController.overhang(geometry, 216f, ratio, Guard.HEAD_GUARD)
            assertTrue("$ratio 档超过天花板: $out", out <= 50f + 0.01f)
        }
    }

    @Test
    fun `overhang scales with body size`() {
        // 分身是 0.75 倍：216 → 162，天花板 20 也缩到 15
        val half = EdgeAttachController.overhang(geometry, 162f, 0.40f, Guard.HEAD_GUARD)
        assertEquals("满档时天花板按比例缩到 37.5px", 37.5f, half, 0.05f)
    }

    @Test
    fun `anchor puts the body just outside the edge by the overhang`() {
        val out = EdgeAttachController.overhang(geometry, 216f, 0.40f, Guard.HEAD_GUARD)
        val maxBodyX = 651.857f
        val left = EdgeAttachController.anchorX(Edge.LEFT, maxBodyX, out)
        val right = EdgeAttachController.anchorX(Edge.RIGHT, maxBodyX, out)
        assertEquals("左墙：身体左边缘 -50（负值=陷进屏幕外）", -50f, left, 0.01f)
        assertEquals("右墙：身体右边缘 +50", maxBodyX + 50f, right, 0.01f)
        assertEquals("左右对称", -left, right - maxBodyX, 0.01f)
    }

    @Test
    fun `axis lock follows the edge`() {
        assertEquals(AxisLock.X, EdgeAttachController.axisLockOf(Edge.LEFT))
        assertEquals(AxisLock.X, EdgeAttachController.axisLockOf(Edge.RIGHT))
        assertEquals("顶边锁的是 Y（只能沿顶边左右移动）", AxisLock.Y, EdgeAttachController.axisLockOf(Edge.TOP))
        assertEquals(AxisLock.NONE, EdgeAttachController.axisLockOf(Edge.NONE))
    }

    @Test
    fun `locked axis detects drift`() {
        assertTrue(
            EdgeAttachController.isLockedAxisIntact(AxisLock.X, x = 100f, y = 500f, anchorX = 100f, anchorY = 300f),
        )
        assertFalse(
            "X 被锁时 x 漂移必须被发现",
            EdgeAttachController.isLockedAxisIntact(AxisLock.X, x = 100.5f, y = 300f, anchorX = 100f, anchorY = 300f),
        )
        assertTrue(
            "NONE 永远通过",
            EdgeAttachController.isLockedAxisIntact(AxisLock.NONE, 0f, 0f, 999f, 999f),
        )
    }

    @Test
    fun `reanchor keeps the ratio across screen sizes`() {
        val (x1, y1) = EdgeAttachController.reanchor(
            edge = Edge.LEFT,
            ratioAlongEdge = 0.5f,
            screenWidth = 1080f,
            screenHeight = 2412f,
            bodyWidth = 216f,
            bodyHeight = 270f,
            overhang = 8f,
        )
        val (x2, y2) = EdgeAttachController.reanchor(
            edge = Edge.LEFT,
            ratioAlongEdge = 0.5f,
            screenWidth = 1440f,
            screenHeight = 1080f,
            bodyWidth = 216f,
            bodyHeight = 270f,
            overhang = 8f,
        )
        assertEquals("左墙锚点与屏幕宽无关（只由 overhang 决定）", x1, x2, 0.01f)
        assertTrue("纵向落点随新高度重算", y2 < y1)
        assertEquals("仍是可用行程的一半", (1080f - 270f) / 2f, y2, 0.5f)
    }

    @Test
    fun `reanchor on top edge maps the horizontal ratio`() {
        val (x, y) = EdgeAttachController.reanchor(
            edge = Edge.TOP,
            ratioAlongEdge = 0.25f,
            screenWidth = 1080f,
            screenHeight = 2412f,
            bodyWidth = 216f,
            bodyHeight = 270f,
            overhang = 0f,
        )
        assertEquals("顶边锁 Y", 0f, y, 0.01f)
        assertEquals("横向按比例", (1080f - 216f) * 0.25f, x, 0.5f)
    }

    @Test
    fun `bad geometry does not produce NaN`() {
        val bad = EdgeAttachController.Geometry(listOf(0, 0, 0, 0), listOf(0, 0, 0, 0))
        val out = EdgeAttachController.overhang(bad, 216f, 0.20f, Guard.HEAD_GUARD)
        assertEquals("零宽身体要返回 0 而不是 NaN", 0f, out, 0.001f)
    }

    @Test
    fun `ratio is clamped to the slider range`() {
        val tooBig = EdgeAttachController.overhang(geometry, 216f, 9f, Guard.SLIDER_ONLY)
        assertEquals("超范围的比例被夹到 40%", 86.4f, tooBig, 0.01f)
        val tooSmall = EdgeAttachController.overhang(geometry, 216f, 0f, Guard.SLIDER_ONLY)
        assertEquals("0% 就是不出界（229 起滑块从 0 开始）", 0f, tooSmall, 0.01f)
    }
}