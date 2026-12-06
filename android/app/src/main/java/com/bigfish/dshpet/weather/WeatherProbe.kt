package com.bigfish.dshpet.weather

import android.content.Context
import android.provider.Settings

/**
 * ColorOS/OPPO 系统天气的**只读**探针（v1）。
 *
 * 这个 key 是厂商自定义的，**其他 ROM 没有**；第三方 app 调用 `Settings.Secure.getString`
 * 很常见会拿到 `null` 而不是抛异常 —— 读不到是正常分支，不是崩溃。
 *
 * 格式（GT2 实测）：
 * `时::分::天气文字::温度单位::城市码::城市名::城市名::温度::null::null::false`
 * 字段可能为空/不足；[parse] 按位置取、缺字段给默认，**不抛异常**。
 *
 * **时:分 是手机自带天气的“更新时间”，不是实时刷新**（实测曾读到 88 分钟前的数据）；
 * 页面必须显示这个时间，文案里不要承诺“实时”。
 */
object WeatherProbe {

    /** ColorOS 系统天气；其他 ROM 读不到是预期路径。 */
    const val KEY = "oplus_weather_info"

    data class SystemWeather(
        val hour: Int,
        val minute: Int,
        val text: String,
        val unit: String,
        val cityCode: String,
        val city: String,
        val temperatureC: Double?,
    )

    /** 读一次原始值；不在这里打日志（由调用方打 raw/len，避免重复）。 */
    fun read(context: Context): String? =
        runCatching { Settings.Secure.getString(context.contentResolver, KEY) }.getOrNull()

    /**
     * 解析 `::` 分隔的厂商串；空值/字段不足给默认，不抛。
     *
     * @return `null` 只表示“没有原始值”；字段不足仍返回对象（text 可能为空），
     *         UI 用 [isUsable] 决定是否显示“读不到”。
     */
    fun parse(raw: String?): SystemWeather? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split("::")
        fun at(i: Int): String = parts.getOrNull(i)?.trim().orEmpty()
        val hour = at(0).toIntOrNull()?.coerceIn(0, 23) ?: 0
        val minute = at(1).toIntOrNull()?.coerceIn(0, 59) ?: 0
        val text = at(2)
        val unit = at(3).ifBlank { "℃" }
        val cityCode = at(4)
        val city = at(5).ifBlank { at(6) }
        val temp = at(7).toDoubleOrNull()?.takeIf { it.isFinite() }
        return SystemWeather(hour, minute, text, unit, cityCode, city, temp)
    }

    /** 有天气文字才算可用；空/字段不足走“读不到”分支。 */
    fun isUsable(weather: SystemWeather?): Boolean = weather?.text?.isNotBlank() == true

    /**
     * 人话展示：`多云 8℃ · 连州市 · 15:02`；缺温度/城市时省略对应段。
     * 纯函数，便于单测锁定格式。
     */
    fun display(weather: SystemWeather): String {
        val temp = weather.temperatureC?.let { formatTemp(it) + weather.unit }.orEmpty()
        val head = listOf(weather.text, temp).filter { it.isNotBlank() }.joinToString(" ")
        val clock = "%02d:%02d".format(weather.hour, weather.minute)
        return listOf(head, weather.city, clock).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun formatTemp(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
}
