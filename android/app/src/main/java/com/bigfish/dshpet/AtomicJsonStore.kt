package com.bigfish.dshpet

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 自研**原子 JSON 存储**（用户 2026-11-07 方案 B：`androidx.datastore` 拉不下来时的替换）。
 *
 * ## 为什么要它
 * 宪法要求「全面废弃 SharedPreferences」，而 DataStore 依赖在本机构建机上无法下载。
 * 方案 B 的语义要求只有两条，这里都满足：
 * 1. **一次写 = 一次提交**：整份 map 序列化成 JSON 后写 `pet.json.tmp`，`fd.sync()` 落盘，
 *    再 `ATOMIC_MOVE` 覆盖 `pet.json`。断电/进程被杀只会丢掉这次写入，**不会写出半个文件**。
 * 2. **读写不缓存**：`read()` 每次都读磁盘，调用方拿到的一定是"现在"的值（和 `pet.xml` 行为一致）。
 *
 * 零 Android 依赖（只用 `java.io`/`java.nio.file`），所以能在 JVM 单测里真跑。
 *
 * 类型只支持 [SettingsBackend] 承诺的六种：Boolean / Float / Int / Long / String / Set<String>。
 * 数字读回来一律是 `Double`（JSON 只有一种数字），`PetPreferences.Bag` 按 `Number` 解释，
 * 所以 `1.0f` → `1.0` 往返是安全的。
 */
class AtomicJsonStore(private val file: File) {

    /** 当前全部键值；文件不存在/是坏 JSON 时返回空 map（宁可回默认值，也不要崩在启动路径上）。 */
    fun read(): Map<String, Any?> {
        if (!file.isFile) return emptyMap()
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyMap()
        val root = Json.parseOrNull(text) as? JsonValue.Obj ?: return emptyMap()
        val out = LinkedHashMap<String, Any?>(root.fields.size)
        for ((key, value) in root.fields) {
            when (value) {
                is JsonValue.Str -> out[key] = value.value
                is JsonValue.Num -> out[key] = value.value
                is JsonValue.Bool -> out[key] = value.value
                is JsonValue.Arr -> {
                    // Set<String> 是唯一的数组类型；混了非字符串就当没这个键（同上：宁可丢一次写入）。
                    val items = value.items
                    if (items.all { it is JsonValue.Str }) {
                        out[key] = items.filterIsInstance<JsonValue.Str>().mapTo(LinkedHashSet()) { it.value }
                    }
                }
                else -> Unit
            }
        }
        return out
    }

    /** 整份替换（值为 null 的键 = 删除）。执行完磁盘上要么是旧全文，要么是新全文。 */
    fun write(values: Map<String, Any?>) {
        val text = Json.write(JsonValue.Obj(encode(values)))
        val dir = file.parentFile
        dir?.mkdirs()
        val tmp = File(dir, "${file.name}.tmp")
        synchronized(LOCK) {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                // fsync：不 sync 的话 rename 后仍可能只留下空文件（掉电语义）。
                runCatching { out.fd.sync() }
            }
            moveAtomically(tmp, file)
        }
    }

    private fun encode(values: Map<String, Any?>): Map<String, JsonValue> {
        val out = LinkedHashMap<String, JsonValue>(values.size)
        for ((key, value) in values) {
            when (value) {
                null -> Unit
                is Boolean -> out[key] = JsonValue.Bool(value)
                is Float -> if (value.isFinite()) out[key] = JsonValue.Num(value.toDouble())
                is Double -> if (value.isFinite()) out[key] = JsonValue.Num(value)
                is Int -> out[key] = JsonValue.Num(value.toDouble())
                is Long -> out[key] = JsonValue.Num(value.toDouble())
                is String -> out[key] = JsonValue.Str(value)
                is Set<*> -> out[key] = JsonValue.Arr(
                    value.filterIsInstance<String>().map { JsonValue.Str(it) },
                )
                else -> Unit // 不认识的类型不落盘
            }
        }
        return out
    }

    private fun moveAtomically(from: File, to: File) {
        val moved = runCatching {
            Files.move(
                from.toPath(),
                to.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess
        if (moved) return
        // 极少数文件系统不支持 ATOMIC_MOVE（部分 FUSE/网络盘）：退化成「复制 + 删临时文件」。
        // 这条路径不原子，但它只在 ATOMIC_MOVE 抛异常时走，属于兜底而不是默认。
        runCatching {
            from.copyTo(to, overwrite = true)
            from.delete()
        }
    }

    private companion object {
        /** 同一进程内多条写入路径（Service / Activity / BootReceiver）必须串行。 */
        val LOCK = Any()
    }
}