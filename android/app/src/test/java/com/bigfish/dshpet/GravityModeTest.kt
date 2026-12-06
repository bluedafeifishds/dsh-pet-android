package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FR-03 全局重力三选一（`dsh293` / 189）的判据。
 *
 * 这一批的真实目标是**把一个假开关接通**，所以判据必须能证伪"接了但没生效"：
 * 1. [dirOf] 三档各自的输出（TILT 直传 / DOWN 恒向下 / OFF 归零）；
 * 2. `OFF` 下 `RicePhysics.step` 的竖直速度增量**严格为 0**，且 `gravity` 仍传 1.0
 *    —— 证明"关重力"不是靠把 gravity 设 0（那条路走不通：`GRAVITY_MIN=0.25` 会把它抬回去）；
 * 3. 迁移四条（旧开关 → 新模式，且新键存在时旧键不覆盖）；
 * 4. `KEY_GRAVITY_MODE` 必须进 `WATCHED_KEYS`（旧 `gravityEnabled` 就是死在这里）；
 * 5. 白饭在 OFF 下**仍然会落到底并停稳**（否则宠物永远吃不到饭）。
 */
class GravityModeTest {

    private val dt = 1.0 / 60.0

    /** 1. 三档各自的方向。 */
    @Test
    fun dirOfCoversTheThreeModes() {
        assertEquals(0.3 to 0.7, dirOf(GravityMode.TILT, 0.3, 0.7))
        assertEquals(0.0 to 1.0, dirOf(GravityMode.DOWN, 0.3, 0.7))
        assertEquals(0.0 to 0.0, dirOf(GravityMode.OFF, 0.3, 0.7))
    }

    /** 2. OFF：重力项归零，且**不是**靠夹取生效（gravity 传默认 1.0）。 */
    @Test
    fun offModeAddsNoVerticalSpeedEvenWithNormalGravity() {
        val (tx, ty) = dirOf(GravityMode.OFF, 0.4, 0.9)
        val step = RicePhysics.step(
            x = 10.0, y = 10.0, vx = 0.0, vy = 0.0, dt = dt,
            right = 100.0, bottom = 100.0, tiltX = tx, tiltY = ty,
            gravity = 1.0,
        )
        assertEquals("OFF 下不许有任何重力加速度", 0.0, step.vy, 1e-12)
        assertEquals("OFF 下横向也不许有分量", 0.0, step.vx, 1e-12)
        assertEquals("没有初速就不该动", 10.0, step.y, 1e-12)
    }

    /** 2 的反面：TILT 下同样的 gravity 必须真的加速（否则上面的 0 没有意义）。 */
    @Test
    fun tiltModeStillAccelerates() {
        val (tx, ty) = dirOf(GravityMode.TILT, 0.0, 1.0)
        val step = RicePhysics.step(
            x = 10.0, y = 10.0, vx = 0.0, vy = 0.0, dt = dt,
            right = 100.0, bottom = 100.0, tiltX = tx, tiltY = ty,
            gravity = 1.0,
        )
        assertTrue("TILT 下必须往下加速", step.vy > 1.0)
    }

    /** 3. 迁移：旧开关 true/缺失 → TILT，false → OFF；新键存在时旧键不覆盖。 */
    @Test
    fun legacySwitchMigratesToTheModeOnce() {
        // 旧键 false：以前"关掉重力"，对应的就是 OFF。
        assertEquals(GravityMode.OFF, GravityMode.resolve(null, false))
        // 旧键 true：升级前行为（跟倾斜）保持。
        assertEquals(GravityMode.TILT, GravityMode.resolve(null, true))
        // 两个键都没有：默认 TILT。
        assertEquals(GravityMode.TILT, GravityMode.resolve(null, null))
        // 新键已存在：旧键怎样都不许覆盖（幂等）。
        assertEquals(GravityMode.TILT, GravityMode.resolve("tilt", false))
        assertEquals(GravityMode.DOWN, GravityMode.resolve("down", false))
        assertEquals(GravityMode.OFF, GravityMode.resolve("off", true))
    }

