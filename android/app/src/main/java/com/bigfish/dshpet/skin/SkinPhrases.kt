package com.bigfish.dshpet.skin

import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.PhraseState

/**
 * 形象包自带台词（dsh253 方案 B，用户 2026-11-28 拍板：「B，而且第三方形象没有台词时提示一下」）。
 *
 * ## 包格式
 *
 * ```json
 * "phrases": {
 *   "idle":   ["发呆中……"],
 *   "drag":   ["放我下来"],
 *   "ramble": ["……"]
 * }
 * ```
 *
 * key **只认 [PhraseState.key] 里可配置的那 10 个**（[PhraseState.settingsOrder]），
 * 未知 key 一律忽略 + 返回一条 [Result] 警告（由安装/读取方 `Log.w`）。
 *
 * ## ⚠️ 本项目有**三套**长得很像的 key，写包的人只能照第一列
 *
 * | ① 台词状态（**包格式只认这一列**） | ② 内置语音组（`VoiceLines.GROUPS`） | ③ 动画组（`ClipSpec.group`） |
 * |---|---|---|
 * | `idle` / `click` / `drag` | 同名 | 同名 |
 * | `walk` | —（无） | **`move`** |
 * | `eat` | **`eat1`** | `eat` |
 * | **`angry`** | **`angry1`** | **`anger`** ⚠️ |
 * | **`companion`** | **`family`** | — |
 * | `ramble` | **`idle`**（复用） | — |
 * | `menu` / `weather` | — | — |
 *
 * `idle`/`click`/`drag` 三列同名但**语义不同**（台词状态 vs 录音组 vs 动画组）。
 * `angry`（台词）与 `anger`（动画）是最容易写错的一对 —— 所以 [COMMON_TYPOS] 给出纠错提示，
 * 但**不做别名映射**（映射会掩盖做包人的错，下次他还写错）。
 *
 * ## 上限（外部输入不设界 = 给内存开洞）
 *
 * 超限**拒绝导入**（不是截断、不是丢弃），由 [parse] 返回 [Result.Fail]。
 */
object SkinPhrases {

    const val MAX_LINES_PER_STATE = 40
    const val MAX_LINES_TOTAL = 200
    const val MAX_LINE_LENGTH = com.bigfish.dshpet.PhraseBook.MAX_LENGTH // 120，与用户台词同一把尺
    const val MAX_TOTAL_BYTES = 16 * 1024

    /** 可配置的台词状态（顺序即文档里的展示顺序）。 */
    val ALLOWED: List<PhraseState> = PhraseState.settingsOrder

    /**
     * "看起来像但不对"的固定纠错表（**不是别名**：只用来生成提示，不参与解析）。
     *
     * 覆盖另两套命名空间里最容易照抄的名字。
     */
    private val COMMON_TYPOS: Map<String, String> = linkedMapOf(
        "anger" to "angry",      // 动画组
        "move" to "walk",        // 动画组
        "family" to "companion", // 语音组
        "eat1" to "eat",         // 语音单条 key
        "angry1" to "angry",     // 语音单条 key
    )

    private val ALLOWED_KEYS: String = ALLOWED.joinToString(" / ") { it.key }

    sealed interface Result {
        data class Ok(
            val byState: Map<PhraseState, List<String>>,
            /** 给用户/做包人看的警告（未知 key、被忽略的项）。空 = 完全干净。 */
            val warnings: List<String> = emptyList(),
        ) : Result

        data class Fail(val message: String) : Result
    }

    /**
     * 解析 `phrases` 节点。`null` = 包里没写（合法，返回空表）。
     *
     * 任何**超限/类型错误**都 [Result.Fail]；**未知 key** 只警告不失败
     * （lead 口径：为一两句台词让整个形象装不上太重了）。
     */
    fun parse(node: JsonValue?): Result {
        if (node == null) return Result.Ok(emptyMap())
        val obj = node as? JsonValue.Obj
            ?: return Result.Fail("phrases 必须是对象（{\"idle\": [\"…\"]}）")
        val warnings = mutableListOf<String>()
        val byState = linkedMapOf<PhraseState, List<String>>()
        var totalLines = 0
        var totalBytes = 0
        for ((rawKey, rawValue) in obj.fields) {
            val key = rawKey.trim()
            val state = PhraseState.fromKey(key)?.takeIf { it in ALLOWED }
            if (state == null) {
                warnings += warningFor(key)
                continue
            }
            val array = rawValue as? JsonValue.Arr
                ?: return Result.Fail("phrases.$key 必须是字符串数组")
            val cleaned = mutableListOf<String>()
            for ((index, item) in array.items.withIndex()) {
                val text = (item as? JsonValue.Str)?.value
                    ?: return Result.Fail("phrases.$key[$index] 不是字符串")
                val trimmed = text.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.length > MAX_LINE_LENGTH) {
                    return Result.Fail(
                        "phrases.$key[$index] 长 ${trimmed.length} 字，超过上限 $MAX_LINE_LENGTH",
                    )
                }
                if (trimmed !in cleaned) cleaned += trimmed
            }
            if (cleaned.size > MAX_LINES_PER_STATE) {
                return Result.Fail(
                    "phrases.$key 有 ${cleaned.size} 条，超过每个状态 $MAX_LINES_PER_STATE 条的上限",
                )
            }
            if (cleaned.isEmpty()) continue
            totalLines += cleaned.size
            totalBytes += cleaned.sumOf { it.toByteArray(Charsets.UTF_8).size }
            byState[state] = cleaned
        }
        if (totalLines > MAX_LINES_TOTAL) {
            return Result.Fail("台词共 $totalLines 条，超过全包 $MAX_LINES_TOTAL 条的上限")
        }
        if (totalBytes > MAX_TOTAL_BYTES) {
            return Result.Fail("台词共 $totalBytes 字节，超过全包 $MAX_TOTAL_BYTES 字节的上限")
        }
        return Result.Ok(byState, warnings)
    }

    /** 写回 manifest（**必须和 [parse] 成对改**，否则安装时重写会把字段丢光）。 */
    fun toJson(byState: Map<PhraseState, List<String>>): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>()
        for (state in ALLOWED) {
            val lines = byState[state].orEmpty().filter { it.isNotBlank() }
            if (lines.isNotEmpty()) {
                fields[state.key] = JsonValue.Arr(lines.map { JsonValue.Str(it) })
            }
        }
        return JsonValue.Obj(fields)
    }

    /** 该形象有没有"自带台词"（任一状态即可）。用于"没有台词时提示"。 */
    fun hasAny(byState: Map<PhraseState, List<String>>): Boolean =
        byState.values.any { it.isNotEmpty() }

    private fun warningFor(key: String): String {
        val hint = COMMON_TYPOS[key]
        return when {
            hint != null ->
                "`$key` 不是台词状态名，你是不是想写 `$hint`？可用的有 $ALLOWED_KEYS"
            PhraseState.fromKey(key) != null ->
                "`$key` 这个状态下不能写台词（可用的有 $ALLOWED_KEYS），已忽略"
            else ->
                "`$key` 不是台词状态名（可用的有 $ALLOWED_KEYS），已忽略"
        }
    }
}
