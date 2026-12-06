package com.bigfish.dshpet.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 气泡时长跟着音频走（用户 2026-10-31 定案）。
 *
 * 原话：「把 bubbleUntil（气泡结束时间）改成跟着音频走（也就是 max(字估算, 音频时长)）。
 * 这样，用户看到的效果是：声音念完的那一刻，气泡刚好消失；如果音频比较长，
 * 气泡就多挂一会儿，**绝对不要出现"字没了声音还在半空飘"的惊悚感**。」
 */
class BubbleDurationTest {

    @Test
    fun `long audio extends the bubble`() {
        // 4 个字估算 720ms，但音频 5 秒 → 气泡必须挂 5 秒
        assertEquals(5_000L, DurationProvider.bubbleMs("一二三四", audioMs = 5_000L))
    }

    @Test
    fun `short audio does not shrink the bubble below the estimate`() {
        val estimate = DurationProvider.estimate("一二三四五六七八九十")
        assertEquals(estimate, DurationProvider.bubbleMs("一二三四五六七八九十", audioMs = 900L))
    }

    @Test
    fun `no audio falls back to the estimate`() {
        assertEquals(
            DurationProvider.estimate("你好"),
            DurationProvider.bubbleMs("你好", audioMs = null),
        )
    }

    @Test
    fun `zero or negative audio is ignored`() {
        val estimate = DurationProvider.estimate("你好")
        assertEquals(estimate, DurationProvider.bubbleMs("你好", audioMs = 0L))
        assertEquals(estimate, DurationProvider.bubbleMs("你好", audioMs = -100L))
    }

    /** 这轮修 bug 的核心：长音频不能被 15 秒上限截断，否则又变回"字先没了"。 */
    @Test
    fun `long audio is not clamped by the text estimate cap`() {
        val bubble = DurationProvider.bubbleMs("短句", audioMs = 25_000L)
        assertEquals("25 秒的音频就该挂 25 秒", 25_000L, bubble)
        assertTrue("必须超过纯文字的 MAX_MS", bubble > DurationProvider.MAX_MS)
    }

    @Test
    fun `empty text with audio still shows the bubble`() {
        assertEquals(3_000L, DurationProvider.bubbleMs("", audioMs = 3_000L))
    }

    @Test
    fun `nothing at all still yields the minimum`() {
        assertEquals(DurationProvider.MIN_MS, DurationProvider.bubbleMs("", null))
    }

    @Test
    fun `bubble is never shorter than the estimate`() {
        val samples = listOf("嗯", "你好呀", "今天天气真不错啊", "这是一段比较长的话用来测试估算")
        for (text in samples) {
            val estimate = DurationProvider.estimate(text)
            assertTrue(
                "有音频时气泡也不能短于字数估算：$text",
                DurationProvider.bubbleMs(text, audioMs = 500L) >= estimate,
            )
        }
    }
}