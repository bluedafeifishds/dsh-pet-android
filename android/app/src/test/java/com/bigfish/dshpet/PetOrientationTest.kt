package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 需求 2/3 的姿态数学：竖直重力保底、空中护头姿势、姿态收敛。
 *
 * **旋转已经作废**（用户 2026-10-18 晚红牌：放弃旋转、改用水平镜像、宠物永远直立），
 * 所以这里不再测「重力 → 角度」；左右朝向由 [PetEngineTest] 按重力横向分量钉住。
 */
class PetOrientationTest {

    @Test
    fun theVerticalFloorStopsTheFlatPhoneDrift() {
        assertEquals(PetOrientation.MIN_DOWN, PetOrientation.down(0.09), 1e-9)
        assertEquals(1.2, PetOrientation.down(1.2), 1e-9)
        // 倒扣时 y 为负是真的朝上，原样保留（否则倒扣手机的宠物会贴着天花板滑）。
        assertEquals(-0.9, PetOrientation.down(-0.9), 1e-9)
    }

    @Test
    fun smoothingTakesTheShortWayAround() {
        // 170° → -170°（等价 190°）应该 +20° 走近路，而不是 -340° 绕一整圈。
        val oneSecond = PetOrientation.approach(170.0, -170.0, 1.0)
        assertEquals("170 + 20 = 190（190 与 -170 是同一个角度）", 190.0, oneSecond, 1e-9)
        assertEquals("确实落在等价的 -170 上", 0.0, (oneSecond + 170.0) % 360.0, 1e-9)
        assertEquals(175.0, PetOrientation.approach(170.0, -170.0, 1.0 / 60), 1e-6)
        // 限速：300°/s，一帧 1/60s 最多走 5°。
        assertEquals(-5.0, PetOrientation.approach(-10.0, 10.0, 1.0 / 60), 1e-9)
        assertEquals(10.0, PetOrientation.approach(-10.0, 10.0, 1.0), 1e-9)
        // 现在的唯一用途：把残留角度平滑收回直立。
        assertEquals(-5.0, PetOrientation.approach(-10.0, PetOrientation.UPRIGHT, 1.0 / 60), 1e-9)
    }

    @Test
    fun curlShrinksInTheAirAndOpensOnLanding() {
        assertEquals(1.0, PetOrientation.curlScale(0.0), 1e-9)
        assertEquals(PetOrientation.CURL_SCALE, PetOrientation.curlScale(1.0), 1e-9)
        assertTrue(PetOrientation.curlScale(.5) in PetOrientation.CURL_SCALE..1.0)
        assertEquals(.2, PetOrientation.approachCurl(0.0, 1.0, .05), 1e-9)
        assertEquals(1.0, PetOrientation.approachCurl(0.0, 1.0, 1.0), 1e-9)
        assertEquals(0.0, PetOrientation.approachCurl(1.0, 0.0, 1.0), 1e-9)
    }

    @Test
    fun nonsenseInputNeverThrows() {
        assertEquals(PetOrientation.MIN_DOWN, PetOrientation.down(Double.NaN), 1e-9)
        assertEquals(1.0, PetOrientation.curlScale(Double.NaN), 1e-9)
        assertEquals(12.0, PetOrientation.approach(12.0, Double.NaN, .05), 1e-9)
        assertEquals(0.5, PetOrientation.approach(0.5, 90.0, 0.0), 1e-9)
    }
}