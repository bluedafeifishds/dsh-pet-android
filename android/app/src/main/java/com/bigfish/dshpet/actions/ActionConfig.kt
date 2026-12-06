package com.bigfish.dshpet.actions

import com.bigfish.dshpet.pool.Json
import com.bigfish.dshpet.pool.JsonValue
import java.io.File

/**
 * 一个「动作配置」（dsh116）。
 *
 * 用户要的层级是：**当前配置 → 新建/修改配置 → 勾选动作 → 保存**，
 * 并且「可以在不同保存过的动作之间切换」。所以配置是一等对象：
 * 同一种用途（闲置/点击…）下可以存多套，选一套生效。
 */
data class ActionConfig(
    val id: String,
    val name: String,
    /** 用途槽位：见 [KINDS]（idle / idle_long / edge_left / edge_right / click / feed）。 */
    val kind: String,
    val clipIds: List<String> = emptyList(),
    /**
     * 时间型槽位的等待阈值（秒）。0 = 用该槽位的默认值（见 [defaultAfterSeconds]）。
     *
     * dsh124「动作完善」：用户要能配置「闲置」「闲置-超 5 分钟」「左右边缘吸附」这些**不同状态**的动作，
     * 所以阈值必须**跟着配置走**而不是全局只有一个——否则"超 5 分钟"和"闲置 45 秒"没法共存。
     */
    val afterSeconds: Int = 0,
) {
    val isEmpty: Boolean get() = clipIds.isEmpty()

    fun purpose(): ActionPurpose = purposeOf(kind)

    /** 实际生效的等待秒数：配置里写了就用它，否则用槽位默认。 */
    fun effectiveAfterSeconds(): Int =
        if (afterSeconds > 0) afterSeconds else defaultAfterSeconds(kind)

    companion object {
        const val KIND_IDLE = "idle"
        /** 闲置**超过 5 分钟**（用户举例的那个状态）。 */
        const val KIND_IDLE_LONG = "idle_long"
        const val KIND_EDGE_LEFT = "edge_left"
        const val KIND_EDGE_RIGHT = "edge_right"
        const val KIND_CLICK = "click"
        const val KIND_FEED = "feed"

        /** 显示顺序 = 用户在设置页看到的槽位顺序。 */
        val KINDS = listOf(
            KIND_IDLE, KIND_IDLE_LONG, KIND_EDGE_LEFT, KIND_EDGE_RIGHT, KIND_CLICK, KIND_FEED,
        )

        /** 时间型槽位的默认阈值（秒）。非时间型返回 0。 */
        fun defaultAfterSeconds(kind: String): Int = when (kind) {
            KIND_IDLE -> 45
            KIND_IDLE_LONG -> 300
            KIND_EDGE_LEFT, KIND_EDGE_RIGHT -> 1
            else -> 0
        }

        /** 这个槽位是不是"等一段时间才触发"的（UI 用它决定要不要画阈值滑块）。 */
        fun isTimed(kind: String): Boolean =
            kind == KIND_IDLE || kind == KIND_IDLE_LONG || kind == KIND_EDGE_LEFT || kind == KIND_EDGE_RIGHT

        /**
         * 每个槽位最多存几套配置。
         *
         * ⚠️ **全仓无引用**：UI 没有拦"第 13 套"，读盘也不限。保留是因为不确定当年的意图
         * （可能计划过"配置列表分页/上限"）；**删除前先确认多套配置功能是否还计划做**。
         * 别让它继续以"看起来在用"的样子躺着（dsh251 调查结论）。
         */
        const val MAX_CONFIGS_PER_KIND = 12

        /**
         * 一套配置里最多勾几个动作（dsh251：24 → 200）。
         *
         * 旧值 24 没有任何技术理由：dsh116 引入时和 [MAX_NAME] 写在同一块、零注释，
         * 全仓只有两处执行（[ActionConfigCodec.decode] 的防御性 `take` 与 UI 勾选时的
         * `take`），播放侧只 `randomOrNull()` 挑一个 id，**不存在"按配置预加载"的假设**。
         * 内置全量动作 106 条 ⇒ 24 会让"选两三个分类就满"，与用户要的"一键全选"直接打架。
         *
         * 改成 200 后正常用不到；**上限本身保留**，防手改 JSON / 第三方动作包把配置撑爆。
         * 达到上限时必须**明说**（见 `ActionSelection`），不许静默丢弃。
         */
        const val MAX_CLIPS = 200

        const val MAX_NAME = 24

        /** 阈值可调范围（秒）：1 秒 ~ 30 分钟。 */
        const val MIN_AFTER_SECONDS = 1
        const val MAX_AFTER_SECONDS = 1800

        fun purposeOf(kind: String): ActionPurpose = when (kind) {
            KIND_FEED -> ActionPurpose.FEEDING
            else -> ActionPurpose.ACTION
        }

        fun isKnownKind(kind: String): Boolean = kind in KINDS

        fun sanitizeName(raw: String): String = raw.trim().take(MAX_NAME)
    }
}

