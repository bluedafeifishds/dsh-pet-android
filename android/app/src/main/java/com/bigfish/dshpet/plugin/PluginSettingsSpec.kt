package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.pool.JsonValue
import com.bigfish.dshpet.pool.boolField
import com.bigfish.dshpet.pool.field
import com.bigfish.dshpet.pool.stringField

/**
 * 一个设置项的类型。JSON 里写**小写**（`text` / `secret` / `switch` / `choice`）。
 *
 * 只有四种：多一种就要多一套"怎么画、怎么校验、怎么读"的分支，而插件作者真正需要的差别
 * 无非是"要不要藏、要不要给候选、是不是开关"。
 */
enum class SettingType(val json: String) {
    TEXT("text"),
    SECRET("secret"),
    SWITCH("switch"),
    CHOICE("choice"),
    ;

    companion object {
        fun ofJson(text: String?): SettingType? = entries.firstOrNull { it.json == text }
    }
}

/**
 * 插件作者声明的一个设置项（`manifest.json` 的 `settings[i]`）。
 *
 * ## `default` 为什么一律是字符串
 *
 * 若 `switch` 用布尔、`text` 用字符串，存储层就有两种表示（`true` vs `"true"`），
 * 而 `PluginContext.setting(key)` 只有一种返回类型。**统一成字符串，读的地方只有一种形状。**
 * 开关写 `"true"` / `"false"`；`choice` 的默认值必须 ∈ [options]。
 *
 * ## 谁解释值
 *
 * 宿主不解释业务含义（"300 秒是不是太长"不归我们管），只负责**存**与**给**。
 * 界面拿 [type] 决定控件，插件拿字符串自己解析。
 */
data class SettingSpec(
    /** `^[a-z][A-Za-z0-9_]{0,31}$`，插件内唯一（插件读它用的就是这串）。 */
    val key: String,
    val type: SettingType,
    /** 用户看到的那一行标题，≤ [PluginSettingsSpec.MAX_LABEL_LEN]。 */
    val label: String,
    /** 副行说明（可选），≤ [PluginSettingsSpec.MAX_HINT_LEN]。 */
    val hint: String? = null,
    /** 默认值（一律字符串）。`null` = 作者没写默认值。 */
    val default: String? = null,
    /** 仅 `choice` 用：候选值 2..[PluginSettingsSpec.MAX_OPTIONS] 个。 */
    val options: List<String> = emptyList(),
    /** 只影响界面提示（"这一项还没填"），**不影响插件能否启用**。 */
    val required: Boolean = false,
) {

    fun toJson(): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "key" to JsonValue.Str(key),
            "type" to JsonValue.Str(type.json),
            "label" to JsonValue.Str(label),
            "hint" to (hint?.let { JsonValue.Str(it) } ?: JsonValue.Null),
            "default" to (default?.let { JsonValue.Str(it) } ?: JsonValue.Null),
            "options" to JsonValue.Arr(options.map { JsonValue.Str(it) }),
            "required" to JsonValue.Bool(required),
        ),
    )
}

/**
 * `settings` 数组的校验与上限（纯 JVM，零 Android 依赖）。
 *
 * ## 越界为什么**整包拒收**，而不是截断/跳过
 *
 * 表单是**给用户填的**。静默跳过一项 = 用户永远填不了那个参数，而作者以为自己写好了 ——
 * 症状是"插件某个功能永远不生效"，排查时两边都看不出问题。拒收至少让作者在装包时就看到原因。
 *
 * （这与"台词里的未知 key 只警告"不冲突：台词写错只是少一句词，属于内容；
 * 设置项写错是**功能缺口**，属于接口。）
 *
 * ## 上限只写这一处
 *
 * 界面、解析、保存三处都读这里的常量。写两个地方必然漂移：界面允许 40 字、解析只收 32 字，
 * 用户就会看到"填得进去、存不下来"。
 */
object PluginSettingsSpec {

    /** 每个插件最多几个设置项。 */
    const val MAX_ITEMS = 12

    /** `key` 的长度上限（正则本身也卡 32）。 */
    const val MAX_KEY_LEN = 32

    /** 标题上限。 */
    const val MAX_LABEL_LEN = 40

    /** 副行说明上限。 */
    const val MAX_HINT_LEN = 120

    /** `choice` 的候选数上限。 */
    const val MAX_OPTIONS = 12

    /** `choice` 单个候选值上限。 */
    const val MAX_OPTION_LEN = 40

    /** 作者写的默认值上限。 */
    const val MAX_DEFAULT_LEN = 256

    /** **用户填**的单个值上限（保存时超限拒绝，不截断）。 */
    const val MAX_VALUE_LEN = 2048

    /** 单个插件的设置文件大小上限（读的时候也用，防坏文件把内存吃爆）。 */
    const val MAX_FILE_BYTES = 32 * 1024

    /** `key` 的形状：字母开头，后接字母/数字/下划线。 */
    private val KEY_PATTERN = Regex("^[a-z][A-Za-z0-9_]{0,31}$")

