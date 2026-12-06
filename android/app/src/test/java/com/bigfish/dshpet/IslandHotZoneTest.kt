package com.bigfish.dshpet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 顶部中心热区的纯几何 + **"不许再改系统触摸区"的回归门**。
 *
 * 背景（2026-11-01 翻车）：第一版用反射把窗口可触摸区收缩到热区，岛彻底点不动，
 * 用户下令废弃底层收缩、改成 View 层坐标拦截。这里除了钉住算术，还钉住
 * "IslandHost 里不许出现任何收缩触摸区的代码"，防止下次有人"优化"回去。
 */
class IslandHotZoneTest {

    private val density = 2.75f          // realme RMX3300
    private val screen = 1080            // 屏宽 px

    @Test
    fun widthIsOneThirdOfScreenWhenThatIsTheSmallerNumber() {
        // min(1080/3=360, 240dp*2.75=660) = 360 —— 与用户口述的"中心 360px"一致
        assertTrue(IslandHotZone.widthPx(screen, density) == 360)
    }

    @Test
    fun widthIsCappedAt240dpOnWideScreens() {
        // 2400/3 = 800，但 240dp*3.0 = 720 更小 → 720 是上限
        assertTrue(IslandHotZone.widthPx(2400, 3.0f) == 720)
    }

    @Test
    fun tinyScreensStillGetAUsableZone() {
        assertTrue(IslandHotZone.widthPx(300, 1.0f) == 100)
        assertTrue("永远不能算出 0 宽度", IslandHotZone.widthPx(1, 1.0f) >= 1)
    }

    @Test
    fun centerHitAndBothEdgesAreInside() {
        assertTrue("正中央当然算", IslandHotZone.containsX(540f, screen, density))
        assertTrue("左边界（含）", IslandHotZone.containsX(360f, screen, density))
        assertTrue("右边界（含）", IslandHotZone.containsX(720f, screen, density))
    }

    @Test
    fun justOutsideTheZoneDoesNotCount() {
        assertFalse("左边界外 1px", IslandHotZone.containsX(359f, screen, density))
        assertFalse("右边界外 1px", IslandHotZone.containsX(721f, screen, density))
        assertFalse("屏幕左边缘", IslandHotZone.containsX(0f, screen, density))
        assertFalse("屏幕右边缘", IslandHotZone.containsX(1080f, screen, density))
    }

    @Test
    fun unmeasurableScreenFallsBackToAccepting() {
        // 宁可误触，也不能把岛点死 —— 这正是上一版翻车的方向
        assertTrue("量不出屏幕宽度时必须仍然能点", IslandHotZone.containsX(0f, 0, density))
        assertTrue(IslandHotZone.widthPx(0, density) == 0)
    }

    @Test
    fun islandHostNeverShrinksTheSystemTouchRegionAgain() {
        val src = File("src/main/java/com/bigfish/dshpet/IslandHost.kt")
        assertTrue("找不到 IslandHost.kt：${src.absolutePath}", src.isFile)
        // 只看代码，不看注释 —— 注释里正好写着"上一版用 TOUCHABLE_INSETS_CONTENT 翻车了"，
        // 那是要长期保留的教训，不能被自己的门禁判成违规。
        val code = src.readLines()
            .filterNot { line ->
                val t = line.trimStart()
                t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
            }
            .joinToString("\n")
        for (banned in listOf("TOUCHABLE_INSETS", "contentInsets", "InternalInsetsInfo", "installHotZone")) {
            assertFalse(
                "用户 2026-11-01 明令废弃底层触摸区收缩，IslandHost 代码里不许再出现 $banned",
                code.contains(banned),
            )
        }
        // 必须保留的 View 层拦截
        assertTrue("必须在 DOWN 时用热区判坐标", code.contains("insideHotZone(event.rawX)"))
        assertTrue("热区外必须 return false 不消费", code.contains("return@setOnTouchListener false"))
        assertTrue("不许再挂 OnClickListener（它会让热区外也触发 toggle）", !code.contains("setOnClickListener"))
    }
}
