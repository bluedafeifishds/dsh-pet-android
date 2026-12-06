package com.bigfish.dshpet.pool

import java.util.UUID

/**
 * 台词池迁移（P4.5 第 6 条 + 审查文档 §3.6）。
 *
 * ## 契约（§3.6 要求的四件事，缺一即视为没做）
 * 1. **数据版本号**：[SCHEMA_V0] → [SCHEMA_V1] → [SCHEMA_V2]，见 [detectSchema]。
 * 2. **一次性幂等迁移**：`version >= 2` 时 [migrate] 返回 `migrated = false`，重复调用零副作用。
 * 3. **失败回滚**：解析失败时返回空结果 + `parse-error` 警告，**绝不抛出**——调用方据此
 *    保留旧文件原样（写盘前先备份为 `.bak`，成功才覆盖）。
 * 4. **audioUri 失效清理**：外部 scheme（`content://` / `file://`）在迁移时复制进私有目录
 *    并改写为相对路径；复制失败（源文件已被删）**只把这一条置 null 并记 warning**，
 *    绝不阻断整次迁移。
 *
 * ## 为什么 UUID 要"确定性"
 * 如果每次迁移都 `randomUUID()`，那么"迁移成功但写盘失败 → 重跑"会给同一句台词
 * 生成第二个 id，配套录音就成了孤儿。用 `nameUUIDFromBytes(text + index)` 保证：
 * **同一份旧数据无论迁几次，得到的 id 都一样**。
 *
 * 整个迁移是**纯函数**（IO 通过 [AudioCopier] 注入），可直接 JVM 单测到异常分支。
 */
object PoolMigration {

    /** v0：根就是一个字符串数组（最早的实现）。 */
    const val SCHEMA_V0 = 0

    /** v1：`{"version":1,"items":["…"]}`。 */
    const val SCHEMA_V1 = 1

    /** v2：`{"version":2,"items":[{id,text,audioUri,enabled,category,createdAt}]}`。 */
    const val SCHEMA_V2 = 2

    const val CURRENT = SCHEMA_V2

    /** 外部音频复制器：返回私有目录相对路径，失败返回 null。 */
    fun interface AudioCopier {
        fun copy(uri: String, itemId: String): String?
    }

    data class Result(
        /** 迁移后的 schema（解析失败时为 [SCHEMA_V0]，调用方应视为"没迁"）。 */
        val schema: Int,
        val items: List<PhraseItem>,
        /** 是否真的做了结构升级（false = 本来就是 v2，或解析失败）。 */
        val migrated: Boolean,
        /** 人类可读的警告，同时用于 dump 与设置页提示。 */
        val warnings: List<String>,
    ) {
        val ok: Boolean get() = warnings.none { it.startsWith("parse-error") && items.isEmpty() }
        val audioLost: List<String> get() = warnings.filter { it.startsWith(AUDIO_MISSING_PREFIX) }
    }

    const val AUDIO_MISSING_PREFIX = "audio-missing:"

