package com.bigfish.dshpet.weather

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 213 系统天气优先 + 212 网络降级的接线守卫。 */
class WeatherProbeWiringTest {

    private val module: File = listOf(File("src"), File("app/src"), File("android/app/src"))
        .map { it.absoluteFile }
        .firstOrNull { it.isDirectory }
        ?: error("找不到源码根目录")

    private fun source(relative: String): String {
        val f = File(module, relative)
        assertTrue("源文件不存在：${f.path}", f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun probeUsesTheColorOsSecureKeyAndLogsEvenWhenNull() {
        val probe = code(source("main/java/com/bigfish/dshpet/weather/WeatherProbe.kt"))
        assertTrue(probe.contains("oplus_weather_info"))
        val page = code(source("main/java/com/bigfish/dshpet/ui/page/WeatherPage.kt"))
        assertTrue(page.contains("WeatherProbe.read(context.applicationContext)"))
        assertTrue("读不到也必须留日志", page.contains("WeatherSrc"))
        assertTrue(page.contains("sys raw="))
    }

    @Test
    fun defaultIsOnlineFirstAndSystemIsTheLocalRoute() {
        val page = code(source("main/java/com/bigfish/dshpet/ui/page/WeatherPage.kt"))
        assertTrue("dsh246：默认联网优先（新键）", page.contains("options.weatherOnlineFirst"))
        assertTrue("来源要能区分", page.contains("weather_source_online"))
        // 本地路线仍然用系统天气（关掉联网时）。
        assertTrue(
            "本地路线：系统可用就显示系统天气",
            page.contains("!options.weatherOnlineFirst && WeatherProbe.isUsable(systemWeather)"),
        )
        assertTrue("联网仍走 212 网络", page.contains("NetworkClient.fetch("))
        assertFalse(
            "不许再保留旧的『系统优先无条件 return』",
            page.contains("if (WeatherProbe.isUsable(systemWeather)) {"),
        )
    }

    /**
     * 2026-12-06 dsh241 改口径：**服务可以取天气**（定时播报 = 到点拉一次、菜单点击 = 立即查），
     * 但必须满足两条：①取数顺序与页面一致（系统天气优先）；②拿到结果一律走 `WeatherPipeline`，
     * 不许自己调 `showPhrase` 或另起一套节流。
     */
    @Test
    fun serviceTakesWeatherOnlyThroughTheSharedPipeline() {
        val service = code(source("main/java/com/bigfish/dshpet/PetOverlayService.kt"))
        assertTrue("服务走统一管线（选词/节流/发起都在那里）", service.contains("WeatherPipeline.request("))
        assertTrue("系统天气优先，读不到才联网", service.contains("WeatherProbe.isUsable(sys)"))
        // 系统天气的 Secure key 只许出现在探针里，服务不直接读它。
        assertFalse(service.contains("oplus_weather_info"))
        // 也不许自己发 HTTP（网络只能在 NetworkClient.kt 里）。
        assertFalse(service.contains("HttpsURLConnection"))
        assertFalse(service.contains("OkHttp"))
    }
}
