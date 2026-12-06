package com.bigfish.dshpet.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 假引擎（dsh125）：它产出的必须是**合法可播的 WAV**，否则整条链路（队列→落盘→播放器）
 * 验不出真问题。所以这里钉的是字节级契约，不是"差不多有输出"。
 */
class FakeTtsEngineTest {

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    @Test
    fun `empty text produces nothing`() {
        val engine = FakeTtsEngine(latencyMs = 0)
        assertNull(engine.synthesize("", "v"))
        assertNull(engine.synthesize("   ", "v"))
    }

    @Test
    fun `output is a legal 16k mono 16bit wav`() {
        val engine = FakeTtsEngine(latencyMs = 0)
        val wav = engine.synthesize("你好", "v")
        assertNotNull(wav)
        val b = wav!!
        assertEquals("RIFF", String(b, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(b, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(b, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(b, 36, 4, Charsets.US_ASCII))
        assertEquals("PCM", 1, le16(b, 20))
        assertEquals("单声道", 1, le16(b, 22))
        assertEquals("采样率", 16_000, le32(b, 24))
        assertEquals("位深", 16, le16(b, 34))
        // RIFF 长度 = 文件长度 - 8
        assertEquals(b.size - 8, le32(b, 4))
        // data 长度 = 文件长度 - 44
        assertEquals(b.size - 44, le32(b, 40))
    }

    @Test
    fun `duration grows with text length and is clamped`() {
        val engine = FakeTtsEngine(latencyMs = 0)
        fun seconds(text: String): Int {
            val wav = engine.synthesize(text, "v")!!
            return (wav.size - 44) / 2 / 16_000
        }
        assertEquals("最短 0.6 秒", 0, seconds("嗨"))
        assertTrue("长句更长", seconds("这是一句很长很长的台词用来测试时长随字数增长") >
            seconds("短句"))
        assertTrue("上限 6 秒", seconds("啊".repeat(500)) <= 6)
    }

    @Test
    fun `engine identifies itself`() {
        assertEquals("fake-sine-16k", FakeTtsEngine().name())
        assertTrue(FakeTtsEngine().available())
    }
}