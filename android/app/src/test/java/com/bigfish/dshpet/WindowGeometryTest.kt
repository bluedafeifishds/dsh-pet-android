package com.bigfish.dshpet

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The union window must not move the pet. For every clip, the on-screen rect of
 * the crop has to match the per-clip window the 0.1.0 client placed, within the
 * one pixel that independent rounding can cost.
 */
class WindowGeometryTest {
    private val body = SourceBox(212.0, 60.0, 428.0, 330.0)
    private val idle = SourceBox(194.0, 58.0, 446.0, 332.0)
    private val wideClick = SourceBox(114.0, 62.0, 526.0, 332.0)
    private val tallClick = SourceBox(181.0, 17.0, 459.0, 333.0)
    private val move = SourceBox(119.0, 56.0, 521.0, 337.0)
    private val union = SourceBox(114.0, 17.0, 526.0, 337.0)
    private val scale = 1.2444

    @Test
    fun unionCoversEveryClipCrop() {
        val clips = listOf(idle, wideClick, tallClick, move).map {
            ClipSpec("clip", "idle", 24.0, 241, crop = it)
        }
        val computed = WindowGeometry.union(clips)
        assertEquals(union, computed)
        for (crop in listOf(idle, wideClick, tallClick, move)) {
            assertTrue(computed.left <= crop.left && computed.top <= crop.top)
            assertTrue(computed.right >= crop.right && computed.bottom >= crop.bottom)
        }
    }

    @Test
    fun everyClipKeepsThePositionAndSizeThePerClipWindowHad() {
        val bodyX = 300.0
        val bodyY = 400.0
        val safeLeft = 0
        val safeTop = 100
        val placement = WindowGeometry.placement(bodyX, bodyY, body, union, scale, safeLeft, safeTop)
        assertEquals((safeTop + (bodyY + union.top - body.top) * scale).toInt(), placement.y)
        for (crop in listOf(idle, wideClick, tallClick, move)) {
            val offset = WindowGeometry.contentOffset(crop, union, scale)
            val legacyLeft = (safeLeft + (bodyX + crop.left - body.left) * scale).toInt()
            val legacyTop = (safeTop + (bodyY + crop.top - body.top) * scale).toInt()
            assertTrue("clip ${crop.left} moved horizontally",
                abs((placement.x + offset.x) - legacyLeft) <= 1.5)
            assertTrue("clip ${crop.top} moved vertically",
                abs((placement.y + offset.y) - legacyTop) <= 1.5)
        }
    }

    @Test
    fun theWidestPulseFitsWithoutChangingTheBodyAnchor() {
        val offset = WindowGeometry.contentOffset(union, union, scale)
        val placement = WindowGeometry.placement(300.0, 400.0, body, union, scale, 0, 0)
        val pulse = Squash.geometry(offset.x, offset.y,
            (union.width * scale).toFloat(), (union.height * scale).toFloat(), .5)
        assertTrue("left=${pulse[0]}", pulse[0] >= 0)
        assertTrue("right=${pulse[0] + pulse[2]} window=${placement.width}",
            pulse[0] + pulse[2] <= placement.width)
        assertEquals(0f, offset.y, 0f)
    }

    @Test
    fun windowNeverCollapsesToAnEmptySurface() {
        val tiny = SourceBox(0.0, 0.0, 0.4, 0.4)
        val placement = WindowGeometry.placement(0.0, 0.0, body, tiny, .1, 0, 0)
        assertTrue(placement.width >= 1 && placement.height >= 1)
    }

    // ---- 需求 1：全角度旋转（窗口要装得下，但绝不能把宠物挪走） ----

    @Test
    fun rotationNeverMovesThePetOnScreen() {
        val bodyX = 300.0
        val bodyY = 400.0
        val safeTop = 100
        val expectedLeft = (bodyX + union.left - body.left) * scale
        val expectedTop = safeTop + (bodyY + union.top - body.top) * scale
        for (degrees in listOf(0.0, 37.0, 90.0, 180.0, -90.0, 271.0, -170.0)) {
            val frame = WindowGeometry.rotation(body, union, scale, degrees)
            val placement = WindowGeometry.anchored(bodyX, bodyY, body, scale, 0, safeTop, frame)
            val offset = WindowGeometry.contentOffset(union, union, scale)
            val left = placement.x + offset.x + frame.shiftX
            val top = placement.y + offset.y + frame.shiftY
            assertTrue("角度 $degrees 横向漂了：$left vs $expectedLeft",
                abs(left - expectedLeft) <= 1.5)
            assertTrue("角度 $degrees 纵向漂了：$top vs $expectedTop",
                abs(top - expectedTop) <= 1.5)
        }
    }

