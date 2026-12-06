package com.bigfish.dshpet.pool

/**
 * 极简 JSON（只够本项目用），**零依赖**。
 *
 * 为什么不用 `org.json`：它在 JVM 单元测试里是 Android SDK 的 stub（`android.jar` 里只有签名），
 * `unitTests.isReturnDefaultValues = true` 会让它**静默返回 null/0**，序列化测试等于没测；
 * 而本机 Maven 不可达（沙箱 TLS），加不了 `testImplementation("org.json:json")`。
 *
 * 手写一份 ~200 行的编解码换来「往返无损可被单测钉死」，比"看起来用了标准库但测不了"好得多，
 * 也不往 APK 里塞任何新依赖。
 *
 * 只实现本项目需要的子集：对象 / 数组 / 字符串 / 数字 / 布尔 / null。
 */
sealed interface JsonValue {
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Str(val value: String) : JsonValue
    data class Num(val value: Double) : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data object Null : JsonValue
}

object Json {

    // ── 写 ────────────────────────────────────────────────────────────

    fun write(value: JsonValue): String = StringBuilder().also { append(it, value) }.toString()

    private fun append(out: StringBuilder, value: JsonValue) {
        when (value) {
            is JsonValue.Obj -> {
                out.append('{')
                value.fields.entries.forEachIndexed { i, (key, child) ->
                    if (i > 0) out.append(',')
                    appendString(out, key)
                    out.append(':')
                    append(out, child)
                }
                out.append('}')
            }
            is JsonValue.Arr -> {
                out.append('[')
                value.items.forEachIndexed { i, child ->
                    if (i > 0) out.append(',')
                    append(out, child)
                }
                out.append(']')
            }
            is JsonValue.Str -> appendString(out, value.value)
            is JsonValue.Num -> {
                // 整数不带小数点：version/displayMs 之类保持人类可读、diff 友好。
                val d = value.value
                if (d == Math.floor(d) && !d.isInfinite() && Math.abs(d) < 1e15) {
                    out.append(d.toLong())
                } else {
                    out.append(d)
                }
            }
            is JsonValue.Bool -> out.append(if (value.value) "true" else "false")
            JsonValue.Null -> out.append("null")
        }
    }

    private fun appendString(out: StringBuilder, text: String) {
        out.append('"')
        for (c in text) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else ->
                    if (c < ' ') out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else out.append(c)
            }
        }
        out.append('"')
    }

    // ── 读 ────────────────────────────────────────────────────────────

    fun parse(text: String): JsonValue {
        val parser = Parser(text)
        val value = parser.value()
        parser.skipSpace()
        require(parser.atEnd()) { "JSON 尾部有多余内容（位置 ${parser.position()}）" }
        return value
    }

    /** 容错解析：坏的 JSON 不抛出，交回 null（调用方回退默认池）。 */
    fun parseOrNull(text: String): JsonValue? = runCatching { parse(text) }.getOrNull()

    private class Parser(private val text: String) {
        private var i = 0

        fun atEnd() = i >= text.length

        fun position() = i

        fun skipSpace() {
            while (i < text.length && text[i].isWhitespace()) i++
        }

        fun value(): JsonValue {
            skipSpace()
            require(i < text.length) { "JSON 意外结束" }
            return when (val c = text[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> JsonValue.Str(string())
                't', 'f' -> bool()
                'n' -> { literal("null"); JsonValue.Null }
                else -> if (c == '-' || c.isDigit()) number() else error("非法字符 '$c'（位置 $i）")
            }
        }

        private fun obj(): JsonValue.Obj {
            expect('{')
            val fields = LinkedHashMap<String, JsonValue>()
            skipSpace()
            if (peek() == '}') { i++; return JsonValue.Obj(fields) }
            while (true) {
                skipSpace()
                val key = string()
                skipSpace()
                expect(':')
                fields[key] = value()
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> { i++; return JsonValue.Obj(fields) }
                    else -> error("对象缺 ',' 或 '}'（位置 $i）")
                }
            }
        }

        private fun arr(): JsonValue.Arr {
            expect('[')
            val items = ArrayList<JsonValue>()
            skipSpace()
            if (peek() == ']') { i++; return JsonValue.Arr(items) }
            while (true) {
                items += value()
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    ']' -> { i++; return JsonValue.Arr(items) }
                    else -> error("数组缺 ',' 或 ']'（位置 $i）")
                }
            }
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                require(i < text.length) { "字符串未闭合" }
                when (val c = text[i++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        require(i < text.length) { "转义未完成" }
                        when (val e = text[i++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                require(i + 4 <= text.length) { "\\u 需要 4 位十六进制" }
                                out.append(text.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> error("未知转义 '\\$e'")
                        }
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun number(): JsonValue.Num {
            val start = i
            if (peek() == '-') i++
            while (i < text.length && (text[i].isDigit() || text[i] == '.' ||
                    text[i] == 'e' || text[i] == 'E' || text[i] == '+' || text[i] == '-')) i++
            return JsonValue.Num(text.substring(start, i).toDoubleOrNull() ?: error("非法数字（位置 $start）"))
        }

        private fun bool(): JsonValue.Bool = when {
            text.startsWith("true", i) -> { i += 4; JsonValue.Bool(true) }
            text.startsWith("false", i) -> { i += 5; JsonValue.Bool(false) }
            else -> error("非法字面量（位置 $i）")
        }

        private fun literal(word: String) {
            require(text.startsWith(word, i)) { "期望 '$word'（位置 $i）" }
            i += word.length
        }

        private fun peek(): Char? = if (i < text.length) text[i] else null

        private fun expect(c: Char) {
            skipSpace()
            require(peek() == c) { "期望 '$c' 实际 '${peek()}'（位置 $i）" }
            i++
        }
    }
}

// ── 取值便捷扩展（全部容错，缺字段回退默认）────────────────────────────

fun JsonValue?.field(name: String): JsonValue? = (this as? JsonValue.Obj)?.fields?.get(name)

fun JsonValue?.stringField(name: String): String? = (field(name) as? JsonValue.Str)?.value

fun JsonValue?.boolField(name: String, fallback: Boolean): Boolean =
    (field(name) as? JsonValue.Bool)?.value ?: fallback

fun JsonValue?.intField(name: String, fallback: Int): Int =
    (field(name) as? JsonValue.Num)?.value?.toInt() ?: fallback

fun JsonValue?.doubleField(name: String, fallback: Double): Double =
    (field(name) as? JsonValue.Num)?.value ?: fallback

fun JsonValue?.arrayField(name: String): List<JsonValue> =
    (field(name) as? JsonValue.Arr)?.items ?: emptyList()

fun JsonValue?.stringListField(name: String): List<String> =
    arrayField(name).mapNotNull { (it as? JsonValue.Str)?.value }