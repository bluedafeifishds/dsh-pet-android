package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.boolField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 一条**已安装**插件记录。
 *
 * 与 [PluginManifest] 的分工：manifest 是"包里怎么写的"（作者声明，只读），
 * 这条是"装进来之后是什么状态"（机器状态，可改）：`enabled`（启用）、
 * `granted`（用户**逐项授权**过的权限，可能少于 manifest 要的）、[installedAt]、[bytes]、[integrity]。
 *
 * ## 为什么 `granted` 与 manifest 的 `permissions` 分开存
 *
 * 用户口径是「不授权则插件无法调用那个权限」。所以"插件想要"和"用户给了"是两份数据：
 * - `permissions` = 它想要的（来自 manifest，重装会变）；
 * - `granted` = 用户给的（**重装不清空**，但只在 `permissions` 里还有的项才保留 ——
 *   新版插件不再要某个权限时，那个授权就该自动失效，否则下次它又要就"白送"了）。
 */
data class PluginRecord(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val entryClass: String,
    val capabilities: List<String>,
    val permissions: List<String>,
    /** 权限 → 插件作者写的用途（可选；详情页展示，缺省显示"作者没有说明用途"）。 */
    val reasons: Map<String, String> = emptyMap(),
    /** 作者与简介（详情页显示；插件作者自己写的，**只当展示，不能当依据**）。 */
    val author: String = "",
    val description: String = "",
    val granted: Set<String> = emptySet(),
    val enabled: Boolean = false,
    val installedAt: Long = 0L,
    /** dex 目录的绝对路径（插件代码装在哪）。 */
    val dexPath: String = "",
    /** 装进来占了多少字节（dex + 资源），列表展示用。 */
    val bytes: Long = 0L,
    /** zip 的 sha256，用来判"同一版本但内容不同"。 */
    val integrity: String? = null,
    /**
     * 这个插件在 manifest 里声明了**几个设置项**（`settings.size`）。
     *
     * 为什么记在登记表里而不是每次回读 manifest：包里的 `manifest.json` 在安装后被删/被清理，
     * 而「插件设置」页要在**不加载插件代码**的前提下决定"这行要不要画、副标题写哪一句"。
     * 它是**声明数**，不是已填数 —— 值在 `PluginSettingsStore` 里，两件事不许混。
     *
     * 老 `plugins.json` 没有这个键 ⇒ 读出 0（"没有可调整的选项"），不会因此判坏整条记录。
     */
    val settingsCount: Int = 0,
) {

    fun toJson(): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "id" to JsonValue.Str(id),
            "name" to JsonValue.Str(name),
            "version" to JsonValue.Str(version),
            "versionCode" to JsonValue.Num(versionCode.toDouble()),
            "entryClass" to JsonValue.Str(entryClass),
            "capabilities" to JsonValue.Arr(capabilities.map { JsonValue.Str(it) }),
            "permissions" to JsonValue.Arr(permissions.map { JsonValue.Str(it) }),
            "reasons" to JsonValue.Obj(reasons.mapValues { JsonValue.Str(it.value) }),
            "author" to JsonValue.Str(author),
            "description" to JsonValue.Str(description),
            "granted" to JsonValue.Arr(granted.sorted().map { JsonValue.Str(it) }),
            "enabled" to JsonValue.Bool(enabled),
            "installedAt" to JsonValue.Num(installedAt.toDouble()),
            "dexPath" to JsonValue.Str(dexPath),
            "bytes" to JsonValue.Num(bytes.toDouble()),
            "integrity" to (integrity?.let { JsonValue.Str(it) } ?: JsonValue.Null),
            "settingsCount" to JsonValue.Num(settingsCount.toDouble()),
        ),
    )

    companion object {
        fun fromJson(node: JsonValue): PluginRecord? {
            val obj = node as? JsonValue.Obj ?: return null
            val id = obj.stringField("id")?.trim().orEmpty()
            if (id.isEmpty()) return null
            return PluginRecord(
                id = id,
                name = obj.stringField("name").orEmpty(),
                version = obj.stringField("version").orEmpty(),
                versionCode = (obj.field("versionCode") as? JsonValue.Num)?.value?.toInt() ?: 0,
                entryClass = obj.stringField("entryClass").orEmpty(),
                capabilities = obj.strList("capabilities"),
                permissions = obj.strList("permissions"),
                reasons = (obj.field("reasons") as? JsonValue.Obj)?.fields
                    ?.mapNotNull { (k, v) -> (v as? JsonValue.Str)?.let { k to it.value } }
                    ?.toMap()
                    .orEmpty(),
                author = obj.stringField("author").orEmpty(),
                description = obj.stringField("description").orEmpty(),
                granted = obj.strList("granted").toSet(),
                enabled = obj.boolField("enabled", false),
                installedAt = (obj.field("installedAt") as? JsonValue.Num)?.value?.toLong() ?: 0L,
                dexPath = obj.stringField("dexPath").orEmpty(),
                bytes = (obj.field("bytes") as? JsonValue.Num)?.value?.toLong() ?: 0L,
                integrity = obj.stringField("integrity"),
                // 老 plugins.json 没有这键 ⇒ 0（不判坏记录：缺一个可选字段不等于这条坏了）。
                settingsCount = (obj.field("settingsCount") as? JsonValue.Num)?.value?.toInt() ?: 0,
            )
        }

        private fun JsonValue.Obj.strList(key: String): List<String> =
            (field(key) as? JsonValue.Arr)?.items
                ?.mapNotNull { (it as? JsonValue.Str)?.value?.trim()?.takeUnless(String::isEmpty) }
                .orEmpty()
    }
}

