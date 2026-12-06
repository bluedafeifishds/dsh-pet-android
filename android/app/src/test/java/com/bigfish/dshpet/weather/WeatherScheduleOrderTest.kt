package com.bigfish.dshpet.weather

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh242 P0 守卫：**`PetOverlayService.onCreate` 里的生命周期顺序**。
 *
 * 2026-12-06 真机：点「启动」必崩 —— `scheduleWeatherNext()` 在 `preferences` 赋值之前被调用，
 * 直接 `UninitializedPropertyAccessException: lateinit property preferences has not been initialized`，
 * 宠物完全起不来（19 条 FATAL）。
 *
 * 为什么单测抓不到：`preferences` 是 `lateinit` + Android 生命周期，JVM 单测里 `onCreate` 那行
 * 根本不会执行。所以只能做**源码顺序断言**（按行号比较）。
 *
 * ⛔ 不许改成 `::preferences.isInitialized` 静默跳过 —— 那样定时器永远不启动且没有日志，
 * 比崩溃更难查（用户口径）。
 */
class WeatherScheduleOrderTest {

    private fun findModuleRoot(): File {
        val candidates = listOf(
            File("app/src"),
            File("src"),
            File("android/app/src"),
        )
        return candidates.map { it.absoluteFile }.firstOrNull { it.isDirectory }
            ?: error("找不到源码根目录（cwd=${File(".").absolutePath}）")
    }

    private fun source(relative: String): String {
        val file = File(findModuleRoot(), relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    /** 去注释，避免注释里的 `preferences`/`scheduleWeatherNext` 干扰顺序判断。 */
    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun schedulerStartsOnlyAfterPreferencesIsInitialized() {
        val service = code(source("main/java/com/bigfish/dshpet/PetOverlayService.kt"))
        val onCreate = service.substringAfter("override fun onCreate(")
            .substringBefore("override fun ")

        val assign = onCreate.indexOf("preferences = PetPreferences(")
        val call = onCreate.indexOf("scheduleWeatherNext()")

        assertTrue("onCreate 里必须给 preferences 赋值（否则服务整个不可用）", assign >= 0)
        assertTrue(
            "onCreate 里必须启动天气定时器（否则定时播报永远不生效）",
            call >= 0,
        )
        assertTrue(
            "scheduleWeatherNext() 必须在 preferences 赋值**之后**" +
                "（dsh241 P0：在赋值前调用 ⇒ lateinit 崩溃，点启动必退）",
            call > assign,
        )
        assertTrue(
            "onCreate 里第一次出现 preferences 只能是赋值本身（引用即崩）",
            onCreate.indexOf("preferences") == assign,
        )
    }

    @Test
    fun schedulerIsNotSilentlySkippedThroughAnInitializedCheck() {
        val service = code(source("main/java/com/bigfish/dshpet/PetOverlayService.kt"))
        assertTrue(
            "不许对 preferences 做 isInitialized 判断静默跳过（定时器会永远不启动且无日志）",
            !service.contains("::preferences.isInitialized"),
        )
    }
}
