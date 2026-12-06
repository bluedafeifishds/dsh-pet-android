package com.bigfish.dshpet.tts

import android.util.Log

/**
 * 首尾静音修剪（从 `TtsPipeline.trimSilence` 抽出，dsh173）。
 *
 * 抽出的唯一目的：**让这段有事故历史的逻辑可以被 JVM 单测直接锁住**。
 * 它是纯函数（`FloatArray` 进、`FloatArray` 出），除了 [Log] 之外零 Android 依赖。
 *
 * ## 事故（2026-11-19，UB-37 塌缩）
 *
 * 原实现用**绝对**阈值 `0.08` 判断"这一帧响不响"，隐含假设"音频峰值接近 1.0"。
 * 参考音频偏轻时（`greet2.ogg` peak 0.203 / `family2.ogg` peak 0.140），生成输出同样偏轻，
 * 整句绝大多数 20ms 帧的 peak 都低于 0.08 ⇒ 一句 3.25 秒被裁成 **210ms** ⇒
 * 用户听到「点了台词几乎没声音」。日志原文：
 *
 * ```
 * trim scan: head=440ms tail=2600ms (threshold=0.08, 3.25s total)
 * vits samples=4160     ← 0.13 秒
 * ```
 *
 * ## 现在的规则
 *
 * `阈值 = min(整句峰值 × relRatio, absCap)`
 * - 正常响度（峰值 ≈ 1.0）时 `1.0 × 0.08 = 0.08` ⇒ **与旧行为逐位等价**，老场景零回归；
 * - 整句偏轻时阈值等比下降，不会"因为都轻就全裁掉"。
 *
 * 外加保底：裁完不足原长 [MIN_KEEP_RATIO] ⇒ **放弃裁剪、原样返回**。
 * 取舍很明确：宁可留一声开头的噪声，也不能把整句切成一声"嗯"。
 */
internal object SilenceTrimmer {

    /** 20ms 一帧（与采样率无关的比例）。 */
    private const val FRAMES_PER_SECOND = 50

    /** 裁完至少要保留原长的这个比例，否则放弃裁剪。 */
    const val MIN_KEEP_RATIO = 0.2f

    /** 头部保留（避免切掉字头）。 */
    private const val HEAD_KEEP_FRAMES = 3 / 2

    /** 尾部保留（避免切掉尾音）。 */
    private const val TAIL_KEEP_FRAMES = 3

    /**
     * @param pcm 单声道 PCM
     * @param sr 采样率
     * @param absCap 绝对是上限阈值（正常响度下的等价锚点）
     * @param relRatio 相对于整句峰值的比例
     */
    fun trim(pcm: FloatArray, sr: Int, absCap: Float, relRatio: Float, tag: String): FloatArray {
        val win = sr / FRAMES_PER_SECOND // 20ms
        if (pcm.size < win * 3) return pcm

        var globalPeak = 0f
        for (v in pcm) {
            val a = if (v < 0) -v else v
            if (a > globalPeak) globalPeak = a
        }
        val threshold = (globalPeak * relRatio).coerceAtMost(absCap)

        fun loud(start: Int): Boolean {
            var peak = 0f
            var i = start
            val end = minOf(start + win, pcm.size)
            while (i < end) {
                val a = if (pcm[i] < 0) -pcm[i] else pcm[i]
                if (a > peak) peak = a
                i++
            }
            return peak > threshold
        }

        var head = 0
        while (head + win < pcm.size && !loud(head)) head += win
        var tail = pcm.size
        while (tail - win > head && !loud(tail - win)) tail -= win

        // ⚠️ `total` 用毫秒打印。旧格式 `pcm.size % SR / 100` 是错的（取的是百分秒的千位），
        // 2026-11-19 之前所有 `trim scan ... total` 数值都不可用于反推时长。
        Log.i(
            tag,
            "trim scan: head=${head * 1000 / sr}ms tail=${(pcm.size - tail) * 1000 / sr}ms " +
                "(peak=$globalPeak thr=$threshold, ${pcm.size * 1000 / sr}ms total)",
        )

        head = (head - win * HEAD_KEEP_FRAMES).coerceAtLeast(0)
        tail = (tail + win * TAIL_KEEP_FRAMES).coerceAtMost(pcm.size)

        val kept = tail - head
        if (kept < pcm.size * MIN_KEEP_RATIO) {
            Log.w(tag, "trim silence: 裁切过度（剩 ${kept * 1000 / sr}ms / 原 ${pcm.size * 1000 / sr}ms），放弃")
            return pcm
        }
        if (kept < win * 5) {
            Log.i(tag, "trim silence: skipped (would leave only ${kept * 1000 / sr}ms)")
            return pcm
        }
        if (kept == pcm.size) {
            Log.i(tag, "trim silence: nothing to cut at threshold=$threshold")
            return pcm
        }
        Log.i(tag, "trim silence: cut ${head * 1000 / sr}ms head, ${(pcm.size - tail) * 1000 / sr}ms tail")
        return pcm.copyOfRange(head, tail)
    }
}
