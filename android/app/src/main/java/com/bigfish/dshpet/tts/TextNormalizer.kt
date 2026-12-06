package com.bigfish.dshpet.tts

/**
 * 极简文本归一化（TN）：**只做「阿拉伯数字逐位读成汉字」这一件事**。
 *
 * 为什么只做这一条（dsh171，用户实测反馈）：
 * 用户写「2026」时，旧 `textToIds` 里 `2026` 四个字符在 `charPhones`/`punctPhones` 里都没有，
 * 被 `?: continue` **静默跳过** —— 句子里凭空少一段，合成出来当然不对。
 * `TtsPipeline.textToIds` 的注释自己也写着「丐版不做 normalize」，这就是那个缺口。
 *
 * 为什么不做「10 → 十 / 100 → 一百」这类数值读法：
 * - 按位读（「二零二六」）在口语里能听懂，且**不会引新歧义**；
 * - 数值读法要处理「0 在中间/结尾」「十几」「两百/两万」等一堆特例，
 *   一次性做进来极容易引入比缺口更糟的 bug。
 * **宁可少做一项，也不留半成品。**
 *
 * 纯函数、零 Android 依赖，可直接 JVM 单测。
 */
internal object TextNormalizer {

    private val DIGITS = charArrayOf('零', '一', '二', '三', '四', '五', '六', '七', '八', '九')

    /**
     * 把文本里的 `0-9` 逐位替换成汉字。其余字符（含全角数字、英文、标点）**原样保留**。
     *
     * 例：`2026年` → `二零二六年`；`第7次` → `第七次`；`10` → `一零`（按位，不是"十"）。
     */
    fun digits(text: String): String {
        if (text.isEmpty()) return text
        var needed = false
        for (ch in text) {
            if (ch in '0'..'9') {
                needed = true
                break
            }
        }
        // 绝大多数台词没有数字：直接原样返回，不做任何分配。
        if (!needed) return text
        val sb = StringBuilder(text.length + 8)
        for (ch in text) {
            if (ch in '0'..'9') sb.append(DIGITS[ch - '0']) else sb.append(ch)
        }
        return sb.toString()
    }

    /** 全角数字 `０-９`（U+FF10..U+FF19）也归一成半角，方便 [digits] 统一处理。 */
    fun fullWidth(text: String): String {
        if (text.isEmpty()) return text
        var needed = false
        for (ch in text) {
            if (ch in '\uFF10'..'\uFF19') {
                needed = true
                break
            }
        }
        if (!needed) return text
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch in '\uFF10'..'\uFF19') sb.append('0' + (ch - '\uFF10')) else sb.append(ch)
        }
        return sb.toString()
    }

    /** 入口：先规整全角，再逐位读数字。 */
    fun normalize(text: String): String = digits(fullWidth(text))
}
