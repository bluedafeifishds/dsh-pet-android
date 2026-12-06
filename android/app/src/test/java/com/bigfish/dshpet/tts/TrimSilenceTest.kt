package com.bigfish.dshpet.tts


import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `trimSilence` 的回归锁（dsh172/173）。
 *
 * 事故：`SILENCE_ABS_CAP = 0.08f` 是**绝对幅度阈值**，隐含假设"音频峰值接近 1.0"。
 * 参考音频偏轻（`greet2.ogg` peak 0.203）⇒ 生成输出同样偏轻 ⇒ 整句绝大多数 20ms 帧
 * 的 peak 都低于 0.08 ⇒ `trimSilence` 把一句 3.25 秒裁成 **210ms** ⇒
 * 用户听到「点了台词几乎没声音」。日志原文：
 *
 * ```
 * trim scan: head=440ms tail=2600ms (threshold=0.08, 3.25s total)
 * vits samples=4160      ← 0.13 秒
 * ```
 *
 * 修法：阈值 = `min(整句峰值 × SILENCE_REL_RATIO, SILENCE_ABS_CAP)`。
 * **两条锁**：①正常响度下与旧行为逐位等价（不许回归）；②整句偏轻时不许被吃掉。
 */
class TrimSilenceTest {

    private val sr = 32000
    private val win = sr / 50 // 20ms，与实现里一致

    /** 造一段：[leadMs] 极低幅噪声 + [bodyMs] 满幅方波 + [tailMs] 极低幅噪声。 */
    private fun pcm(leadMs: Int, bodyMs: Int, tailMs: Int, bodyAmp: Float, noiseAmp: Float): FloatArray {
        val lead = sr * leadMs / 1000
        val body = sr * bodyMs / 1000
        val tail = sr * tailMs / 1000
        val out = FloatArray(lead + body + tail)
        var i = 0
        while (i < lead) {
            out[i] = if ((i / 80) % 2 == 0) noiseAmp else -noiseAmp
            i++
        }
        val end = lead + body
        while (i < end) {
            out[i] = if ((i / 80) % 2 == 0) bodyAmp else -bodyAmp
            i++
        }
        while (i < out.size) {
            out[i] = if ((i / 80) % 2 == 0) noiseAmp else -noiseAmp
            i++
        }
        return out
    }

    @Test
    fun `normal peak keeps the old behaviour`() {
        // 峰值 = 1.0 ⇒ 相对阈值 = min(1.0 * 0.08, 0.08) = 0.08，与旧逻辑完全一致。
        // 500ms 噪声 + 1000ms 满幅 + 500ms 噪声，噪声幅 0.001 远低于 0.08。
        val input = pcm(leadMs = 500, bodyMs = 1000, tailMs = 500, bodyAmp = 1.0f, noiseAmp = 0.001f)
        val out = SilenceTrimmer.trim(input, 32000, 0.08f, 0.08f, "test")

        // 裁掉首尾噪声（保留 30ms 前导 / 60ms 尾），结果应接近 1000ms + 90ms 余量。
        val outMs = out.size * 1000 / sr
        assertTrue("应裁到 ~1090ms 以内，实际 ${outMs}ms", outMs in 1000..1150)
        assertTrue("不应超过原长", out.size <= input.size)
    }

    @Test
    fun `quiet sentence is not eaten`() {
        // **今晚这个 bug 的回归锁**：整句峰值只有 0.065（实测值），
        // 旧逻辑用绝对 0.08 会把几乎所有帧判成静音 ⇒ 裁到 200ms 左右。
        // 新逻辑阈值 = 0.065 * 0.08 ≈ 0.0052，2000ms 的内容必须基本保留。
        val input = pcm(leadMs = 100, bodyMs = 2000, tailMs = 100, bodyAmp = 0.065f, noiseAmp = 0.0005f)
        val out = SilenceTrimmer.trim(input, 32000, 0.08f, 0.08f, "test")

        val ratio = out.size.toDouble() / input.size
        assertTrue("整句偏轻时不许被吃掉（保留率 ${"%.2f".format(ratio)}）", ratio > 0.8)
        val outMs = out.size * 1000 / sr
        assertTrue("至少保留 1900ms，实际 ${outMs}ms", outMs >= 1900)
    }

    @Test
    fun `gives up when trimming would remove too much`() {
        // 只有首 20ms 达峰、其余全是极低幅连续内容：裁完远不足 20% ⇒ 触发保底，原样返回。
        val input = pcm(leadMs = 0, bodyMs = 20, tailMs = 1980, bodyAmp = 1.0f, noiseAmp = 0.0001f)
        val out = SilenceTrimmer.trim(input, 32000, 0.08f, 0.08f, "test")
        assertEquals("裁切过度必须原样返回", input.size, out.size)
    }

    @Test
    fun `very short input is returned untouched`() {
        // < 3 个窗（60ms）直接返回，避免越界/无意义裁剪。
        val input = FloatArray(win / 2) { 0.5f }
        val out = SilenceTrimmer.trim(input, 32000, 0.08f, 0.08f, "test")
        assertEquals(input.size, out.size)
    }
}
