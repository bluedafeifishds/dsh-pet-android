package com.bigfish.dshpet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 224：摸头识别阈值与“不吞单击/不误触发”的纯逻辑验收。 */
class HeadPatDetectorTest {

    private fun detector() = HeadPatDetector(legPx = 8f, maxNetPx = 24f, windowMs = 600L)

    @Test
    fun threeReversalsInsideTheWindowAreRecognized() {
        val d = detector()
        d.reset(100f, 0)
        // 左→右→左→右：三次反向，每段 10px，净位移 10px。
        assertFalse(d.onMove(110f, 100))
        assertFalse(d.onMove(100f, 180))
        assertFalse(d.onMove(110f, 260))
        assertTrue(d.onMove(100f, 340))
        assertTrue(d.isDone)
    }

    @Test
    fun aStraightDragNeverTriggers() {
        val d = detector()
        d.reset(100f, 0)
        for (i in 1..20) assertFalse(d.onMove(100f + i * 4f, i * 20L))
        assertFalse(d.isDone)
    }

    @Test
    fun slowReversalsAfterTheWindowDoNotTrigger() {
        val d = detector()
        d.reset(100f, 0)
        d.onMove(110f, 100)
        d.onMove(100f, 200)
        d.onMove(110f, 300)
        assertFalse("超过 600ms 的往返不属于摸头", d.onMove(100f, 700))
        assertFalse(d.isDone)
    }

    @Test
    fun tooMuchNetTravelDoesNotTrigger() {
        val d = detector()
        d.reset(100f, 0)
        // 反向够，但净位移 30px > 24px。
        d.onMove(110f, 50)
        d.onMove(100f, 100)
        d.onMove(110f, 150)
        assertFalse(d.onMove(130f, 200))
        assertFalse(d.isDone)
    }

    @Test
    fun aTapWithoutAnyMoveNeverCreatesARecognition() {
        val d = detector()
        d.reset(100f, 0)
        // 单击只有 DOWN/UP，没有 MOVE；检测器不应成立，PetView 仍走 performClick。
        assertFalse(d.isDone)
    }

    @Test
    fun draggingThePetAwayAndBackNeverTriggers() {
        val d = detector()
        d.reset(100f, 0)
        // 模拟“拖着宠物来回甩”：第一次就离开 50px，超过 24px 的起手半径，直接作废。
        assertFalse(d.onMove(150f, 50))
        assertFalse(d.onMove(100f, 100))
        assertFalse(d.onMove(150f, 150))
        assertFalse(d.onMove(100f, 200))
        assertFalse(d.isDone)
    }

    @Test
    fun onlyOneRecognitionPerGesture() {
        val d = detector()
        d.reset(100f, 0)
        d.onMove(110f, 50)
        d.onMove(100f, 100)
        d.onMove(110f, 150)
        assertTrue(d.onMove(100f, 200))
        assertTrue("已成立后继续 MOVE 仍返回 true，但只触发一次由调用方保证", d.onMove(140f, 250))
    }
}
