package com.bigfish.dshpet.weather

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import java.io.File

/** 一次定位结果（只在本机、只用于天气请求）。 */
data class DevicePlace(
    val lat: Double,
    val lon: Double,
    val name: String,
    val at: Long,
)

/**
 * dsh247：**"当前位置"模式的坐标缓存**：`files/weather/device.json`。
 *
 * 为什么必须缓存：用户拍板「重开页面 / 定时播报都按当前位置」，但
 * **⛔ 不许每次重新定位**（否则每开天气页都弹权限）。所以只有点「更新定位」时才定位，
 * 成功后把坐标存这里；之后页面/服务都用它发请求。
 *
 * 与 [PlaceCache] 分开：那个是"城市名→坐标"的 geocode 缓存，这个是"我的位置"。
 */
object DevicePlaceStore {

    /** 天气缓存里给"当前位置"用的 cityId（与真实城市 id 区分）。 */
    const val CITY_ID = "device"

    private const val DIR = "weather"
    private const val FILE = "device.json"

    fun fileOf(filesDir: File): File = File(File(filesDir, DIR), FILE)

    fun load(filesDir: File): DevicePlace? {
        val f = fileOf(filesDir)
        if (!f.isFile) return null
        val root = runCatching { Json.parse(f.readText()) }.getOrNull() as? JsonValue.Obj
            ?: return null
        val rootLat = root.doubleField("lat", Double.NaN)
        val rootLon = root.doubleField("lon", Double.NaN)
        if (!rootLat.isFinite() || !rootLon.isFinite()) return null
        if (rootLat !in -90.0..90.0 || rootLon !in -180.0..180.0) return null
        return DevicePlace(
            lat = rootLat,
            lon = rootLon,
            name = root.stringField("name").orEmpty(),
            at = root.doubleField("at", 0.0).toLong(),
        )
    }

    fun save(filesDir: File, place: DevicePlace) {
        val dir = File(filesDir, DIR).apply { mkdirs() }
        val text = Json.write(
            JsonValue.Obj(
                linkedMapOf(
                    "lat" to JsonValue.Num(place.lat),
                    "lon" to JsonValue.Num(place.lon),
                    "name" to JsonValue.Str(place.name),
                    "at" to JsonValue.Num(place.at.toDouble()),
                ),
            ),
        )
        val target = File(dir, FILE)
        val part = File(dir, "$FILE.part")
        part.writeText(text)
        if (!part.renameTo(target)) {
            part.delete()
            target.writeText(text)
        }
    }
}
