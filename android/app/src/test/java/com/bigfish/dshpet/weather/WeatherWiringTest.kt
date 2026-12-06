package com.bigfish.dshpet.weather

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 天气的接线守卫：网络只在 NetworkClient；页面有刷新/失败/隐私；城市表 100 条。 */
class WeatherWiringTest {

    private val module = findModuleRoot()
    private fun findModuleRoot(): File =
        listOf(File("src"), File("app/src"), File("android/app/src"))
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
    fun networkLivesOnlyInTheWeatherNetworkClient() {
        val weatherDir = File(module, "main/java/com/bigfish/dshpet/weather")
        assertTrue(weatherDir.isDirectory)
        val owners = weatherDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText(Charsets.UTF_8).contains("HttpsURLConnection") }
            .map { it.name }
            .toList()
        assertEquals("天气网络只允许一个文件", listOf("NetworkClient.kt"), owners)

        val clientRaw = source("main/java/com/bigfish/dshpet/weather/NetworkClient.kt")
        val client = code(clientRaw)
        assertTrue("KDoc 要写第 6 个出口/未来收敛", clientRaw.contains("第 6 个"))
        assertTrue(clientRaw.contains("api.open-meteo.com"))
        assertTrue(client.contains("HttpsURLConnection"))
        assertFalse("不引入 OkHttp", client.contains("OkHttp"))
    }

    @Test
    fun pageHasRefreshAndHumanFailureCopyAndNoDirectNetwork() {
        val page = code(source("main/java/com/bigfish/dshpet/ui/page/WeatherPage.kt"))
        assertTrue(page.contains("NetworkClient.fetch("))
        assertTrue(page.contains("weather_refresh"))
        assertTrue(page.contains("weather_privacy"))
        assertTrue(page.contains("weather_fail_network"))
        assertTrue(page.contains("weather_fail_server"))
        assertTrue(page.contains("weather_fail_data"))
        assertFalse("页面不许自己发请求", page.contains("HttpsURLConnection"))
        assertFalse("页面不许碰 Overlay", page.contains("PetOverlayService"))
    }

    /**
     * 2026-12-06 dsh241 改口径：定时播报要求"到点拉一次"，所以**服务可以调 `NetworkClient`**；
     * 但仍然：①网络实现只在 `NetworkClient.kt`（本文件不重复造）；②服务不许自己发 HTTP。
     */
    @Test
    fun serviceMayFetchWeatherButOnlyThroughTheWeatherClient() {
        val service = code(source("main/java/com/bigfish/dshpet/PetOverlayService.kt"))
        assertTrue("服务通过天气客户端取数", service.contains("NetworkClient.fetch("))
        assertTrue("取到结果必须交给统一管线", service.contains("WeatherPipeline.request("))
        assertFalse(service.contains("api.open-meteo.com"))
        assertFalse(service.contains("HttpsURLConnection"))
    }

    @Test
    fun cityTableHasOneHundredEntries() {
        val xml = source("main/res/values/weather_cities.xml")
        assertEquals("城市表先做 100 城", 100, Regex("<item>").findAll(xml).count())
        assertTrue(xml.contains("北京"))
        assertTrue(xml.contains("weather_cities"))
    }
}