    @Test
    fun theRotatedWindowAlwaysContainsTheSquashedSprite() {
        val width = union.width * scale
        val height = union.height * scale
        val pulse = width * Squash.WIDEN / 2
        val offset = WindowGeometry.contentOffset(union, union, scale)
        for (degrees in 0 until 360 step 5) {
            val frame = WindowGeometry.rotation(body, union, scale, degrees.toDouble())
            val left = offset.x + frame.shiftX - pulse
            // offset/shift 都是 Float，而 pulse 是 Double：显式升成 Double，
            // 否则 corners 里的 top、top + height 会以 Float 传进 doubleArrayOf。
            val top = (offset.y + frame.shiftY).toDouble()
            val corners = doubleArrayOf(left, top, left + width + 2 * pulse, top,
                left + width + 2 * pulse, top + height, left, top + height)
            val radians = Math.toRadians(degrees.toDouble())
            val cos = kotlin.math.cos(radians)
            val sin = kotlin.math.sin(radians)
            var index = 0
            while (index < corners.size) {
                val dx = corners[index] - frame.pivotX
                val dy = corners[index + 1] - frame.pivotY
                val rx = frame.pivotX + dx * cos - dy * sin
                val ry = frame.pivotY + dx * sin + dy * cos
                assertTrue("角度 $degrees 左侧被裁：$rx", rx >= -1.0)
                assertTrue("角度 $degrees 右侧被裁：$rx > ${frame.width}", rx <= frame.width + 1.0)
                assertTrue("角度 $degrees 上方被裁：$ry", ry >= -1.0)
                assertTrue("角度 $degrees 下方被裁：$ry > ${frame.height}", ry <= frame.height + 1.0)
                index += 2
            }
        }
    }

    @Test
    fun anUprightPhoneKeepsTheWindowAsTightAsBefore() {
        // 手机立着（最常见的情形）时窗口不能凭空变大：多出来的透明边会吞掉点击。
        val frame = WindowGeometry.rotation(body, union, scale, 0.0)
        val legacy = WindowGeometry.placement(300.0, 400.0, body, union, scale, 0, 0)
        assertTrue("直立时多出死区：${frame.width} vs ${legacy.width}",
            frame.width <= legacy.width + 5)
        assertTrue("直立时高度变了：${frame.height} vs ${legacy.height}",
            abs(frame.height - legacy.height) <= 4)
    }

    @Test
    fun theWindowStaysTightAtEveryAngle() {
        // 触控优先（用户 2026-10-18 拍板：绝不让透明边缘吃掉桌面点击）：窗口贴着**当前角度**，
        // 不再按角度分档取并集——分档会让立着时也得装得下整档的斜置框，凭空多出一圈死区。
        // 这条逐角度盯着「窗口不许明显大于精灵旋转后的外接框」，死区只允许取整与 pad=2 的几像素。
        val boxWidth = union.width * scale + 2 * (union.width * scale * Squash.WIDEN / 2)
        val boxHeight = union.height * scale
        for (degrees in 0 until 360 step 5) {
            val frame = WindowGeometry.rotation(body, union, scale, degrees.toDouble())
            val radians = Math.toRadians(degrees.toDouble())
            val tightWidth = abs(boxWidth * kotlin.math.cos(radians)) +
                abs(boxHeight * kotlin.math.sin(radians))
            val tightHeight = abs(boxWidth * kotlin.math.sin(radians)) +
                abs(boxHeight * kotlin.math.cos(radians))
            assertTrue("角度 $degrees 横向多出死区：${frame.width} vs $tightWidth",
                frame.width <= tightWidth + 6)
            assertTrue("角度 $degrees 纵向多出死区：${frame.height} vs $tightHeight",
                frame.height <= tightHeight + 6)
        }
    }
}
