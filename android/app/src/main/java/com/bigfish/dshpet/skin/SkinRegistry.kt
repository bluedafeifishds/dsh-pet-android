package com.bigfish.dshpet.skin

import com.bigfish.dshpet.assets.pipeline.AssetLayout
import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.arrayField
import com.bigfish.dshpet.pool.boolField
import com.bigfish.dshpet.pool.doubleField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 一条**已安装**的形象记录。
 *
 * 与 [SkinManifest] 的区别：manifest 是"包里怎么写的"，这个是"装进来之后是什么状态"。
 * 多出来的全是机器状态——`enabled`（是否出现在可选列表）、[installedAt]、`bytes/fileCount`（列表展示用）。
 */
data class SkinEntry(
    val id: String,
    val name: String,
    val version: String,
    val enabled: Boolean = true,
    val bytes: Long = 0L,
    val fileCount: Int = 0,
    val installedAt: Long = 0L,
    val integrity: String? = null,
    val facing: String = SkinManifest.FACING_RIGHT,
    val bodyBox: SkinBox? = null,
    val headBox: SkinBox? = null,
    val canvas: SkinCanvas? = null,
    /** dsh149：包里声明的推荐音色（用户没手动绑定时用它）。 */
    val voiceId: String? = null,
) {

    fun toJson(): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>(
            "id" to JsonValue.Str(id),
            "name" to JsonValue.Str(name),
            "version" to JsonValue.Str(version),
            "enabled" to JsonValue.Bool(enabled),
            "bytes" to JsonValue.Num(bytes.toDouble()),
            "fileCount" to JsonValue.Num(fileCount.toDouble()),
            "installedAt" to JsonValue.Num(installedAt.toDouble()),
            "facing" to JsonValue.Str(facing),
        )
        integrity?.let { fields["integrity"] = JsonValue.Str(it) }
        voiceId?.let { fields["voiceId"] = JsonValue.Str(it) }
        bodyBox?.let { fields["body_box"] = it.toJson() }
        headBox?.let { fields["head_box"] = it.toJson() }
        canvas?.let {
            fields["canvas"] = JsonValue.Arr(
                listOf(JsonValue.Num(it.width.toDouble()), JsonValue.Num(it.height.toDouble())),
            )
        }
        return JsonValue.Obj(fields)
    }

    companion object {
        fun fromJson(node: JsonValue): SkinEntry? {
            val id = node.stringField("id")?.takeIf { SkinManifest.isSafeId(it) } ?: return null
            val version = node.stringField("version") ?: return null
            return SkinEntry(
                id = id,
                name = node.stringField("name") ?: id,
                version = version,
                enabled = node.boolField("enabled", true),
                bytes = node.doubleField("bytes", 0.0).toLong(),
                fileCount = node.doubleField("fileCount", 0.0).toInt(),
                installedAt = node.doubleField("installedAt", 0.0).toLong(),
                integrity = node.stringField("integrity")?.takeUnless { it.isEmpty() },
                facing = node.stringField("facing") ?: SkinManifest.FACING_RIGHT,
                bodyBox = boxOf(node.field("body_box")),
                headBox = boxOf(node.field("head_box")),
                canvas = run {
                    val nums = node.arrayField("canvas").mapNotNull { (it as? JsonValue.Num)?.value?.toInt() }
                    if (nums.size == 2) SkinCanvas(nums[0], nums[1]) else null
                },
                voiceId = (node.stringField("voiceId") ?: node.stringField("default_tts"))
                    ?.trim()?.takeUnless { it.isEmpty() },
            )
        }

        private fun boxOf(node: JsonValue?): SkinBox? {
            val arr = node as? JsonValue.Arr ?: return null
            val values = arr.items.mapNotNull { (it as? JsonValue.Num)?.value?.toInt() }
            return SkinBox.from(values)
        }
    }
}

/**
 * 已装形象的**两态**登记簿（P3.2 第 3 条的最后一半）。
 *
 * ## 为什么必须两态分离（用户 2026-11-01 原话）
 * > "要有【启用/停用】开关和【设为使用/激活】按钮…底层状态机必须完整跑通"
 *
 * - `enabled`：这个形象**可以选择**吗（停用只是从候选里摘出来，文件还在）；
 * - `activeId`：现在**正在用**哪一个（`null` = 用内置形象）。
 *
 * 两者解耦的好处：停用 A 不影响正在用 A 这件事本身（要停用 active 才需要先切换），
 * 重新导入/升级只动文件与元信息，**绝不改 active**。
 *
 * ## 三条不变量（都有单测钉着）
 * 1. 停用 `activeId` 指向的形象 → 拒绝（[SkinError.IN_USE]），否则会出现"正在用一个已停用的形象"；
 * 2. 激活一个已停用的形象 → 自动把 `enabled` 打开（用户意图明确，不该再拦一道）；
 * 3. 删除 `activeId` 指向的形象 → `activeId` 回落到 `null`（内置），不抛异常。
 *
 * 纯 JVM：只碰 [File] 与 [Json]，不碰 Android，所以能在单测里跑真文件。
 */
