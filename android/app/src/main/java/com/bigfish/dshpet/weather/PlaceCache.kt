package com.bigfish.dshpet.weather

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import java.io.File

/** 城市名 → 坐标的缓存条目。 */
data class PlaceEntry(
    val key: String,
    val lat: Double,
    val lon: Double,
    val displayName: String,
    val at: Long,
)

/**
 * 地点缓存（dsh246）：`files/weather/place.json`。
 *
 * 为什么不进 `pet.json`：它不是用户设置，是"同名城市不用每次 geocode"的优化；
 * 重置/换手机丢了也无所谓。最多 [MAX] 条、[MAX_AGE_MS] 内有效。
 */
object PlaceCache {

    const val MAX = 20
    const val MAX_AGE_MS = 24L * 60L * 60_000L
    private const val DIR = "weather"
    private const val FILE = "place.json"

    fun fileOf(filesDir: File): File = File(File(filesDir, DIR), FILE)

    fun load(filesDir: File): List<PlaceEntry> {
        val f = fileOf(filesDir)
        if (!f.isFile) return emptyList()
        val root = runCatching { Json.parse(f.readText()) }.getOrNull() as? JsonValue.Obj
            ?: return emptyList()
        val arr = root.field("entries") as? JsonValue.Arr ?: return emptyList()
        return arr.items.mapNotNull { node ->
            val obj = node as? JsonValue.Obj ?: return@mapNotNull null
            val key = obj.stringField("key")?.trim().orEmpty()
            if (key.isEmpty()) return@mapNotNull null
            val lat = obj.doubleField("lat", Double.NaN)
            val lon = obj.doubleField("lon", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) return@mapNotNull null
            PlaceEntry(
                key = key,
                lat = lat,
                lon = lon,
                displayName = obj.stringField("displayName").orEmpty(),
                // 用 doubleField 而不是 intField：epochMillis 超 Int.MAX，intField 会溢出。
                at = obj.doubleField("at", 0.0).toLong(),
            )
        }
    }

    /** 命中 = key 相同且未过期。 */
    fun find(filesDir: File, name: String, now: Long = System.currentTimeMillis()): PlaceEntry? {
        val key = PlaceResolver.normalize(name)
        if (key.isEmpty()) return null
        return load(filesDir).firstOrNull {
            it.key == key && now - it.at in 0..MAX_AGE_MS
        }
    }

    /** 写入/覆盖（按 key 替换，最多 [MAX] 条，旧的先淘汰）。 */
    fun put(filesDir: File, entry: PlaceEntry, now: Long = System.currentTimeMillis()) {
        val all = load(filesDir)
            .filterNot { it.key == entry.key }
            .toMutableList()
        all += entry
        val kept = all.filter { it.at in (now - MAX_AGE_MS)..now }
            .sortedByDescending { it.at }
            .take(MAX)
        write(filesDir, kept)
    }

    private fun write(filesDir: File, entries: List<PlaceEntry>) {
        val dir = File(filesDir, DIR).apply { mkdirs() }
        val text = Json.write(
            JsonValue.Obj(
                linkedMapOf(
                    "entries" to JsonValue.Arr(
                        entries.map { e ->
                            JsonValue.Obj(
                                linkedMapOf(
                                    "key" to JsonValue.Str(e.key),
                                    "lat" to JsonValue.Num(e.lat),
                                    "lon" to JsonValue.Num(e.lon),
                                    "displayName" to JsonValue.Str(e.displayName),
                                    "at" to JsonValue.Num(e.at.toDouble()),
                                ),
                            )
                        },
                    ),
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