    /**
     * 解析 `manifest.json` 里的 `settings` 数组。
     *
     * @param node 原样传 `manifest` 根节点上的 `"settings"`；**缺省/null 返回空列表**（可选字段）。
     * @return 成功 = 保序的设置项列表；失败 = [PluginError.BAD_SETTINGS] + 给用户看的中文原因。
     */
    fun parse(node: JsonValue?): PluginResult<List<SettingSpec>> {
        if (node == null || node is JsonValue.Null) return PluginResult.Ok(emptyList())
        val array = node as? JsonValue.Arr
            ?: return fail("settings 必须是一个数组")

        if (array.items.size > MAX_ITEMS) {
            return fail("设置项太多：最多 $MAX_ITEMS 个，现在是 ${array.items.size} 个")
        }

        val result = mutableListOf<SettingSpec>()
        val seen = mutableSetOf<String>()
        for ((index, item) in array.items.withIndex()) {
            val at = "第 ${index + 1} 个设置项"
            val obj = item as? JsonValue.Obj ?: return fail("$at 不是一个对象")

            val key = obj.stringField("key")?.trim().orEmpty()
            if (!KEY_PATTERN.matches(key)) {
                return fail("$at 的 key 不合法：只允许字母开头、字母数字下划线、最长 $MAX_KEY_LEN 个字符（现在是「$key」）")
            }
            if (!seen.add(key)) return fail("$at 的 key 重复了：「$key」")

            val typeText = obj.stringField("type")?.trim()
            val type = SettingType.ofJson(typeText)
                ?: return fail(
                    "$at（$key）的 type 不认识：「${typeText.orEmpty()}」，只支持 " +
                        SettingType.entries.joinToString(" / ") { it.json },
                )

            val label = obj.stringField("label")?.trim().orEmpty()
            if (label.isEmpty()) return fail("$at（$key）缺少标题（label）")
            if (label.length > MAX_LABEL_LEN) {
                return fail("$at（$key）的标题太长：最多 $MAX_LABEL_LEN 个字符，现在 ${label.length} 个")
            }

            val hint = obj.stringField("hint")?.trim()?.takeUnless { it.isEmpty() }
            if (hint != null && hint.length > MAX_HINT_LEN) {
                return fail("$at（$key）的说明太长：最多 $MAX_HINT_LEN 个字符，现在 ${hint.length} 个")
            }

            val options = obj.arrayStrings("options")
            if (type == SettingType.CHOICE) {
                if (options.size < 2) return fail("$at（$key）是 choice，至少要 2 个候选值")
                if (options.size > MAX_OPTIONS) {
                    return fail("$at（$key）的候选值太多：最多 $MAX_OPTIONS 个，现在 ${options.size} 个")
                }
                options.firstOrNull { it.length > MAX_OPTION_LEN }?.let {
                    return fail("$at（$key）的候选值太长：最多 $MAX_OPTION_LEN 个字符（「${it.take(20)}…」）")
                }
                if (options.distinct().size != options.size) return fail("$at（$key）的候选值有重复")
            } else if (options.isNotEmpty()) {
                return fail("$at（$key）不是 choice，不该写 options")
            }

            val default = obj.stringField("default")
            if (default != null) {
                if (default.length > MAX_DEFAULT_LEN) {
                    return fail("$at（$key）的默认值太长：最多 $MAX_DEFAULT_LEN 个字符，现在 ${default.length} 个")
                }
                when (type) {
                    SettingType.SWITCH -> if (default != "true" && default != "false") {
                        return fail("$at（$key）是开关，默认值只能写 \"true\" 或 \"false\"（现在是「$default」）")
                    }
                    SettingType.CHOICE -> if (default !in options) {
                        return fail("$at（$key）的默认值不在候选里：「$default」")
                    }
                    else -> Unit
                }
            }

            result += SettingSpec(
                key = key,
                type = type,
                label = label,
                hint = hint,
                default = default,
                options = options,
                required = obj.boolField("required", false),
            )
        }
        return PluginResult.Ok(result)
    }

    /**
     * 保存前校验**用户填的值**（返回给用户看的中文原因；null = 通过）。
     *
     * 只做"这一项本身合不合法"，不做业务判断：
     * - 超 [MAX_VALUE_LEN] ⇒ 拒绝（**不截断**，项目红线：超限拒收）；
     * - `switch` 只收 `true`/`false`；
     * - `choice` 必须 ∈ options（防止旧值在候选变了之后还留着）；
     * - `required` 且为空 ⇒ 提示"这一项还没填"（**只提示**，不拦插件启用）。
     */
    fun checkValue(spec: SettingSpec, value: String): String? {
        if (value.length > MAX_VALUE_LEN) {
            return "「${spec.label}」太长了：最多 $MAX_VALUE_LEN 个字符，现在 ${value.length} 个"
        }
        return when (spec.type) {
            SettingType.SWITCH ->
                if (value != "true" && value != "false") "「${spec.label}」只能是开或关" else null
            SettingType.CHOICE ->
                if (value !in spec.options) "「${spec.label}」不在候选里" else null
            SettingType.TEXT, SettingType.SECRET ->
                if (spec.required && value.isBlank()) "「${spec.label}」还没填" else null
        }
    }

    private fun fail(reason: String): PluginResult<List<SettingSpec>> =
        PluginResult.Fail(PluginError.BAD_SETTINGS, "插件的设置项写得不对：$reason")

    private fun JsonValue.Obj.arrayStrings(key: String): List<String> =
        (field(key) as? JsonValue.Arr)?.items
            ?.mapNotNull { (it as? JsonValue.Str)?.value?.trim() }
            .orEmpty()
}
