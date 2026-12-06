package com.bigfish.dshpet

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 体型滑块"实时预览"时的**几何稳定性**（dsh250，lead 点名的三种情形）。
 *
 * 担心的不是"能不能变"，而是"变的时候会不会跳"：
 * `motherScale` 变 ⇒ 窗口宽高变 ⇒ 如果位置算法按屏幕像素锚定，宠物会被夹回去、上下乱跳。
 *
 * 这里用**真实的引擎/几何代码**（`PetEngine.resize` + `WindowGeometry.anchored`）跑一遍
 * 服务侧 `reloadOptions()` 的算术（`resizeEngine` 的公式），覆盖三种位置：
 * 屏幕中间 / 贴下边缘 / 贴左右墙。**这是 JVM 模型验证，不是真机**（真机观感仍需装机复验）。
 */
class SizePreviewStabilityTest {

    private val clips = listOf(ClipSpec("idle", "idle", 24.0, 24))
    private val body = SourceBox(0.0, 0.0, 180.0, 240.0)
    private val safeW = 1080.0
    private val safeH = 2412.0

    /** `PetOverlayService.resizeEngine` 的等价算术（世界单位 = 安全区/尺子 - 身体尺寸）。 */
    private fun resizeAt(e: PetEngine, scale: Double) {
        e.resize(safeW / scale - body.width, safeH / scale - body.height, body)
    }

    private fun engine(nx: Double, ny: Double): PetEngine {
        val e = PetEngine(clips, Random(1))
        resizeAt(e, 1.0)
        e.restorePosition(nx, ny)
        return e
    }

    /** 身体中心的屏幕坐标（角度 0，安全区左上为原点）。 */
    private fun bodyCentre(e: PetEngine, scale: Double): Pair<Double, Double> =
        (e.x + body.width / 2) * scale to (e.y + body.height / 2) * scale

    /** 每一步（2% 尺子）屏幕位移的最大值。 */
    private fun maxStepDelta(start: Double, end: Double, step: Double,
                             move: (Double) -> Pair<Double, Double>): Double {
        var prev = move(start)
        var maxDelta = 0.0
        var s = start + step
        while (s <= end + 1e-9) {
            val now = move(s)
            maxDelta = maxOf(maxDelta, abs(now.first - prev.first), abs(now.second - prev.second))
            prev = now
            s += step
        }
        return maxDelta
    }

    @Test
    fun inTheMiddleTheBodyStaysCentredWhileGrowing() {
        val e = engine(.5, .5)
        val centreAt1 = bodyCentre(e, 1.0)
        var s = 0.6
        var maxDrift = 0.0
        while (s <= 1.6001) {
            resizeAt(e, s)
            val c = bodyCentre(e, s)
            maxDrift = maxOf(maxDrift, abs(c.first - centreAt1.first), abs(c.second - centreAt1.second))
            s += 0.02
        }
        assertTrue("中间位置放大时身体中心必须基本不动（实测最大漂移 ${maxDrift}px）", maxDrift < 2.0)
        val e2 = engine(.5, .5)
        val step = maxStepDelta(0.6, 1.6, 0.02) { scale -> resizeAt(e2, scale); bodyCentre(e2, scale) }
        assertTrue("不得出现单步大跳（实测最大单步 ${step}px）", step < 20.0)
    }

    @Test
    fun onTheFloorTheFeetStayGluedWhileGrowing() {
        val e = engine(.7, 1.0)
        var s = 0.6
        while (s <= 1.6001) {
            resizeAt(e, s)
            // 落脚面：世界 y=bottom 就是"脚在屏幕底边"（bottom = 安全高/尺 - 身高）
            val feet = (e.y + body.height) * s
            assertEquals("尺子 $s 时脚必须还在屏幕底边（不弹起、不陷入）", safeH, feet, 1.0)
            s += 0.02
        }
    }

    @Test
    fun againstTheLeftWallTheBodyStaysGluedWhileGrowing() {
        val e = engine(0.0, .7)
        var s = 0.6
        while (s <= 1.6001) {
            resizeAt(e, s)
            val left = e.x * s
            assertEquals("尺子 $s 时身体左缘必须贴着屏幕左边", 0.0, left, 1.0)
            s += 0.02
        }
    }

    @Test
    fun againstTheRightWallTheBodyStaysGluedWhileGrowing() {
        val e = engine(1.0, .7)
        var s = 0.6
        while (s <= 1.6001) {
            resizeAt(e, s)
            val right = (e.x + body.width) * s
            assertEquals("尺子 $s 时身体右缘必须贴着屏幕右边", safeW, right, 1.0)
            s += 0.02
        }
    }

    @Test
    fun aSnappedPetKeepsItsProtrusionInsteadOfPoppingIn() {
        // 贴右墙 + 半沉浸：服务在 reloadOptions 里 resize 之后会 settleEdge(force) 重新贴回去。
        val e = engine(1.0, .7)
        val overhangWorld = 24.0
        e.edgeOverhang = overhangWorld
        var s = 0.6
        while (s <= 1.6001) {
            resizeAt(e, s)
            // 模拟 settleEdge：贴回右墙，出界量按引擎的 edgeOverhang
            e.placeAt(e.rightEdge + overhangWorld, e.y)
            val right = (e.x + body.width) * s
            assertEquals(
                "尺子 $s 时探出量必须与设置的出界比例一致（不是被夹回屏内）",
                safeW + overhangWorld * s, right, 1.0,
            )
            s += 0.02
        }
    }
}
