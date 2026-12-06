package com.bigfish.dshpet.weather

import com.bigfish.dshpet.WeatherKind
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.intField
import com.bigfish.dshpet.pool.stringField
import java.io.File

/** 一次成功联网天气（手动天气不写这个文件）。 */
data class WeatherSnapshot(
    val cityId: String,
    val kind: WeatherKind,
    val temperatureC: Double?,
    val fetchedAt: Long,
)

/**
 * 联网天气的本地缓存：`files/weather.json`，30 分钟 TTL。
 *
 * 约定：
 * - 失败**不覆盖**上次成功值；
 * - 只缓存当前城市的成功结果（换城市立即失效）；
 * - 手动天气永远不写这里（离线语义）。
 */
object WeatherCache {

    const val TTL_MS = 30L * 60L * 1000L
    private const val FILE = "weather.json"

    fun fileOf(filesDir: File): File = File(filesDir, FILE)

    fun load(filesDir: File, cityId: String): WeatherSnapshot? {
        val f = fileOf(filesDir)
        if (!f.isFile) return null
        val snap = runCatching { parse(f.readText()) }.getOrNull() ?: return null
        return snap.takeIf { it.cityId == cityId }
    }

    fun parse(text: String): WeatherSnapshot? {
        val root = runCatching { Json.parse(text) }.getOrNull() as? JsonValue.Obj ?: return null
        val cityId = root.stringField("cityId")?.trim().orEmpty()
        if (cityId.isEmpty()) return null
        val kind = WeatherKind.fromKey(root.stringField("kind"))
        // dsh264：毫秒时间戳超过 Int 范围（1.79e12）⇒ 必须用 doubleField，否则截断成 32 位后
        // 变成"57 年前"，UI 显示「更新于 498445 小时前」且缓存永远 stale、每次进页都重查。
        val fetchedAt = root.doubleField("fetchedAt", 0.0).toLong()
        if (fetchedAt <= 0L) return null
        val temp = if (root.field("temperatureC") is JsonValue.Null) {
            null
        } else {
            root.doubleField("temperatureC", Double.NaN).takeIf { it.isFinite() }
        }
        return WeatherSnapshot(cityId, kind, temp, fetchedAt)
    }

    fun save(filesDir: File, snapshot: WeatherSnapshot) {
        val dir = filesDir.apply { mkdirs() }
        val target = File(dir, FILE)
        val part = File(dir, "$FILE.part")
        part.writeText(toJson(snapshot))
        if (!part.renameTo(target)) {
            part.delete()
            target.writeText(toJson(snapshot))
        }
    }

    fun isStale(snapshot: WeatherSnapshot, nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - snapshot.fetchedAt >= TTL_MS

    private fun toJson(snapshot: WeatherSnapshot): String = Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "schema" to JsonValue.Num(1.0),
                "cityId" to JsonValue.Str(snapshot.cityId),
                "kind" to JsonValue.Str(snapshot.kind.key),
                "temperatureC" to (snapshot.temperatureC?.let { JsonValue.Num(it) } ?: JsonValue.Null),
                "fetchedAt" to JsonValue.Num(snapshot.fetchedAt.toDouble()),
            ),
        ),
    )
}
