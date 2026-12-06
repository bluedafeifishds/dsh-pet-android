package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 220 接线守卫：设置、服务下发、Q 弹/甩出/速率消费点、UI 文案都在。 */
class FeelWiringTest {

    private val module: File = listOf(File("src"), File("app/src"), File("android/app/src"))
        .map { it.absoluteFile }
        .firstOrNull { it.isDirectory }
        ?: error("找不到源码根目录")

    private fun source(relative: String): String {
        val f = File(module, relative)
        assertTrue("源文件不存在：${f.path}", f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun settingsAreGlobalAndWatched() {
        val prefs = source("main/java/com/bigfish/dshpet/PetPreferences.kt")
        listOf(
            "clickSquashEnabled", "clickSquashMs", "clickSquashBounces",
            "clickSquashStrength", "throwStrength", "playbackSpeed",
        ).forEach { assertTrue("缺字段：$it", prefs.contains(it)) }
        listOf(
            "KEY_CLICK_SQUASH_ENABLED", "KEY_CLICK_SQUASH_MS",
            "KEY_CLICK_SQUASH_BOUNCES", "KEY_CLICK_SQUASH_STRENGTH",
            "KEY_THROW_STRENGTH", "KEY_PLAYBACK_SPEED",
        ).forEach { assertTrue("缺 key/WATCHED：$it", prefs.contains(it)) }
    }

    @Test
    fun servicePushesFeelToEnginesAndViews() {
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        assertTrue(service.contains("private fun applyFeel(engine: PetEngine)"))
        assertTrue(service.contains("private fun applyFeel(view: PetView)"))
        assertTrue(service.contains("engine.playbackSpeed"))
        assertTrue(service.contains("engine.throwSpeedCap"))
        assertTrue(service.contains("view.squashEnabled"))
    }

    @Test
    fun engineKeepsSimClockAndOnlyAnimatesTheFrameClock() {
        val engine = source("main/java/com/bigfish/dshpet/PetEngine.kt")
        assertTrue(engine.contains("private var animElapsed"))
        assertTrue(engine.contains("elapsed += dt"))
        assertTrue(engine.contains("usesVisualClock"))
        assertTrue(engine.contains("effectivePlaybackSpeed"))
        assertTrue(engine.contains("animElapsed += dt * effectivePlaybackSpeed(mode)"))
        assertTrue(engine.contains("visualHold = usesVisualClock(PetMode.CLICK)"))
        assertTrue(engine.contains("clipClockElapsed(PetMode.MOVE)"))
        assertTrue(engine.contains("throwSpeedCap"))
        val prefs = source("main/java/com/bigfish/dshpet/PetPreferences.kt")
        assertTrue("旧 3x/4x 要读侧写回 2x", prefs.contains(
            "backend.write(mapOf(KEY_PLAYBACK_SPEED to normalized.playbackSpeed))",
        ))
    }

    @Test
    fun uiCardAndCopyExist() {
        val page = source("main/java/com/bigfish/dshpet/ui/page/PhysicsPage.kt")
        assertTrue(page.contains("FeelSection(options, onChanged)"))
        val card = source("main/java/com/bigfish/dshpet/ui/FeelSection.kt")
        listOf("feel_squash_title", "feel_throw_title", "feel_speed_title").forEach {
            assertTrue("缺 UI 文案引用：$it", card.contains(it))
        }
        assertTrue("手感卡要有共用恢复默认", card.contains("RestoreDefaultsButton"))
        val zh = source("main/res/values/strings_feel.xml")
        listOf("点击 Q 弹", "甩出力度", "播放速率", "轻柔", "标准", "强力", "疯狂")
            .forEach { assertTrue("缺中文文案：$it", zh.contains(it)) }
    }
}
