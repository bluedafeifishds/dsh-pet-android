package com.bigfish.dshpet.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * WAV 头解析（dsh205）：把"时长"从元数据手里夺回来。
 *
 * 爆音排查中确认，`MediaMetadataRetriever` 对极短片段与缺元数据的文件都不可靠；
 * 而 WAV 的时长 = `data` 块字节数 ÷ 每秒字节数，是可以精确算出来的。
 * 这里钉住三件事：**算对**、**不猜**（非法结构返回 null）、**不越界**（截断文件按实际长度算）。
 */
class AudioLengthTest {

    /**
     * 造一个合法 PCM WAV 头。
     *
     * @param dataBytes `data` 块声明长度；传 -1 表示写成 0xFFFFFFFF（流式）
     */
    private fun wav(
        channels: Int = 1,
        sampleRate: Long = 16_000L,
        bits: Int = 16,
        dataBytes: Long,
        format: Int = 1,
    ): ByteArray {
        val header = ByteArray(44)
        fun putAscii(offset: Int, text: String) {
            text.forEachIndexed { i, c -> header[offset + i] = c.code.toByte() }
        }
        fun put16(offset: Int, value: Int) {
            header[offset] = (value and 0xFF).toByte()
            header[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        fun put32(offset: Int, value: Long) {
            for (i in 0 until 4) {
                header[offset + i] = ((value shr (8 * i)) and 0xFF).toByte()
            }
        }
        putAscii(0, "RIFF")
        put32(4, 36L + dataBytes)
        putAscii(8, "WAVE")
        putAscii(12, "fmt ")
        put32(16, 16L)
        put16(20, format)
        put16(22, channels)
        put32(24, sampleRate)
        put32(28, sampleRate * channels * (bits / 8))
        put16(32, channels * (bits / 8))
        put16(34, bits)
        putAscii(36, "data")
        put32(40, if (dataBytes < 0) 0xFFFF_FFFFL else dataBytes)
        return header
    }

    /** 文件总长 = 头 44B + data 字节。 */
    private fun lengthOf(header: ByteArray, dataBytes: Long): Long = 44L + dataBytes

    @Test
    fun computesExactMillisFromTheDataChunk() {
        // 16kHz / 单声道 / 16bit ⇒ 每秒 32,000 字节。
        val oneSecond = wav(dataBytes = 32_000L)
        assertEquals(1_000L, AudioLength.wavMillis(oneSecond, lengthOf(oneSecond, 32_000L)))

        val tenth = wav(dataBytes = 3_200L)
        assertEquals("100ms 的碎片必须算得出真时长", 100L, AudioLength.wavMillis(tenth, lengthOf(tenth, 3_200L)))

        val stereo = wav(channels = 2, dataBytes = 64_000L)
        assertEquals(
            "双声道每秒 64,000 字节",
            1_000L,
            AudioLength.wavMillis(stereo, lengthOf(stereo, 64_000L)),
        )
    }

    @Test
    fun streamingLengthFallsBackToTheRealFileSize() {
        val streaming = wav(dataBytes = -1L)
        // 流式头（0xFFFFFFFF）必须按真实文件长度算，不能拿 4G 去算。
        assertEquals(500L, AudioLength.wavMillis(streaming, 44L + 16_000L))
    }

    @Test
    fun aTruncatedDataChunkUsesTheRealFileSize() {
        val declared = wav(dataBytes = 320_000L)
        // 头声明 10 秒，文件只有 1 秒的字节 ⇒ 按实际长度算 1 秒。
        assertEquals(1_000L, AudioLength.wavMillis(declared, 44L + 32_000L))
    }

    @Test
    fun parsesTheRealShortClipTakenFromTheDevice() {
        // 这个文件是**从 GT2 的 files/audio/ 里原样取回来的**（32kHz 单声道 40ms）：
        // 旧实现把 <200ms 的读数当"读失败"退回 4000ms，尾部淡出被排到 4 秒后 ⇒ 片段
        // 早在自然结束处收尾 ⇒ 爆音。这里钉住"真实文件能算出 40ms"，不再是构造数据。
        val bytes = javaClass.classLoader!!.getResourceAsStream("audio/short-40ms.wav")
            ?.use { it.readBytes() }
            ?: error("测试资源缺失：audio/short-40ms.wav")
        val header = bytes.copyOf(minOf(bytes.size, AudioLength.HEADER_BYTES))
        val millis = AudioLength.wavMillis(header, bytes.size.toLong())
        assertEquals("真实 40ms 片段必须算出 40ms（不是 4000）", 40L, millis)
        assertEquals("40ms 片段的淡出窗口", 13L, com.bigfish.dshpet.AudioFade.fadeWindow(millis!!))
    }

    @Test
    fun refusesToGuessOnInvalidInput() {
        assertNull("不是 RIFF", AudioLength.wavMillis(ByteArray(44), 44L))
        assertNull("头太短", AudioLength.wavMillis(ByteArray(10), 10L))
        assertNull("不是 WAVE", AudioLength.wavMillis(wav(dataBytes = 32_000L).also { it[8] = 'X'.code.toByte() }, 32_044L))

        val adpcm = wav(dataBytes = 32_000L, format = 2)
        assertNull("ADPCM 的字节÷率不是时长，不许猜", AudioLength.wavMillis(adpcm, lengthOf(adpcm, 32_000L)))

        val noData = wav(dataBytes = 32_000L).also {
            // 把 data 块 id 改坏 ⇒ 找不到 data，必须返回 null 而不是用文件长度兜底。
            it[36] = 'x'.code.toByte()
        }
        assertNull("找不到 data 块", AudioLength.wavMillis(noData, lengthOf(noData, 32_000L)))
    }
}
