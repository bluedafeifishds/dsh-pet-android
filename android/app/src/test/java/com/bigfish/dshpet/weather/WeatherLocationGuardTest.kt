package com.bigfish.dshpet.weather

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh246 定位权限的**源码守卫**（JVM 单测跑不到权限弹窗，只能扫源码）。
 *
 * 用户硬判据：「权限只在你点「更新定位」那一刻才弹，不点不弹」。
 * 这条只能靠"请求点唯一 + 位置读取点唯一 + 后台路径不碰"来保证。
 */
class WeatherLocationGuardTest {

    private fun findModuleRoot(): File {
        val candidates = listOf(File("app/src"), File("src"), File("android/app/src"))
        return candidates.map { it.absoluteFile }.firstOrNull { it.isDirectory }
            ?: error("找不到源码根目录（cwd=${File(".").absolutePath}）")
    }

    private fun source(relative: String): String {
        val file = File(findModuleRoot(), relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun page() = source("main/java/com/bigfish/dshpet/ui/page/WeatherPage.kt")

    @Test
    fun manifestDeclaresCoarseLocationOnly() {
        val manifest = source("main/AndroidManifest.xml")
        assertTrue("必须声明粗定位", manifest.contains("android.permission.ACCESS_COARSE_LOCATION"))
        assertFalse("不许要精确位置", manifest.contains("ACCESS_FINE_LOCATION"))
    }

    @Test
    fun permissionIsRequestedOnceAndOnlyFromTheUpdateLocationButton() {
        val text = page()
        assertTrue(
            "权限请求只许出现一次",
            Regex("RequestPermission\\(\\)").findAll(text).count() == 1,
        )
        assertTrue(
            "权限名只许出现一次",
            Regex("Manifest\\.permission\\.ACCESS_COARSE_LOCATION").findAll(text).count() == 1,
        )
        // 请求发生在 updateLocation() 里；updateLocation() 只被「更新定位」按钮 onClick 调用。
        val update = text.substringAfter("fun updateLocation(")
            .substringBefore("fun ", missingDelimiterValue = "")
        assertTrue("updateLocation 里必须有权限判断", update.contains("WeatherLocation.hasPermission"))
        assertTrue("updateLocation 里必须发起权限请求", update.contains("locationPermission.launch"))
        assertTrue(
            "「更新定位」按钮必须调 updateLocation()",
            text.contains("onClick = { updateLocation() }"),
        )
    }

    @Test
    fun locationReadHappensOnlyInsideLocateAndFetch() {
        val text = page()
        assertEquals(
            "位置读取只许一处（locateAndFetch）",
            1,
            Regex("WeatherLocation\\.current\\(").findAll(text).count(),
        )
        val locate = text.substringAfter("fun locateAndFetch(")
            .substringBefore("fun ", missingDelimiterValue = "")
        assertTrue("位置读取必须在 locateAndFetch 里", locate.contains("WeatherLocation.current("))
    }

    @Test
    fun backgroundServiceNeverLocates() {
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        assertFalse("服务（自动/定时/后台）不许定位", service.contains("WeatherLocation"))
        assertFalse(service.contains("ACCESS_COARSE_LOCATION"))
    }

    /** dsh247：最后一次操作赢 —— 当前位置模式用缓存坐标，服务也不定位。 */
    @Test
    fun deviceModeUsesStoredCoordinatesInsteadOfRelocating() {
        val text = page()
        assertTrue(
            "snapshot 的 remember key 必须含 weatherDeviceMode（否则切换模式界面不刷新）",
            text.contains("remember(options.weatherCity, options.weatherDeviceMode)"),
        )
        assertTrue("定位成功要落盘坐标", text.contains("DevicePlaceStore.save("))
        assertTrue("当前位置模式读缓存坐标", text.contains("devicePlace"))
        // 后台刷新/定时不应经过 WeatherLocation（只有 locateAndFetch 里那一处）。
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        assertTrue("服务用缓存坐标", service.contains("DevicePlaceStore.load("))
        assertFalse("服务不许定位", service.contains("WeatherLocation"))
    }
}
