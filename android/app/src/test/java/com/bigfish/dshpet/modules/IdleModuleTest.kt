package com.bigfish.dshpet.modules

import com.bigfish.dshpet.ClipSpec
import com.bigfish.dshpet.PetEngine
import com.bigfish.dshpet.PetHandle
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.SourceBox
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长时间闲置（改进-02）：180 秒没有任何互动才生气 4 秒，
 * 任何互动（点击、拖动、走位、进食）都让计时归零。
 */
class IdleModuleTest {

    private val host = FakeHost(PetOptions(idleAnger = true))
    private val module = IdleModule().also { it.enable(host) }
    private val pet = FakeHost.pet(0)

    /** 一帧 0.1 秒，[seconds] 秒就是 frames(seconds×10)。 */
    private fun wait(seconds: Double) = repeat((seconds * 10).toInt()) { module.onFrame(pet, .1) }

    @Test
    fun `180 seconds of silence makes it sulk`() {
        wait(179.0)
        assertFalse("179 秒还不该生气", pet.engine.isAngry)
        wait(2.0)
        assertTrue("越过 180 秒就要生气", pet.engine.isAngry)
        assertTrue("生气是按住一段姿势演的", pet.engine.isHolding)
    }

    @Test
    fun `any interaction resets the quiet timer`() {
        wait(170.0)
        module.onEvent(PetEvent.Clicked(pet))
        wait(170.0)
        assertFalse("刚被打过招呼，计时要从头算", pet.engine.isAngry)
        wait(11.0)
        assertTrue("再过 180 秒照样会生气", pet.engine.isAngry)
    }

    @Test
    fun `being held or walking is not idling`() {
        pet.engine.beginDrag()
        wait(200.0)
        assertFalse("被手指按着不算闲置", pet.engine.isAngry)
    }

    /**
     * 自主游走**不算**用户互动——真机实测过：开着「自由游走」时宠物每几十秒自己走一趟，
     * 如果把它算成互动，180 秒永远攒不满，这个功能等于没实现。
     */
    @Test
    fun `wandering on its own is not an interaction`() {
        // 自带一段 10 秒的片子：FakeHost 那套 4 帧测试片在待机 0.17 秒就播完并重开，
        // 永远等不到「允许指挥」的闸门（0.6 秒），指挥不动它。
        val walker = PetHandle(7, PetEngine(listOf(
            ClipSpec("idle", "idle", 24.0, 240, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            ClipSpec("turn", "turn", 24.0, 240, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            ClipSpec("move", "move", 24.0, 240, crop = SourceBox(0.0, 0.0, 10.0, 10.0)),
            ClipSpec("anger_x", "anger", 24.0, 240, crop = SourceBox(0.0, 0.0, 10.0, 10.0)))))
        walker.engine.resize(800.0, 600.0)
        walker.engine.wander = false
        repeat(45) { walker.engine.advance(1.0 / 60) }   // 0.75s，越过「刚待机」闸门
        assertTrue("命令它走起来（模拟自主游走的那一趟）", walker.engine.approachStep(400.0))
        assertTrue("确实在走", walker.engine.isMoving)
        repeat(1850) { module.onFrame(walker, .1) }
        assertTrue("自己走这一趟不该把闲置计时清零", walker.engine.isAngry)
    }

    @Test
    fun `a posed pet is not idling`() {
        // 进食/生气都是按住姿势：这期间当然不是「闲置」，不许叠加新的生气。
        assertTrue(pet.engine.holdPose("idle", 300.0, "idle"))
        wait(200.0)
        assertFalse(pet.engine.isAngry)
    }

    @Test
    fun `the diagnostics reports the shortest quiet time`() {
        wait(5.0)
        assertTrue("要能看出已经静了多久", module.diagnostics().startsWith("idleQuiet="))
    }
}