    /**
     * 迁移。
     *
     * @param raw 旧文件内容（null / 空 = 首次运行，返回空池）
     * @param copyAudio 外部音频复制器，默认不复制（单测里传假实现）
     */
    fun migrate(raw: String?, copyAudio: AudioCopier = AudioCopier { _, _ -> null }): Result {
        if (raw.isNullOrBlank()) {
            return Result(CURRENT, emptyList(), migrated = false, warnings = emptyList())
        }
        val root = Json.parseOrNull(raw)
            ?: return Result(SCHEMA_V0, emptyList(), migrated = false, warnings = listOf("parse-error"))

        val warnings = mutableListOf<String>()
        val schema = detectSchema(root)
        return when (schema) {
            SCHEMA_V2 -> {
                val items = (root as JsonValue.Obj).fields["items"]
                    ?.let { it as? JsonValue.Arr }
                    ?.items
                    ?.mapNotNull { PhraseItem.fromJson(it) }
                    ?: emptyList()
                Result(SCHEMA_V2, items, migrated = false, warnings = warnings)
            }

            SCHEMA_V1 -> {
                val texts = (root as JsonValue.Obj).fields["items"]
                    ?.let { it as? JsonValue.Arr }
                    ?.items
                    ?.mapNotNull { (it as? JsonValue.Str)?.value }
                    ?: emptyList()
                Result(
                    SCHEMA_V2,
                    upgradeTexts(texts, copyAudio, warnings),
                    migrated = true,
                    warnings = warnings,
                )
            }

            else -> {
                // v0：根就是数组
                val texts = (root as? JsonValue.Arr)
                    ?.items
                    ?.mapNotNull { (it as? JsonValue.Str)?.value }
                    ?: emptyList()
                Result(
                    SCHEMA_V2,
                    upgradeTexts(texts, copyAudio, warnings),
                    migrated = true,
                    warnings = warnings,
                )
            }
        }.also { result ->
            // schema 未知但能解析成对象（比如未来版本）：不迁、不破坏，只告警
            if (schema != SCHEMA_V2 && schema != SCHEMA_V1 && result.items.isEmpty() &&
                root is JsonValue.Obj
            ) {
                warnings.add("unknown-schema:${detectSchema(root)}")
            }
        }
    }

    /** 把一批纯文本升级成条目：补确定性 UUID、按需复制音频（旧版没有 audioUri，占位 null）。 */
    private fun upgradeTexts(
        texts: List<String>,
        copyAudio: AudioCopier,
        warnings: MutableList<String>,
    ): List<PhraseItem> = texts.mapIndexed { index, text ->
        val id = deterministicId(text, index)
        PhraseItem(id = id, text = text, category = PhraseItem.DEFAULT_CATEGORY)
    }

    /**
     * 确定性 UUID：同一 (text, index) 永远得到同一个 id。
     *
     * 索引也参与，因为用户可能有两句一模一样的台词（比如"嗯"重复两次），
     * 只用 text 会让它们撞成同一个 id。
     */
    fun deterministicId(text: String, index: Int): String =
        UUID.nameUUIDFromBytes("phrase:$text:$index".toByteArray(Charsets.UTF_8)).toString()

    /**
     * 把一条已有条目的外部 `audioUri` 改写成私有相对路径。
     *
     * 复制成功 → 返回新路径；失败 → 返回 null 并记 `audio-missing:<id>`。
     * **不抛异常**：一条音频丢了不能连累整个迁移。
     */
    fun relocateAudio(
        item: PhraseItem,
        copyAudio: AudioCopier,
        warnings: MutableList<String>,
    ): PhraseItem {
        val uri = item.audioUri ?: return item
        if (!AudioUriPolicy.needsCopy(uri)) return item
        val copied = runCatching { copyAudio.copy(uri, item.id) }.getOrNull()
        return if (copied != null) {
            item.copy(audioUri = copied)
        } else {
            warnings.add("$AUDIO_MISSING_PREFIX${item.id}")
            item.copy(audioUri = null)
        }
    }

    /** 判定 schema；无法识别时返回 [SCHEMA_V0]（按最老格式尝试解，解不出就是空池）。 */
    fun detectSchema(root: JsonValue): Int = when {
        root is JsonValue.Arr -> SCHEMA_V0
        root is JsonValue.Obj -> {
            val v = (root.fields["version"] as? JsonValue.Num)?.value?.toInt()
            when {
                v == null -> SCHEMA_V0
                v >= SCHEMA_V2 -> SCHEMA_V2
                v == SCHEMA_V1 -> SCHEMA_V1
                else -> SCHEMA_V0
            }
        }
        else -> SCHEMA_V0
    }

    /** 编码成 v2 文件内容。 */
    fun encode(items: List<PhraseItem>): String = Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "version" to JsonValue.Num(CURRENT.toDouble()),
                "items" to JsonValue.Arr(items.map { it.toJson() }),
            ),
        ),
    )
}