/**
 * 插件登记表（`filesDir/plugins/plugins.json`）。
 *
 * 与 [com.bigfish.dshpet.skin.SkinRegistry] 同一套口径：
 * - **原子写**（tmp + rename），坏文件不会让 App 起不来，只是回到"没有插件"；
 * - **自愈**：dex 目录不在了（被清理/换机恢复）⇒ 条目直接消失，否则点"启用"会崩；
 * - **纯 JVM**（只碰 [File] 与 [Json]）⇒ 能在单测里跑真文件。
 */
class PluginRegistry(private val filesDir: File) {

    data class State(val entries: List<PluginRecord> = emptyList()) {
        fun find(id: String?): PluginRecord? = entries.firstOrNull { it.id == id }
        val installed: List<PluginRecord> get() = entries
    }

    private val root: File get() = File(filesDir, "plugins")
    private val file: File get() = File(root, FILE)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun dexDir(id: String): File = File(root, "libs/$id")

    /**
     * 根目录（`{filesDir}/plugins` 的上一级）。
     *
     * 只给 [PluginSettingsStore] 用：设置值和登记表必须在同一个 `filesDir` 下，
     * 否则卸载/重装时两处会对不上。别拿它去存第三种东西。
     */
    fun filesDir(): File = filesDir

    fun load(): State {
        val loaded = if (file.isFile) {
            runCatching { read(file.readText(Charsets.UTF_8)) }.getOrDefault(State())
        } else {
            State()
        }
        // 自愈：代码不在了的条目没有意义（启用它必然加载失败），直接从列表里去掉。
        val healed = loaded.copy(entries = loaded.entries.filter { dexDir(it.id).isDirectory })
        _state.value = healed
        return healed
    }

    fun current(): State = _state.value

    fun upsert(record: PluginRecord): State =
        write(_state.value.copy(entries = (_state.value.entries.filterNot { it.id == record.id } + record).sortedBy { it.name }))

    fun remove(id: String): State =
        write(_state.value.copy(entries = _state.value.entries.filterNot { it.id == id }))

    /** 启用/停用。**停用不改 `granted`** —— 用户授权是用户给过的，停用不等于收回。 */
    fun setEnabled(id: String, enabled: Boolean): State =
        write(
            _state.value.copy(
                entries = _state.value.entries.map { if (it.id == id) it.copy(enabled = enabled) else it },
            ),
        )

    /** 逐项授权/撤销（"一键秒切断"就是撤销 + 门面立刻查不到）。 */
    fun setGranted(id: String, permission: String, granted: Boolean): State =
        write(
            _state.value.copy(
                entries = _state.value.entries.map {
                    if (it.id != id) it else {
                        it.copy(granted = if (granted) it.granted + permission else it.granted - permission)
                    }
                },
            ),
        )

    /** 仅测试用：整体替换。 */
    fun replaceForTest(state: State): State = write(state)

    private fun write(next: State): State {
        _state.value = next
        runCatching {
            root.mkdirs()
            val tmp = File(root, "$FILE.tmp")
            tmp.writeText(toJson(next), Charsets.UTF_8)
            if (file.exists() && !file.delete()) error("cannot replace $FILE")
            if (!tmp.renameTo(file)) error("rename failed")
        }
        return next
    }

    private fun toJson(state: State): String = Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num(1.0),
                "entries" to JsonValue.Arr(state.entries.map { it.toJson() }),
            ),
        ),
    )

    private fun read(text: String): State {
        val node = Json.parseOrNull(text) ?: return State()
        val entries = node.arrayField("entries").mapNotNull { PluginRecord.fromJson(it) }
        return State(entries)
    }

    private companion object {
        const val FILE = "plugins.json"
    }
}
