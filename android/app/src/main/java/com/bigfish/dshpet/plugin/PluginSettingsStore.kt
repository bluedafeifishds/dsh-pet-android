package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.skin.SkinManifest
import java.io.File

/**
 * 每个插件的**设置值**存储（`filesDir/plugins/settings/<pluginId>.json`）。
 *
 * ## 为什么单独一个文件，不塞进 `plugins.json`
 *
 * `plugins.json` 是**登记表**：读坏一行 `fromJson` 返回 null ⇒ 那个插件从列表里消失
 * （`read()` 的 `runCatching{}.getOrDefault(State())` 更狠：整张表回到"一个插件都没有"）。
 * 设置值是用户手填的数据，**不该有让登记表消失的能力**。分文件后：坏掉的只是那一个插件的设置
 * （读出来当空值，插件拿到 `default`），登记表照样在。
 *
 * ## 原子写（**注意：不是严格原子**）
 *
 * tmp + rename（与 [PluginRegistry] 同一套写法）。要说实话：
 * - 先 `delete()` 旧文件、再 `renameTo()`。**中间有一刻文件是不存在的** —— 那一刻被杀/断电，
 *   这个插件的设置就**整个丢了**（不会留下半个坏文件，因为坏文件路径是写 tmp 的那一步）。
 * - 为什么先删：`File.renameTo` 在"目标已存在"时行为平台相关，先删是为了确定性。
 *   这是跟着既有惯例（`PluginRegistry.write`）走的，不是本文件的发明。
 * - 真要严格原子：用 `android.util.AtomicFile`，或依赖 POSIX 的 `rename` 覆盖语义
 *   （Kotlin/JVM 的 `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)`，minSdk 30 可用）。
 *   本批不做；读到这段的人别把"原子写"当"断电安全"。
 *
 * ## id 校验
 *
 * 文件名直接由 id 拼出来 ⇒ 复用 [SkinManifest.isSafeId] 同族规则（防 `../` 穿越）。
 * 非法 id **不读不写**，直接当"没有设置"。
 *
 * ## ⚠️ 明文
 *
 * `secret` 也是明文落盘。宿主**不承诺加密**，界面上写的是「只保存在本应用里」——
 * 不写"不会上传"（插件有网络权限，它自己可能传走；宿主不替插件担保）。
 */
class PluginSettingsStore(private val filesDir: File) {

    private val root: File get() = File(filesDir, "plugins/settings")

    fun fileFor(pluginId: String): File = File(root, "$pluginId.json")

    /**
     * 读一个插件的设置值。
     *
     * - 文件不存在 / 坏的 id / 读盘失败 / 超过 [PluginSettingsSpec.MAX_FILE_BYTES] ⇒ 空表（不抛）；
     * - **只返回字符串键值**：非字符串的值直接忽略（写坏的文件不该把界面搞崩）。
     */
    fun read(pluginId: String): Map<String, String> {
        if (!SkinManifest.isSafeId(pluginId)) return emptyMap()
        val file = fileFor(pluginId)
        if (!file.isFile) return emptyMap()
        if (file.length() > PluginSettingsSpec.MAX_FILE_BYTES) return emptyMap()
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyMap()
        val root = Json.parseOrNull(text) as? JsonValue.Obj ?: return emptyMap()
        // 文件形状：{"version":1,"values":{...}}。读不到 `values` ⇒ 空表（老/坏文件都不崩）。
        val values = root.field("values") as? JsonValue.Obj ?: return emptyMap()
        return values.fields.mapNotNull { (key, value) -> (value as? JsonValue.Str)?.let { key to it.value } }.toMap()
    }

    /**
     * 写一个插件的设置值（整表覆盖）。
     *
     * @param values 只包含**声明过的 key**（调用方按 `settings` 过滤；多余的键不落盘）。
     * @return 失败原因（给用户看的中文）；null = 写成功。
     */
    fun write(pluginId: String, values: Map<String, String>): String? {
        if (!SkinManifest.isSafeId(pluginId)) return "插件标识不合法，无法保存"
        // 文件形状与设计稿一致：`{"version":1,"values":{...}}`（版本号留给将来迁移）。
        val body = Json.write(
            JsonValue.Obj(
                linkedMapOf(
                    "version" to JsonValue.Num(VERSION.toDouble()),
                    "values" to JsonValue.Obj(values.mapValues { JsonValue.Str(it.value) }),
                ),
            ),
        )
        if (body.toByteArray(Charsets.UTF_8).size > PluginSettingsSpec.MAX_FILE_BYTES) {
            return "设置太大：单个插件最多 ${PluginSettingsSpec.MAX_FILE_BYTES / 1024} KB"
        }
        val ok = runCatching {
            root.mkdirs()
            val file = fileFor(pluginId)
            val tmp = File(root, "$pluginId.json.tmp")
            tmp.writeText(body, Charsets.UTF_8)
            if (file.exists() && !file.delete()) error("cannot replace")
            if (!tmp.renameTo(file)) error("rename failed")
        }.isSuccess
        return if (ok) null else "设置保存失败，请重试"
    }

    /** 插件卸载时删掉它的设置（删不掉也不算错：孤儿文件不影响任何功能）。 */
    fun delete(pluginId: String) {
        if (!SkinManifest.isSafeId(pluginId)) return
        runCatching { fileFor(pluginId).delete() }
    }

    private companion object {
        /** 文件格式版本（迁移时读它分支；现在只有 1）。 */
        const val VERSION = 1
    }
}
