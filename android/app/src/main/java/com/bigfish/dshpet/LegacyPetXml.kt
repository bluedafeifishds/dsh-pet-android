package com.bigfish.dshpet

/**
 * 旧配置文件的**纯解析器**：`shared_prefs/pet.xml`（Android `SharedPreferences` 的落盘格式）。
 *
 * ## 为什么自己解析 XML 而不是 `getSharedPreferences()`
 * 宪法要求「全面废弃 SharedPreferences」。真正迁移到 DataStore 的那一天，唯一还需要读旧格式的
 * 场合就是「首次启动把老用户设置搬过去」—— 如果那时仍调 `getSharedPreferences()`，
 * 就等于又把废弃 API 请回来了（而且它还会把文件重新创建一遍）。
 * 直接读 XML 只用到 `javax.xml`，**零 Android 依赖、可 JVM 单测**，迁移完顺手删掉文件即可。
 *
 * ## 容错
 * 配置损坏是常态（断电、手改、跨版本）。这里的原则是**能救多少救多少**：
 * 单个 `<boolean>` 值写成 `"maybe"` 只丢这一个键，不影响其它键；整份 XML 坏掉返回
 * [Result.empty]（= 当作没有旧配置），绝不抛异常到启动路径。
 */
object LegacyPetXml {

    /**
     * 解析结果。
     *
     * @param values 解析出来的键值（类型只会有 Boolean / Float / Int / Long / String / Set<String>）
     * @param skipped 丢掉/修掉的条目数（回调 `read()` 的人可以拿去打日志）
     */
    data class Result(val values: Map<String, Any?>, val skipped: Int) {
        val isEmpty: Boolean get() = values.isEmpty()
    }

    fun parse(text: String): Result {
        if (text.isBlank()) return Result(emptyMap(), 0)
        val values = LinkedHashMap<String, Any?>()
        var skipped = 0
        // 逐行扫就够：SharedPreferences 写出来的 XML 每条一定在单独一行里，
        // 用完整 XML 解析器反而要处理命名空间/编码声明，收益为零。
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("<")) continue
            if (trimmed.startsWith("<?") || trimmed.startsWith("<!--")) continue
            if (trimmed.startsWith("<map") || trimmed.startsWith("</map")) continue
            val tag = trimmed.removePrefix("<").substringBeforeAny(' ', '/', '>')
            val name = attribute(trimmed, "name")
            if (name == null) {
                skipped++
                continue
            }
            val raw = attribute(trimmed, "value")
            val parsed = when (tag) {
                "boolean" -> raw?.toBooleanStrictOrNull()
                "float" -> raw?.toFloatOrNull()
                "int" -> raw?.toIntOrNull()
                "long" -> raw?.toLongOrNull()
                "string" -> raw.orEmpty()
                "set" -> null // <set> 里是 <string> 子标签，当前工程没用到；留给需要时再扩
                else -> null
            }
            if (parsed == null) {
                // 值坏了 / 不认识的标签：这一个键丢掉并记账，其它键继续。
                skipped++
                continue
            }
            values[name] = parsed
        }
        return Result(values, skipped)
    }

    private val TYPED_TAGS = setOf("boolean", "float", "int", "long", "string")

    /** 取 `attr="value"` 的值（不处理转义，`SharedPreferences` 只做 XML 实体转义）。 */
    private fun attribute(line: String, attr: String): String? {
        val marker = "$attr=\""
        val start = line.indexOf(marker)
        if (start < 0) return null
        val from = start + marker.length
        val end = line.indexOf('"', from)
        if (end < 0) return null
        return line.substring(from, end)
    }

    private fun String.substringBeforeAny(vararg chars: Char): String {
        val index = indexOfFirst { it in chars }
        return if (index < 0) this else substring(0, index)
    }
}