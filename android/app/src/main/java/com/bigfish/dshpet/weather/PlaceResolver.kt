package com.bigfish.dshpet.weather

/** 解析出来的地点（天气查询只用 [lat]/[lon]，[displayName] 纯显示）。 */
data class Place(
    val lat: Double,
    val lon: Double,
    val displayName: String,
    val source: Source,
) {
    enum class Source { TABLE, GEOCODE }
}

/**
 * 城市名匹配（dsh246，三级：内置表 → geocoding → 手选）。
 *
 * 纯函数（geocode 用回调注入），JVM 单测可钉：
 * - 「连州市」→ 去掉「市/县/区」后缀后命中内置表；
 * - 内置表不中才调 geocode；
 * - 都查不到返回 null（**城市查不到 ≠ 天气查不到**，调用方要给不同提示）。
 */
object PlaceResolver {

    /** 行政后缀：只去一层，且允许「自治县」/「自治州」这类复合后缀。 */
    private val SUFFIXES = listOf("自治县", "自治州", "自治旗", "市辖区", "新区", "县", "区", "市", "旗")

    /** 规范化：去空白 + 去一层行政后缀。 */
    fun normalize(name: String): String {
        var value = name.trim().replace(" ", "").replace("\u00A0", "")
        for (suffix in SUFFIXES) {
            if (value.length > suffix.length && value.endsWith(suffix)) {
                value = value.removeSuffix(suffix)
                break
            }
        }
        return value
    }

    /**
     * 从内置城市表里找：精确 → 规范化后相等 → 规范化后互相包含。
     *
     * 包含匹配是最后兜底（「连州」↔「连州市」已在规范化命中；这里管「北京朝阳」这类别名）。
     */
    fun fromTable(cities: List<WeatherCity>, name: String): Place? {
        val raw = name.trim()
        if (raw.isEmpty()) return null
        cities.firstOrNull { it.name == raw }?.let { return it.toPlace() }
        val norm = normalize(raw)
        if (norm.isEmpty()) return null
        cities.firstOrNull { normalize(it.name) == norm }?.let { return it.toPlace() }
        return cities.firstOrNull { normalize(it.name).contains(norm) || norm.contains(normalize(it.name)) }
            ?.toPlace()
    }

    /**
     * 解析地点：内置表 → geocode 回调 → null（调用方转手选）。
     *
     * @param geocode 返回 null = 查不到/网络失败；实现方必须**区分异常原因**给 UI。
     */
    fun resolve(
        name: String,
        cities: List<WeatherCity>,
        geocode: (String) -> NetworkClient.Geocode?,
    ): Place? {
        fromTable(cities, name)?.let { return it }
        val hit = geocode(name) ?: return null
        return Place(
            lat = hit.lat,
            lon = hit.lon,
            displayName = hit.name.ifBlank { name },
            source = Place.Source.GEOCODE,
        )
    }

    private fun WeatherCity.toPlace() = Place(
        lat = lat,
        lon = lon,
        displayName = name,
        source = Place.Source.TABLE,
    )
}