    /** 4. `gravityMode` 必须进 `WATCHED_KEYS`，否则改了不触发 `reloadOptions()`（假开关）。 */
    @Test
    fun theGravityModeKeyIsWatched() {
        assertTrue(
            "gravityMode 不在 WATCHED_KEYS 里 = 又一个假开关",
            PetPreferences.WATCHED_KEYS.contains(PetPreferences.KEY_GRAVITY_MODE),
        )
        // 同时确认物理层真的读它（源码扫描：三处消费点各一行）。
        val service = listOf(
            "src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
            "app/src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
        ).map { File(it) }.firstOrNull { it.isFile }!!.readText(Charsets.UTF_8)
        assertTrue("宠物重力方向必须走 dirOf", service.contains("dirOf(settings.gravityMode"))
        assertTrue("白饭必须走 foodDirOf（否则碗永远 settled 不了）",
            service.contains("foodDirOf(settings.gravityMode"))
        assertTrue("传感器开关必须认模式", service.contains("settings.gravityMode == GravityMode.TILT"))
    }

    /** 5. 白饭在 OFF 下仍然落地并停稳（`FeedingModule` 靠 `settled` 才吃）。 */
    @Test
    fun riceStillLandsWhenGravityIsOff() {
        val bowl = Rice(1)
        bowl.resize(320.0, 480.0)
        bowl.placeAt(100.0, 40.0)
        val (tx, ty) = foodDirOf(GravityMode.OFF, 0.0, 0.0)
        var frames = 0
        while (!bowl.settled && frames < 600) {
            bowl.step(dt, tx, ty, gravity = 1.0, gravityMul = 1.0)
            frames++
        }
        assertTrue("白饭在 OFF 下必须落地停稳（干了 $frames 帧还没 settled）", bowl.settled)
        assertEquals("停稳位置应贴着地面", 480.0, bowl.y, 1.0)
    }

    /** 反证：如果真按"OFF 就传 (0,0) 给食物"，碗永远不落地 —— 这条钉住"必须用 foodDirOf"。 */
    @Test
    fun riceNeverLandsIfTheFoodFollowsThePetMode() {
        val bowl = Rice(2)
        bowl.resize(320.0, 480.0)
        bowl.placeAt(100.0, 40.0)
        val (tx, ty) = dirOf(GravityMode.OFF, 0.0, 0.0)
        repeat(600) { bowl.step(dt, tx, ty, gravity = 1.0, gravityMul = 1.0) }
        assertEquals("食物失重就永远停在原地，这正是要避免的", false, bowl.settled)
    }

    /**
     * 6. `gravity_hint`（"关闭重力时它会停在半空…"）**只能在 OFF 下渲染**。
     *
     * 常驻会在默认状态（TILT + 折叠）下让用户读到"它现在就停在半空"的错觉 ——
     * 文案与当前状态不符（dsh150 同族）。这条同时是"别把它改回常驻"的守卫。
     */
    @Test
    fun theHalfAirHintOnlyRendersInOffMode() {
        val screen = listOf(
            "src/main/java/com/bigfish/dshpet/ui/HomeScreen.kt",
            "app/src/main/java/com/bigfish/dshpet/ui/HomeScreen.kt",
        ).map { File(it) }.firstOrNull { it.isFile }!!.readText(Charsets.UTF_8)
        val hint = screen.indexOf("R.string.gravity_hint")
        assertTrue("gravity_hint 还得在（只在 OFF 下显示）", hint >= 0)
        val guard = screen.lastIndexOf("options.gravityMode == GravityMode.OFF", hint)
        assertTrue("gravity_hint 必须包在 `== OFF` 的判断里，不能常驻", guard >= 0)
        val between = screen.substring(guard, hint)
        assertTrue("判断与文案之间不许出现闭合大括号（文案被挪到 if 外面了）", !between.contains("}"))
    }
}
