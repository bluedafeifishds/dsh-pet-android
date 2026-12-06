package com.bigfish.dshpet.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 音频抢占规则（P3.1 第 6、7 条清债指令）。
 *
 * 这张表就是用户口述的规则，逐行钉死：
 * 高优先级打断低优先级 = 先彻底销毁再播；
 * 同级别或更低 = 丢弃新的；**任何情况下都没有"恢复/续播"这个选项**。
 */
class VoiceArbitrationTest {

    private val low = VoiceArbitration.Priority.LOW
    private val high = VoiceArbitration.Priority.HIGH

    @Test
    fun `idle channel plays immediately`() {
        assertEquals(
            VoiceArbitration.Verdict.PLAY,
            VoiceArbitration.decide(high, playing = null, busy = false),
        )
        assertEquals(
            VoiceArbitration.Verdict.PLAY,
            VoiceArbitration.decide(low, playing = null, busy = false),
        )
    }

    @Test
    fun `finished audio does not block the next one`() {
        // 上一段已经播完（busy=false）时，即便优先级相同也照常播。
        assertEquals(
            VoiceArbitration.Verdict.PLAY,
            VoiceArbitration.decide(low, playing = low, busy = false),
        )
    }

    @Test
    fun `click interrupts ramble`() {
        assertEquals(
            VoiceArbitration.Verdict.STOP_THEN_PLAY,
            VoiceArbitration.decide(high, playing = low, busy = true),
        )
    }

    @Test
    fun `automatic speech never interrupts anything`() {
        // 自动顶自动：直接丢弃新的（用户第 7 条）。
        assertEquals(
            VoiceArbitration.Verdict.DISCARD,
            VoiceArbitration.decide(low, playing = low, busy = true),
        )
        // 自动也不能顶掉正在播的用户互动。
        assertEquals(
            VoiceArbitration.Verdict.DISCARD,
            VoiceArbitration.decide(low, playing = high, busy = true),
        )
    }

    @Test
    fun `same level interaction does not stack on itself`() {
        // 连点两下也只响一声，不重叠轰炸。
        assertEquals(
            VoiceArbitration.Verdict.DISCARD,
            VoiceArbitration.decide(high, playing = high, busy = true),
        )
    }

    @Test
    fun `there is no resume verdict`() {
        // 文档级约束：枚举里只能有三种裁决。加第四种（比如 RESUME）这条会红。
        assertEquals(
            listOf("DISCARD", "PLAY", "STOP_THEN_PLAY"),
            VoiceArbitration.Verdict.entries.map { it.name }.sorted(),
        )
    }
}