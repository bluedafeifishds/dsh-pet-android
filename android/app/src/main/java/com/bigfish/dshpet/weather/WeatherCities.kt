package com.bigfish.dshpet.weather

import android.content.Context
import com.bigfish.dshpet.R

/**
 * 天气城市表（100 城；`R.array.weather_cities`）。
 *
 * **这是数据，不是架构**：加城市只改 `res/values/weather_cities.xml`，不改代码结构；
 * 不在这里做 geocode、不读定位。
 *
 * 坐标是城市中心点近似值，来源为公开的中国行政区划数据（`88250/city-geo`，入库前抽查），
 * 只用于向 Open-Meteo 传经纬度；不包含任何设备信息。
 */
data class WeatherCity(val id: String, val name: String, val lat: Double, val lon: Double)

object WeatherCities {

    fun load(context: Context): List<WeatherCity> =
        parse(context.resources.getStringArray(R.array.weather_cities))

    /** 纯解析，便于单测；坏行跳过，不让一条数据把整张表弄崩。 */
    fun parse(lines: Array<out String>): List<WeatherCity> {
        val out = ArrayList<WeatherCity>(lines.size)
        for (line in lines) {
            val parts = line.split('|')
            if (parts.size != 4) continue
            val id = parts[0].trim()
            val name = parts[1].trim()
            val lat = parts[2].trim().toDoubleOrNull() ?: continue
            val lon = parts[3].trim().toDoubleOrNull() ?: continue
            if (id.isEmpty() || name.isEmpty()) continue
            if (!lat.isFinite() || lat !in -90.0..90.0) continue
            if (!lon.isFinite() || lon !in -180.0..180.0) continue
            out += WeatherCity(id, name, lat, lon)
        }
        return out
    }

    fun find(cities: List<WeatherCity>, id: String): WeatherCity? =
        cities.firstOrNull { it.id == id }
}
