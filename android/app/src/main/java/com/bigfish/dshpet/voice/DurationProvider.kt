package com.bigfish.dshpet.voice

/**
 * 音频时长来源（P4.5 第 7 条）。
 *
 * ## 为什么需要它
 * 审查文档 §5 表第 7 条点名的缺口：「音频时长来源要统一（合成完成即知 / 播放回调 /
 * 无 TTS 时按字数估算）」。在这之前，服务的 `showPhrase(text, durationMs)` 由**调用方**
 * 各自拍一个数字，于是同一个气泡在 TTS 开/关时长度完全不同。
 *
 * ## 优先级（**顺序不可换**）
 * 1. **真实音频时长**（`SoundPool.load` 完成前可用 `MediaMetadataRetriever`，或合成器直接给）
 * 2. **按字数估算**（无 TTS / 无录音时的兜底）
 *
 * 绝不用"气泡显示时长"反推音频时长——那是第 8 条的 bug 本体。
 */
object DurationProvider {

    /** 中文：正常语速约 5–6 字/秒 → 180ms/字。 */
    const val CJK_MS_PER_CHAR = 180L

    /** 拉丁字符按音节近似，比中文快。 */
    const val LATIN_MS_PER_CHAR = 70L

    /** 标点会带来停顿。 */
    const val PUNCT_PAUSE_MS = 250L

    /** 再短的台词也要看得清。 */
    const val MIN_MS = 800L

    /** 上限：超长文本不许把气泡钉在屏幕上一分钟。 */
    const val MAX_MS = 15_000L

    /**
     * 这条台词应该持续多久。
     *
     * @param realAudioMs 已知的真实音频时长（`null` = 不知道，走估算）
     */
    fun msFor(text: String, realAudioMs: Long? = null): Long {
        if (realAudioMs != null && realAudioMs > 0) {
            return realAudioMs.coerceIn(MIN_MS, MAX_MS)
        }
        return estimate(text)
    }

    /**
     * **气泡**应该挂多久（用户 2026-10-31 定案）。
     *
     * = `max(字数估算, 音频时长)`。效果是「声音念完的那一刻，气泡刚好消失」；
     * 音频长气泡就多挂一会儿，绝不出现「字没了声音还在半空飘」的惊悚感。
     *
     * **刻意不套 [MAX_MS] 上限**：那条上限是给"纯文字台词"防呆的，
     * 一旦让音频也受它约束，长音频又会变回"字先没了" —— 正是这轮要修的 bug。
     * 音频长度本身受 [DurationOf] 的 30s 解析上限约束，不需要在气泡侧再夹一次。
     */
    fun bubbleMs(text: String, audioMs: Long?): Long {
        val estimate = estimate(text)
        val audio = audioMs?.takeIf { it > 0 } ?: 0L
        return maxOf(estimate, audio).coerceAtLeast(MIN_MS)
    }

    /** 按字数估算。空串返回 [MIN_MS]。 */
    fun estimate(text: String): Long {
        if (text.isEmpty()) return MIN_MS
        var total = 0L
        for (ch in text) {
            total += when {
                isCjk(ch) -> CJK_MS_PER_CHAR
                isPunctuation(ch) -> PUNCT_PAUSE_MS
                ch.isWhitespace() -> 0L
                else -> LATIN_MS_PER_CHAR
            }
        }
        return total.coerceIn(MIN_MS, MAX_MS)
    }

    private fun isCjk(ch: Char): Boolean =
        ch.code in 0x4E00..0x9FFF ||      // 基本汉字
            ch.code in 0x3400..0x4DBF ||  // 扩展 A
            ch.code in 0xF900..0xFAFF ||  // 兼容汉字
            ch.code in 0x3040..0x30FF     // 日文假名（素材里有）

    private fun isPunctuation(ch: Char): Boolean =
        ch in "，。！？；：、…—,.!?;:" || ch == '\n'
}