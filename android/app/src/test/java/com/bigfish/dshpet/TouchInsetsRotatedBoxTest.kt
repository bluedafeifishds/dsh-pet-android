package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Test

/** 229：旋转后的触摸 AABB。 */
class TouchInsetsRotatedBoxTest {

    @Test
    fun zeroDegreesIsUnchanged() {
        val box = SpriteBox(10f, 20f, 100f, 50f)
        val rotated = TouchInsets.rotatedBox(box, 60f, 45f, 0.0)
        assertEquals(box, rotated)
    }

    @Test
    fun ninetyDegreesSwapsTheDeltas() {
        val box = SpriteBox(0f, 0f, 100f, 20f)
        val rotated = TouchInsets.rotatedBox(box, 50f, 10f, 90.0)
        // 100×20 绕中心转 90° ⇒ 20×100。
        assertEquals(20.0f, rotated.width, 0.01f)
        assertEquals(100.0f, rotated.height, 0.01f)
        assertEquals(40.0f, rotated.left, 0.01f)
        assertEquals(-40.0f, rotated.top, 0.01f)
    }

    @Test
    fun twentyFiveDegreesExpandsTheBox() {
        val box = SpriteBox(0f, 0f, 100f, 100f)
        val rotated = TouchInsets.rotatedBox(box, 50f, 50f, 25.0)
        // 正方形旋转后 AABB 边长为 100*(cos25+sin25) ≈ 132.9。
        assertEquals(132.9f, rotated.width, 0.2f)
        assertEquals(132.9f, rotated.height, 0.2f)
    }
}
