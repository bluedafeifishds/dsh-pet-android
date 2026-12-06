package com.bigfish.dshpet.weather

import com.bigfish.dshpet.WeatherKind
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * 天气专用网络出口（**第 6 个**：现有 SkinPackDownloader / RemoteTtsEngine / PluginStore /
 * plugin/api/Net.kt / VoicePackDownloader；未来应收敛成一个统一 NetworkClient）。
 *
 * 约束（quick-raven 2026-12-04 拍板）：
 * - **只服务天气**，不顺手重构上面 5 处；
 * - 只允许 `HttpsURLConnection` 请求固定 Open-Meteo 端点，不引入 OkHttp/Socket/第三方库；
 * - **不进 `PetOverlayService`**：天气由页面驱动，服务不需要网络。
 *
 * 超时 10s，失败重试一次；失败返回原因（网络 / 服务端 / 数据），由页面决定怎么说人话。
 */
object NetworkClient {

    private const val ENDPOINT = "https://api.open-meteo.com/v1/forecast"
    private const val TIMEOUT_MS = 10_000

    sealed class Result {
        data class Ok(val kind: WeatherKind, val temperatureC: Double?) : Result()
        data class Failed(val reason: Reason) : Result()
    }

    enum class Reason { NETWORK, SERVER, DATA }

    fun buildUrl(lat: Double, lon: Double): String =
        "$ENDPOINT?latitude=$lat&longitude=$lon" +
            "&current=weather_code,temperature_2m&timezone=auto&forecast_days=1"

    fun fetch(lat: Double, lon: Double): Result {
        val url = buildUrl(lat, lon)
        var last = Reason.NETWORK
        for (attempt in 0..1) {
            var conn: HttpsURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpsURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    last = Reason.SERVER
                    continue
                }
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val parsed = parseResponse(text)
                if (parsed != null) return parsed
                last = Reason.DATA
            } catch (_: Exception) {
                last = Reason.NETWORK
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        return Result.Failed(last)
    }

    /**
     * 解析 Open-Meteo 的 `current` 字段；纯函数便于单测。
     * 只读 `weather_code` / `temperature_2m`，不保留原始响应。
     */
    fun parseResponse(text: String): Result? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val current = root.optJSONObject("current") ?: return null
        val code = current.optInt("weather_code", -1)
        val kind = kindFor(code) ?: return null
        val temperature = if (current.has("temperature_2m")) {
            current.optDouble("temperature_2m", Double.NaN).takeIf { it.isFinite() }
        } else {
            null
        }
        return Result.Ok(kind, temperature)
    }

    /** WMO weather code → 现有 5 类；未知返回 null（不覆盖旧值）。 */
    fun kindFor(code: Int): WeatherKind? = when (code) {
        0 -> WeatherKind.CLEAR
        1, 2, 3, 45, 48 -> WeatherKind.CLOUDY
        in 51..57, in 61..67, in 80..82 -> WeatherKind.RAIN
        in 71..77, in 85..86 -> WeatherKind.SNOW
        in 95..99 -> WeatherKind.THUNDER
        else -> null
    }

    // ---- dsh246：geocoding（第二个出口，同文件、同约束） --------------------

    /** 城市名 → 坐标的解析结果（只用于天气查询与显示名）。 */
    data class Geocode(val lat: Double, val lon: Double, val name: String)

    private const val GEOCODE_ENDPOINT = "https://geocoding-api.open-meteo.com/v1/search"

    fun buildGeocodeUrl(name: String): String =
        "$GEOCODE_ENDPOINT?name=${java.net.URLEncoder.encode(name, "UTF-8")}" +
            "&count=1&language=zh&format=json"

    /**
     * 查城市坐标：失败返回 null（城市查不到 ≠ 天气查不到，调用方要给不同提示）。
     *
     * 与 [fetch] 同一套约束：固定端点、10s 超时、HttpsURLConnection、重试一次、不引第三方库。
     */
    fun fetchGeocode(name: String): Geocode? {
        val url = buildGeocodeUrl(name)
        for (attempt in 0..1) {
            var conn: HttpsURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpsURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode !in 200..299) continue
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                return parseGeocode(text)
            } catch (_: Exception) {
                // 网络失败也重试一次；仍失败返回 null。
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        return null
    }

    /** 解析 geocoding 响应；纯函数便于单测（空结果/坏数据都返回 null）。
     *
     * ⚠️ 用项目自带 [com.bigfish.dshpet.pool.Json] 而不是 `org.json`：JVM 单测里
     * `org.json` 是 Android stub，调用会抛 `Stub!`（runCatching 会把它吞成 null，
     * 测试就永远测不到解析逻辑）。
     */
    fun parseGeocode(text: String): Geocode? {
        val root = runCatching { com.bigfish.dshpet.pool.Json.parse(text) }.getOrNull()
            as? com.bigfish.dshpet.pool.JsonValue.Obj ?: return null
        val results = root.field("results") as? com.bigfish.dshpet.pool.JsonValue.Arr ?: return null
        val first = results.items.firstOrNull() as? com.bigfish.dshpet.pool.JsonValue.Obj
            ?: return null
        val lat = first.doubleField("latitude", Double.NaN)
        val lon = first.doubleField("longitude", Double.NaN)
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return Geocode(lat, lon, first.stringField("name").orEmpty().trim())
    }
}