class SkinRegistry(private val filesDir: File) {

    data class State(
        val entries: List<SkinEntry> = emptyList(),
        val activeId: String? = null,
    ) {
        fun find(id: String?): SkinEntry? = entries.firstOrNull { it.id == id }

        val active: SkinEntry? get() = find(activeId)

        /** 可选列表（启用态），UI 的"形象列表"就是它。 */
        val selectable: List<SkinEntry> get() = entries.filter { it.enabled }
    }

    private val root = AssetLayout.charactersRoot(filesDir)

    private val file = AssetLayout.characterRegistry(filesDir)

    private val _state = MutableStateFlow(State())

    val state: StateFlow<State> = _state.asStateFlow()

    /** 读盘（容错）。坏文件不会让 App 起不来，只是回到"没有第三方形象"。 */
    fun load(): State {
        val loaded = if (file.isFile) {
            runCatching { read(file.readText(Charsets.UTF_8)) }.getOrDefault(State())
        } else {
            State()
        }
        // 自愈：目录不在了（被外部清理/换机恢复），条目就该消失，不然列表点了会崩。
        val healed = if (root.isDirectory) {
            loaded.copy(entries = loaded.entries.filter { entryDir(it.id).isDirectory })
        } else {
            loaded
        }
        val fixed = healed.copy(activeId = healed.activeId?.takeIf { id -> healed.entries.any { it.id == id } })
        _state.value = fixed
        return fixed
    }

    fun current(): State = _state.value

    fun entryDir(id: String): File = AssetLayout.characterRoot(filesDir, id)

    fun upsert(entry: SkinEntry): State {
        val entries = (_state.value.entries.filterNot { it.id == entry.id } + entry).sortedBy { it.name }
        return write(_state.value.copy(entries = entries))
    }

    /** 启用/停用。停用正在使用的那个会被拒（见类注释的不变量 1）。 */
    fun setEnabled(id: String, enabled: Boolean): SkinResult<State> {
        val state = _state.value
        val entry = state.find(id) ?: return fail(SkinError.IO, "没有这个形象：$id")
        if (!enabled && state.activeId == id) {
            return SkinResult.Fail(SkinIssue(SkinError.IN_USE, "先切换到别的形象再停用"))
        }
        return SkinResult.Ok(
            write(
                state.copy(
                    entries = state.entries.map { if (it.id == id) it.copy(enabled = enabled) else it },
                ),
            ),
        )
    }

    /**
     * 设为使用中。[id] 为 `null` = 回到内置形象。
     *
     * 激活已停用的形象会自动启用它（用户意图明确，不该再拦一道）。
     */
    fun activate(id: String?): SkinResult<State> {
        val state = _state.value
        if (id == null) return SkinResult.Ok(write(state.copy(activeId = null)))
        val entry = state.find(id) ?: return fail(SkinError.IO, "没有这个形象：$id")
        val entries = if (entry.enabled) {
            state.entries
        } else {
            state.entries.map { if (it.id == id) it.copy(enabled = true) else it }
        }
        return SkinResult.Ok(write(state.copy(entries = entries, activeId = id)))
    }

    /** 删登记（文件由安装层删）。删的正好是使用中的 → 回落到内置。 */
    fun remove(id: String): State = write(
        _state.value.let { state ->
            state.copy(
                entries = state.entries.filterNot { it.id == id },
                activeId = state.activeId.takeIf { it != id },
            )
        },
    )

    /** 仅测试/迁移用：整体替换。 */
    fun replaceForTest(state: State): State = write(state)

    // ---- 落盘 ---------------------------------------------------------------

    private fun write(next: State): State {
        _state.value = next
        runCatching {
            root.mkdirs()
            val tmp = File(root, "${AssetLayout.REGISTRY}.tmp")
            tmp.writeText(toJson(next), Charsets.UTF_8)
            if (file.exists() && !file.delete()) error("cannot replace ${file.name}")
            if (!tmp.renameTo(file)) error("rename failed")
        }
        return next
    }

    private fun toJson(state: State): String = Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num(1.0),
                "activeId" to (state.activeId?.let { JsonValue.Str(it) } ?: JsonValue.Null),
                "entries" to JsonValue.Arr(state.entries.map { it.toJson() }),
            ),
        ),
    )

    private fun read(text: String): State {
        val node = Json.parseOrNull(text) ?: return State()
        val entries = node.arrayField("entries").mapNotNull { SkinEntry.fromJson(it) }
        return State(entries = entries, activeId = node.stringField("activeId"))
    }

    private fun fail(error: SkinError, detail: String): SkinResult.Fail =
        SkinResult.Fail(SkinIssue(error, detail))
}
