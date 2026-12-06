package com.bigfish.dshpet

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 触摸命中判定的守卫：窗口是全 clip 并集，透明区不许吃桌面点击（用户 2026-10-18 拍板）。
 */
class SpriteHitTest {
    // 真机待机时的量：窗口 566×403，精灵矩形 314×341，摆在窗口里的 (100.6, 52) 处。
    private val rect = HitRect(100.6, 52.0, 414.6, 393.0)
    private val pivotX = 283.0
    private val pivotY = 220.0

    /** 真机密度是 480dpi → density 3.0；余量按 dp 换算，不写死 px。 */
    private val slack = SpriteHit.slackPx(3.0f)

    @Test
    fun aTapOnTheSpriteIsAccepted() {
        for (degrees in 0 until 360 step 15) {
            for (curlScale in listOf(1.0, PetOrientation.CURL_SCALE)) {
                val box = SpriteHit.footprint(rect, pivotX, pivotY, degrees.toDouble(), curlScale)
                val frame = SpriteHit.toFrameSpace(box.centreX, box.centreY, pivotX, pivotY,
                    degrees.toDouble(), curlScale)
                assertTrue("角度 $degrees curl=$curlScale 点在精灵正中却不认",
                    SpriteHit.containsFramePoint(frame, rect, slack))
            }
        }
    }

    @Test
    fun aTapTwentyPixelsOffTheSpriteIsRejected() {
        // 原来待机时每侧约 100px 全被吃掉；这里要求离开精灵 20px 就必须放行给下面的图标。
        for (degrees in 0 until 360 step 15) {
            val box = SpriteHit.footprint(rect, pivotX, pivotY, degrees.toDouble(), 1.0)
            for (point in listOf(box.left - 20 to box.centreY, box.right + 20 to box.centreY,
                box.centreX to box.top - 20, box.centreX to box.bottom + 20)) {
                val frame = SpriteHit.toFrameSpace(point.first, point.second, pivotX, pivotY,
                    degrees.toDouble(), 1.0)
                assertFalse("角度 $degrees 精灵外 20px 的透明区还想吃点击：$point",
                    SpriteHit.containsFramePoint(frame, rect, slack))
            }
        }
    }

    @Test
    fun onlyAFewPixelsOfSlackAreGiven() {
        // 真机密度 3.0 → 余量 4.5px：出框 3px 仍算点中，出框 6px 必须放行。
        assertTrue(SpriteHit.containsFramePoint(SpriteHit.Point(rect.left - 3.0, rect.centreY),
            rect, slack))
        assertFalse(SpriteHit.containsFramePoint(SpriteHit.Point(rect.left - 6.0, rect.centreY),
            rect, slack))
    }

    @Test
    fun theSlackFollowsTheScreenDensity() {
        // 跨设备守卫：余量是 dp，必须随密度换算。写死 px 会让 1.0 密度的机器有 4dp 宽容度、
        // 3.0 密度的机器只剩 1.3dp（手指宽容度随设备漂移）。
        for (density in listOf(1.0f, 2.625f, 3.0f, 3.5f)) {
            assertEquals("density=$density 的像素余量不对",
                SpriteHit.SLACK_DP * density, SpriteHit.slackPx(density), 1e-9)
        }
        // 各设备换算成 dp 之后必须一样。
        for (density in listOf(1.0f, 2.625f, 3.0f, 3.5f)) {
            assertEquals("density=$density 换算回 dp 不一致",
                SpriteHit.SLACK_DP, SpriteHit.slackPx(density) / density, 1e-9)
        }
    }

    @Test
    fun theFootprintIsTheRectWhenNothingIsTransformed() {
        val box = SpriteHit.footprint(rect, pivotX, pivotY, 0.0, 1.0)
        assertEquals(rect.left, box.left, 1e-6)
        assertEquals(rect.top, box.top, 1e-6)
        assertEquals(rect.right, box.right, 1e-6)
        assertEquals(rect.bottom, box.bottom, 1e-6)
    }

    @Test
    fun theFrameSpaceUndoesTheRotation() {
        // 正向就是画布的约定：绕身体中心旋转 +degrees。
        val degrees = 37.0
        val radians = Math.toRadians(degrees)
        val source = SpriteHit.Point(rect.left + 30.0, rect.top + 40.0)
        val dx = source.x - pivotX
        val dy = source.y - pivotY
        val rotatedX = pivotX + dx * cos(radians) - dy * sin(radians)
        val rotatedY = pivotY + dx * sin(radians) + dy * cos(radians)
        val back = SpriteHit.toFrameSpace(rotatedX, rotatedY, pivotX, pivotY, degrees, 1.0)
        assertEquals(source.x, back.x, 1e-6)
        assertEquals(source.y, back.y, 1e-6)
    }

    @Test
    fun theSourcePointIsMirroredWithTheFrame() {
        val crop = SourceBox(200.0, 60.0, 452.0, 394.0)
        // 帧矩形比裁框大 renderScale 倍，所以 10px 的视图位移对应 10*k 个源像素。
        val k = crop.width / rect.width
        val centre = SpriteHit.Point(rect.centreX, rect.centreY)
        assertEquals((crop.left + crop.right) / 2.0,
            SpriteHit.sourcePoint(centre, rect, crop, mirrored = false).x, 1e-6)
        assertEquals(SpriteHit.sourcePoint(centre, rect, crop, mirrored = false).x,
            SpriteHit.sourcePoint(centre, rect, crop, mirrored = true).x, 1e-6)
        val left = SpriteHit.Point(rect.left + 10.0, rect.centreY)
        assertEquals(crop.left + 10.0 * k,
            SpriteHit.sourcePoint(left, rect, crop, mirrored = false).x, 1e-6)
        assertEquals(crop.right - 10.0 * k,
            SpriteHit.sourcePoint(left, rect, crop, mirrored = true).x, 1e-6)
    }
}