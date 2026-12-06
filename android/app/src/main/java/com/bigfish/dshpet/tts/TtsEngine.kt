package com.bigfish.dshpet.tts

import kotlin.math.PI
import kotlin.math.sin
import java.io.ByteArrayOutputStream

/**
 * TTS 引擎抽象（dsh125）。**只有 `:tts` 进程里才会实例化**。
 *
 * 现在只有 [FakeTtsEngine]；将来 `gpt-sovits-onnx-rs` 的 JNI 接进来时，新增一个
 * `OnnxTtsEngine` 实现同一个接口即可——AIDL、队列、UI 一行都不用改。
 */
interface TtsEngine {
    fun name(): String
    fun available(): Boolean

    /** 合成 WAV 字节；失败返回 null（不要抛异常，见 [ITtsService.synthesize] 的注释）。 */
    fun synthesize(text: String, voiceId: String): ByteArray?
}

/**
 * 假引擎：合成一段**真实可播放**的正弦提示音 WAV（16kHz / 单声道 / 16bit）。
 *
 * 为什么不是返回空字节：整条链路（队列 → 落盘 → `audioUri` → 播放器）必须能**真跑通**，
 * 空文件会让"能不能播"这件事永远悬着。正弦音至少能证明：文件合法、时长对得上、
 * 播放器能解码、气泡与语音能同步。
 *
 * 时长 = 每个字 0.12 秒，夹在 0.6–6 秒之间；频率 440Hz（A4），音量 0.3（不刺耳）。
 */
class FakeTtsEngine(
    private val sampleRate: Int = 16_000,
    /** 模拟推理耗时（毫秒）。真机验证队列并发/进度条时需要它，别设 0。 */
    private val latencyMs: Long = 280L,
) : TtsEngine {

    override fun name(): String = "fake-sine-${sampleRate / 1000}k"

    override fun available(): Boolean = true

    override fun synthesize(text: String, voiceId: String): ByteArray? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        if (latencyMs > 0) {
            runCatching { Thread.sleep(latencyMs) }
        }
        val seconds = (clean.length * 0.12).coerceIn(0.6, 6.0)
        val samples = (seconds * sampleRate).toInt()
        return wavOf(samples, sampleRate)
    }

    private fun wavOf(samples: Int, rate: Int): ByteArray {
        val pcm = ByteArray(samples * 2)
        val amplitude = (Short.MAX_VALUE * 0.3).toInt()
        for (i in 0 until samples) {
            // 两端各 40ms 淡入淡出：直接硬切会有"咔"声（和 dsh111 音频爆音同一个道理）。
            val fade = (rate * 0.04).toInt()
            val gain = when {
                i < fade -> i.toDouble() / fade
                i > samples - fade -> (samples - i).toDouble() / fade
                else -> 1.0
            }
            val v = (amplitude * gain * sin(2 * PI * 440.0 * i / rate)).toInt().toShort()
            pcm[i * 2] = (v.toInt() and 0xFF).toByte()
            pcm[i * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
        }
        val out = ByteArrayOutputStream(pcm.size + 44)
        fun le32(v: Int) = out.write(byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
        ))
        fun le16(v: Int) = out.write(byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte()))
        out.write("RIFF".toByteArray()); le32(36 + pcm.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(1)
        le32(rate); le32(rate * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(pcm.size); out.write(pcm)
        return out.toByteArray()
    }
}