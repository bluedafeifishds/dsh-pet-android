package com.bigfish.dshpet.tts

import android.content.Context
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 真引擎：加载用户导入的 GPT-SoVITS v2Pro 模型（dsh129 起真正会出声）。
 *
 * ## 目录要求
 * ```
 * filesDir/tts_models/<id>/
 *   manifest.json  dfy_t2s_encoder.onnx  dfy_t2s_fsdec.onnx
 *   dfy_t2s_sdec.onnx  dfy_vits.onnx  shared_weights.bin
 *   ssl.onnx          ← 前置特征模型（tools/export_features.py）
 *   reference.wav     ← 参考音频（32k 单声道 16-bit，决定音色）
 * ```
 *
 * ## 三条红线
 * 1. 主程序**不内置任何权重**（BYOM，版权合规）；
 * 2. 缺件/加载失败一律**静默降级**到假引擎，不闪退；
 * 3. 绝不返回假音频——合成失败就返回 null 并在 `status()` 里写清原因。
 *
 * ## dsh129 修订：这里**不再自己建图**
 * 旧版 init 里先给四图各建一个 session，紧接着 `TtsPipeline.open()` 又建一遍同样的四图，
 * 同一份 579MB 权重被加载两套（上次峰值 3.59GB 的直接原因之一）。
 * 现在本类只做「文件齐不齐 + 交给 pipeline」，session 全生命周期归 [TtsPipeline] 管。
 */
class OnnxTtsEngine(
    private val modelDir: File,
    context: Context? = null,
) : TtsEngine {

    private val pipeline: TtsPipeline?
    private var lastError: String? = null

    init {
        val check = TtsModelStore.check(modelDir)
        val missing = buildList {
            addAll(check.missing)
            // dsh131：单体包只要单图 + 参考音频，**跳过 ssl.onnx**（它是四图 GPT 阶段的前置）。
            if (!check.single) {
                listOf(TtsPipeline.SSL, TtsPipeline.REFERENCE)
                    .forEach { if (!File(modelDir, it).isFile) add(it) }
            }
        }
        if (context == null) {
            lastError = "缺 Context，无法读 assets 音素表"
            pipeline = null
        } else if (missing.isNotEmpty()) {
            lastError = "缺文件：" + missing.joinToString("、")
            pipeline = null
        } else {
            val p = TtsPipeline(context.applicationContext, modelDir)
            if (!p.open()) lastError = p.lastError ?: p.status()
            pipeline = p
        }
        Log.i(TAG, "loaded ${modelDir.name}: pipeline=${pipeline?.ready} err=$lastError")
    }

    /** 管线就绪（文件齐 + 音素表 + 参考音频）即可用；四图在首次合成时才懒加载。 */
    val loaded: Boolean get() = pipeline?.ready == true

    override fun name(): String = "onnx:" + modelDir.name

    override fun available(): Boolean = loaded

    fun status(): String = when {
        pipeline == null -> "onnx ${modelDir.name} 未就绪：${lastError ?: "未知"}"
        loaded -> "onnx ${modelDir.name} 已就绪｜${pipeline.status()}"
        else -> "onnx ${modelDir.name} 未就绪：${pipeline.lastError ?: pipeline.status()}"
    }

    /**
     * 合成一句话，返回 **WAV 字节**（32kHz / 单声道 / 16-bit）。
     *
     * 走 AIDL 跨进程返回，所以必须自带 WAV 头——`AudioStore.writeWav` 在主进程侧只负责落盘。
     */
    override fun synthesize(text: String, voiceId: String): ByteArray? {
        val p = pipeline
        if (p == null || !p.ready) {
            Log.w(TAG, "synthesize refused: ${status()}")
            return null
        }
        val pcm = p.synthesize(text) ?: run {
            lastError = p.lastError
            Log.w(TAG, "synthesize returned null: $lastError")
            return null
        }
        if (pcm.isEmpty()) {
            lastError = "合成结果为空"
            return null
        }
        return pcmToWav(pcm, TtsPipeline.SR)
    }

    /** 最近一次合成的分段耗时（探针落盘用）。 */
    fun lastTiming(): String = pipeline?.lastTiming.orEmpty()

    /**
     * dsh173：最近一次合成的语义码个数；`-1` = 没成功过。
     *
     * `codes == [TtsPipeline.MAX_STEPS]` 是「这句被硬截断」的铁证 ——
     * 调用方据此判断 UB-30，不需要任何"多少字会打满"的预测。
     */
    fun lastCodes(): Int = pipeline?.lastCodes ?: -1

    /** 空闲回收四图（服务侧定时调用）。 */
    fun releaseIdle() {
        pipeline?.releaseGraphs()
    }

    /** Float PCM [-1,1] → 16-bit WAV 字节。 */
    private fun pcmToWav(pcm: FloatArray, sampleRate: Int): ByteArray {
        val dataLen = pcm.size * 2
        val out = ByteArrayOutputStream(44 + dataLen)
        fun le32(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        fun le16(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        }
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        le32(36 + dataLen)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        le32(16); le16(1); le16(1); le32(sampleRate); le32(sampleRate * 2); le16(2); le16(16)
        out.write("data".toByteArray(Charsets.US_ASCII))
        le32(dataLen)
        for (v in pcm) {
            val s = (v.coerceIn(-1f, 1f) * 32767f).toInt()
            le16(s and 0xFFFF)
        }
        return out.toByteArray()
    }

    fun close() {
        pipeline?.close()
    }

    private companion object {
        const val TAG = "OnnxTtsEngine"
    }
}