/** 落盘格式：`{"schema":1,"selected":{"idle":"cfg-1","feed":"cfg-2"},"configs":[...]}`。 */
data class ActionSettings(
    val configs: List<ActionConfig> = emptyList(),
    /** 每种用途当前生效的配置 id。 */
    val selected: Map<String, String> = emptyMap(),
) {
    fun configsFor(kind: String): List<ActionConfig> = configs.filter { it.kind == kind }

    fun selectedFor(kind: String): ActionConfig? {
        val id = selected[kind] ?: return configsFor(kind).firstOrNull()
        return configs.firstOrNull { it.id == id && it.kind == kind } ?: configsFor(kind).firstOrNull()
    }

    /** 某种用途当前生效的 clip 列表（空 = 没配）。 */
    fun activeClips(kind: String): List<String> = selectedFor(kind)?.clipIds.orEmpty()

    /**
     * 某个槽位**能播**的候选 clip（dsh255）。
     *
     * `idle_long` 槽位要把 `feed` 槽位的勾选也并进来：`feed` 没有自己的时间语义
     * （[ActionConfig.defaultAfterSeconds] 对它落 `else -> 0`、[ActionConfig.isTimed] 也不含它），
     * 它自己永远不会触发；借 `idle_long` 的"闲置超时"这个时刻，用户勾的吃食动作才真的会播。
     *
     * ⚠️ 只做**读取侧的并集**，**不改** [ActionCatalog.select] 的 `!isFood` 过滤：
     * 喂食动作仍然不许进"动作"槽位（用户定性：喂食和动作是两个不同选项）。
     *
     * 顺序 = 先 idle_long 后 feed，同 id 去重（两边勾了同一段时只播一次）。
     */
    fun candidatesFor(kind: String): List<String> = when (kind) {
        ActionConfig.KIND_IDLE_LONG ->
            (activeClips(ActionConfig.KIND_IDLE_LONG) + activeClips(ActionConfig.KIND_FEED)).distinct()
        else -> activeClips(kind)
    }

    /** 某个槽位当前生效的等待秒数（没配置时返回槽位默认值）。 */
    fun activeAfterSeconds(kind: String): Int =
        selectedFor(kind)?.effectiveAfterSeconds() ?: ActionConfig.defaultAfterSeconds(kind)

    companion object {
        val EMPTY = ActionSettings()
    }
}

/**
 * 编解码（纯函数，可 JVM 单测）。用项目自带的 `pool/Json`，不引第三方。
 */
object ActionConfigCodec {

    private const val SCHEMA = 1

    fun encode(settings: ActionSettings): String {
        val root = JsonValue.Obj(
            linkedMapOf(
                "schema" to JsonValue.Num(SCHEMA.toDouble()),
                "selected" to JsonValue.Obj(
                    settings.selected.mapValues { JsonValue.Str(it.value) },
                ),
                "configs" to JsonValue.Arr(
                    settings.configs.map { c ->
                        JsonValue.Obj(
                            linkedMapOf(
                                "id" to JsonValue.Str(c.id),
                                "name" to JsonValue.Str(c.name),
                                "kind" to JsonValue.Str(c.kind),
                                "clips" to JsonValue.Arr(c.clipIds.map { JsonValue.Str(it) }),
                                "after" to JsonValue.Num(c.afterSeconds.toDouble()),
                            ),
                        )
                    },
                ),
            ),
        )
        return Json.write(root)
    }

    /**
     * 解码。**任何坏数据都不许抛**：单个配置坏了就跳过它，整份坏才返回空。
     * 配置是"用户手工整理过的成果"，宁可留一份旧的空配置，也不能让服务启动崩掉。
     */
    fun decode(text: String?): ActionSettings {
        if (text.isNullOrBlank()) return ActionSettings.EMPTY
        val root = Json.parseOrNull(text) as? JsonValue.Obj ?: return ActionSettings.EMPTY
        val configs = (root.fields["configs"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { node ->
            val obj = node as? JsonValue.Obj ?: return@mapNotNull null
            val id = (obj.fields["id"] as? JsonValue.Str)?.value?.trim().orEmpty()
            val kind = (obj.fields["kind"] as? JsonValue.Str)?.value?.trim().orEmpty()
            if (id.isEmpty() || !ActionConfig.isKnownKind(kind)) return@mapNotNull null
            val name = (obj.fields["name"] as? JsonValue.Str)?.value?.let { ActionConfig.sanitizeName(it) }
                ?.takeIf { it.isNotEmpty() } ?: id
            val clips = (obj.fields["clips"] as? JsonValue.Arr)?.items.orEmpty()
                .mapNotNull { (it as? JsonValue.Str)?.value?.trim()?.takeIf(String::isNotEmpty) }
                .distinct()
                .take(ActionConfig.MAX_CLIPS)
            val after = ((obj.fields["after"] as? JsonValue.Num)?.value ?: 0.0).toInt()
                .coerceIn(0, ActionConfig.MAX_AFTER_SECONDS)
            ActionConfig(id = id, name = name, kind = kind, clipIds = clips, afterSeconds = after)
        }
        val selected = (root.fields["selected"] as? JsonValue.Obj)?.fields.orEmpty()
            .mapNotNull { (k, v) -> (v as? JsonValue.Str)?.value?.let { k to it } }
            .toMap()
        return ActionSettings(configs = configs, selected = selected)
    }
}

/**
 * 落盘：`filesDir/actions.json`，原子写（`.tmp` → rename）。
 *
 * 与设置（`pet.json`）分开存：动作配置是"可多套、可切换"的清单，
 * 塞进设置会变成一个大字符串，diff 与迁移都难受。
 */
class ActionConfigStore(private val dir: File) {

    val file: File get() = File(dir, FILE_NAME)

    fun read(): ActionSettings = ActionConfigCodec.decode(
        if (file.exists()) runCatching { file.readText() }.getOrNull() else null,
    )

    fun write(settings: ActionSettings) {
        if (!dir.exists()) dir.mkdirs()
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(ActionConfigCodec.encode(settings))
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "cannot replace ${file.name}" }
        }
    }

    companion object {
        const val FILE_NAME = "actions.json"
    }
}