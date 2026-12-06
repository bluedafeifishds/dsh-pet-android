package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 渲染插值（宪法第一部分第 2 条：物理 60Hz、渲染独立 + lerp）。
 *
 * 关键不变量：
 * 1. `alpha = 1` 时必须**正好**是物理真值（否则画面会系统性落后/超前）；
 * 2. `alpha = 0` 时是上一步快照；
 * 3. 外部改写坐标（placeAt/resize/restorePosition）之后快照必须跟进，
 *    否则换形象/拖拽结束会看到「回放旧位置」的一帧。
 */
class PetEngineInterpolationTest {

    private val clips = listOf(
        ClipSpec("idle", "idle", 24.0, 24),
        ClipSpec("turn", "turn", 24.0, 12),
        ClipSpec("walk", "move", 24.0, 24, stride = 120.0),
        ClipSpec("click", "click", 24.0, 12),
        ClipSpec("drag", "drag", 24.0, 24),
    )

    private fun engine() = PetEngine(clips, random = kotlin.random.Random(7)).apply {
        resize(800.0, 1600.0, SourceBox(0.0, 0.0, 300.0, 400.0))
        placeAt(100.0, 400.0)
    }

    /** 真正把宠物甩起来：先按下（进入 DRAG），再松手给速度。 */
    private fun throwIt(engine: PetEngine) {
        engine.beginDrag()
        engine.release(1200.0, -1200.0)
    }

    @Test
    fun alphaOneIsThePhysicalTruth() {
        val engine = engine()
        throwIt(engine)
        engine.advanceFixed(1.0 / 60)
        assertEquals(engine.x, engine.visualX(1.0), 1e-9)
        assertEquals(engine.y, engine.visualY(1.0), 1e-9)
    }

    @Test
    fun alphaZeroIsThePreviousStepSnapshot() {
        val engine = engine()
        throwIt(engine)
        val before = engine.x
        engine.advanceFixed(1.0 / 60)
        assertTrue("这一步里 x 应当真的挪过，否则测不到插值", engine.x != before)
        assertEquals(before, engine.visualX(0.0), 1e-9)
    }

    @Test
    fun interpolationSitsBetweenTheTwoSnapshots() {
        val engine = engine()
        throwIt(engine)
        val before = engine.x
        engine.advanceFixed(1.0 / 60)
        val mid = engine.visualX(0.5)
        assertTrue(
            "中点应在两步之间：before=$before mid=$mid now=${engine.x}",
            mid in minOf(before, engine.x)..maxOf(before, engine.x),
        )
    }

    @Test
    fun externalPlacementSnapsTheSnapshot() {
        val engine = engine()
        throwIt(engine)
        engine.advanceFixed(1.0 / 60)
        engine.placeAt(500.0, 900.0)
        // 落位之后不许再"从旧位置插值过来"。
        assertEquals(500.0, engine.visualX(0.0), 1e-9)
        assertEquals(900.0, engine.visualY(0.0), 1e-9)
    }

    @Test
    fun clearInertiaZeroesVelocity() {
        val engine = engine()
        throwIt(engine)
        assertTrue(engine.vy != 0.0)
        engine.clearInertia()
        assertEquals(0.0, engine.vx, 1e-9)
        assertEquals(0.0, engine.vy, 1e-9)
    }
}