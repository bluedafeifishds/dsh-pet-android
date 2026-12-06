package com.bigfish.dshpet.tts

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Kaldi 风格 fbank（`sv.onnx` 的输入备料）。
 *
 * 为什么要在 Kotlin 里实现：导出 `sv.onnx` 时 `torchaudio.compliance.kaldi.fbank` 内部走
 * `aten::fft_rfft`，**opset 17 不支持**（`UnsupportedOperatorError`）。所以图上只保留
 * ERes2NetV2 主干，输入改成 `feat[1,1,80,T]`，fbank 由这里算。
 *
 * 参数与 `torchaudio.compliance.kaldi.fbank` 逐项对齐（见 `tools/export_features.py` 的 manifest）：
 * 16kHz / 25ms 帧 / 10ms 移 / povey 窗 / 去直流 / 预加重 0.97 / 2 的幂补零(512) /
 * mel 80 bins / low 20Hz / high = Nyquist / 自然对数 / snip_edges。
 *
 * 对齐校验：合成信号 fbank 已与 torchaudio 逐帧比对（见 progress_tts.md §82.4）。
 */
object KaldiFbank {

    const val NUM_BINS = 80
    const val SR = 16000

    private const val FRAME_LEN = 400        // 25ms @16k
    private const val FRAME_SHIFT = 160      // 10ms @16k
    private const val FFT_SIZE = 512         // 400 补到 2 的幂
    private const val NUM_FFT_BINS = FFT_SIZE / 2
    private const val PREEMPHASIS = 0.97
    private const val LOW_FREQ = 20.0

    /** Kaldi 的 log 下限（`std::numeric_limits<float>::epsilon()`）。 */
    private const val EPSILON = 1.1920928955078125e-7

    /** 返回 `frames × numBins` 的 log-mel 能量。 */
    fun compute(pcm: FloatArray, numBins: Int = NUM_BINS): Array<FloatArray> {
        if (pcm.size < FRAME_LEN) return emptyArray()
        val frames = 1 + (pcm.size - FRAME_LEN) / FRAME_SHIFT
        val banks = melBanks(numBins)
        val win = poveyWindow()
        val re = DoubleArray(FFT_SIZE)
        val im = DoubleArray(FFT_SIZE)
        val power = DoubleArray(NUM_FFT_BINS)
        val buf = DoubleArray(FRAME_LEN)
        val out = Array(frames) { FloatArray(numBins) }

        for (f in 0 until frames) {
            val off = f * FRAME_SHIFT
            var mean = 0.0
            for (n in 0 until FRAME_LEN) {
                val v = pcm[off + n].toDouble()
                buf[n] = v
                mean += v
            }
            mean /= FRAME_LEN
            for (n in 0 until FRAME_LEN) buf[n] -= mean
            // 预加重：Kaldi 对首元素做 (1-c) 缩放，其余做 x[n] - c*x[n-1]
            for (n in FRAME_LEN - 1 downTo 1) buf[n] -= PREEMPHASIS * buf[n - 1]
            buf[0] -= PREEMPHASIS * buf[0]

            java.util.Arrays.fill(re, 0.0)
            java.util.Arrays.fill(im, 0.0)
            for (n in 0 until FRAME_LEN) re[n] = buf[n] * win[n]
            fft(re, im)
            for (k in 0 until NUM_FFT_BINS) power[k] = re[k] * re[k] + im[k] * im[k]

            for (b in 0 until numBins) {
                val w = banks[b]
                var energy = 0.0
                for (k in 0 until NUM_FFT_BINS) energy += power[k] * w[k]
                out[f][b] = ln(max(energy, EPSILON)).toFloat()
            }
        }
        return out
    }

    /** povey 窗：`(0.5 - 0.5*cos(2πi/(N-1)))^0.85`。 */
    private fun poveyWindow(): DoubleArray = DoubleArray(FRAME_LEN) { i ->
        Math.pow(0.5 - 0.5 * cos(2.0 * PI * i / (FRAME_LEN - 1)), 0.85)
    }

    /**
     * mel 三角滤波器（**在 mel 域做三角**，与 torchaudio 一致；不是先取整到 bin 再插值）。
     *
     * `high_freq = 0` 在 Kaldi 里表示 Nyquist。
     */
    private fun melBanks(numBins: Int): Array<DoubleArray> {
        val fftBinWidth = SR.toDouble() / FFT_SIZE
        val melLow = melScale(LOW_FREQ)
        val melHigh = melScale(SR / 2.0)
        val delta = (melHigh - melLow) / (numBins + 1)
        val melFreqs = DoubleArray(NUM_FFT_BINS) { melScale(fftBinWidth * it) }
        return Array(numBins) { i ->
            val left = melLow + i * delta
            val center = melLow + (i + 1) * delta
            val right = melLow + (i + 2) * delta
            DoubleArray(NUM_FFT_BINS) { k ->
                val up = (melFreqs[k] - left) / (center - left)
                val down = (right - melFreqs[k]) / (right - center)
                max(0.0, min(up, down))
            }
        }
    }

    private fun melScale(hz: Double): Double = 1127.0 * ln(1.0 + hz / 700.0)

    /** 迭代基 2 FFT（就地，长度 2 的幂），与 TtsPipeline 里那份同源。 */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang)
            val wi = kotlin.math.sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]
                    val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr
                    im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr
                    im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
