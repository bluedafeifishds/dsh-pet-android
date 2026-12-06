package com.bigfish.dshpet.voice

import com.bigfish.dshpet.voice.VoiceArbitration.Priority
import com.bigfish.dshpet.voice.VoiceArbitration.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 音频时长来源（P4.5 第 7 条）。
 *
 * 关键是**优先级不可换**：真实音频时长永远赢，估算是兜底。
 */
class DurationProviderTest {

    @Test
    fun `real audio duration wins`() {
        assertEquals(2_000L, DurationProvider.msFor("很长很长的一句话", realAudioMs = 2_000L))
    }

    @Test
    fun `short audio is clamped up`() {
        assertEquals(
            "太短的气泡看不清",
            DurationProvider.MIN_MS,
            DurationProvider.msFor("嗯", realAudioMs = 100L),
        )
    }

    @Test
    fun `overlong audio is clamped down`() {
        assertEquals(
            DurationProvider.MAX_MS,
            DurationProvider.msFor("x", realAudioMs = 600_000L),
        )
    }

    @Test
    fun `chinese text is estimated by character count`() {
        // 5 个汉字 × 180ms = 900ms
        assertEquals(900L, DurationProvider.estimate("一二三四五"))
    }

    @Test
    fun `punctuation adds a pause`() {
        // 必须用足够长的文本：太短会被 MIN_MS 兜底拉平，比较就失去意义
        val plain = DurationProvider.estimate("一二三四五")
        val paused = DurationProvider.estimate("一二三四五，")
        assertEquals(plain + DurationProvider.PUNCT_PAUSE_MS, paused)
    }

    @Test
    fun `latin text is faster than chinese`() {
        val cjk = DurationProvider.estimate("一二三四五")
        val latin = DurationProvider.estimate("abcdefgh")
        assertEquals(true, latin < cjk)
    }

    @Test
    fun `empty text still gets the minimum`() {
        assertEquals(DurationProvider.MIN_MS, DurationProvider.estimate(""))
    }

    @Test
    fun `whitespace adds nothing`() {
        assertEquals(
            DurationProvider.estimate("你好"),
            DurationProvider.estimate("你 好"),
        )
    }

    @Test
    fun `unknown audio falls back to estimate`() {
        assertEquals(DurationProvider.estimate("一二三"), DurationProvider.msFor("一二三", null))
        assertEquals(DurationProvider.estimate("一二三"), DurationProvider.msFor("一二三", 0L))
    }

    @Test
    fun `negative audio duration falls back`() {
        assertEquals(DurationProvider.estimate("一二三"), DurationProvider.msFor("一二三", -5L))
    }
}

/**
 * 抢占用跟唱例外（P4.5 第 9 条 + 审查文档 §3.1 裁决）。
 *
 * 用户 2026-10-31 定案：「用 `inKaraoke` 在最外层做短路，只要在跟唱，
 * 除了用户手动点击，任何音频都不准插嘴。」
 */
class KaraokeExceptionTest {

    @Test
    fun `karaoke blocks automatic chatter`() {
        assertEquals(
            Verdict.DISCARD,
            VoiceArbitration.decide(Priority.LOW, null, busy = false, inKaraoke = true),
        )
    }

    @Test
    fun `karaoke blocks even when nothing is playing`() {
        // 这条最容易写错：空闲时本应 PLAY，但跟唱期间也不许自动音频插嘴
        assertEquals(
            Verdict.DISCARD,
            VoiceArbitration.decide(Priority.HIGH, null, busy = false, inKaraoke = true),
        )
    }

    @Test
    fun `manual click may interrupt karaoke`() {
        assertEquals(
            "用户手动点击是唯一例外",
            Verdict.PLAY,
            VoiceArbitration.decide(Priority.MANUAL, null, busy = false, inKaraoke = true),
        )
    }

    @Test
    fun `manual click preempts a running karaoke clip`() {
        assertEquals(
            Verdict.STOP_THEN_PLAY,
            VoiceArbitration.decide(Priority.MANUAL, Priority.LOW, busy = true, inKaraoke = true),
        )
    }

    @Test
    fun `without karaoke the normal rules still apply`() {
        assertEquals(Verdict.PLAY, VoiceArbitration.decide(Priority.LOW, null, false))
        assertEquals(Verdict.DISCARD, VoiceArbitration.decide(Priority.LOW, Priority.HIGH, true))
        assertEquals(Verdict.STOP_THEN_PLAY, VoiceArbitration.decide(Priority.HIGH, Priority.LOW, true))
    }

    @Test
    fun `same level discards the newcomer`() {
        assertEquals(Verdict.DISCARD, VoiceArbitration.decide(Priority.HIGH, Priority.HIGH, true))
        assertEquals(Verdict.DISCARD, VoiceArbitration.decide(Priority.MANUAL, Priority.MANUAL, true))
    }

    @Test
    fun `manual outranks high`() {
        assertEquals(
            "用户亲手点的永远最优先",
            Verdict.STOP_THEN_PLAY,
            VoiceArbitration.decide(Priority.MANUAL, Priority.HIGH, true),
        )
    }

    @Test
    fun `there are exactly three verdicts and no pause or queue`() {
        val names = Verdict.entries.map { it.name }.toSet()
        assertEquals(setOf("PLAY", "STOP_THEN_PLAY", "DISCARD"), names)
        assertNotEquals(true, names.any { it.contains("PAUSE") })
        assertNotEquals(true, names.any { it.contains("QUEUE") })
        assertNotEquals(true, names.any { it.contains("RESUME") })
    }

    @Test
    fun `stats count each outcome separately`() {
        VoiceStats.reset()
        VoiceStats.record(Verdict.PLAY)
        VoiceStats.record(Verdict.DISCARD)
        VoiceStats.record(Verdict.STOP_THEN_PLAY)
        val dump = VoiceStats.dump()
        assertEquals(true, dump.contains("play=1"))
        assertEquals(true, dump.contains("discard=1"))
        assertEquals(true, dump.contains("preempt=1"))
    }

    @Test
    fun `karaoke block is counted separately`() {
        VoiceStats.reset()
        VoiceStats.recordKaraokeBlocked()
        assertEquals(true, VoiceStats.dump().contains("karaokeBlocked=1"))
        assertEquals("karaoke-block", VoiceStats.lastVerdict)
    }
}