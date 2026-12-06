package com.bigfish.dshpet.tts

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.min

/**
 * 内置兜底音色（dsh144）：中文 VITS + 词典 G2P，**全部走项目已有的 ONNX Runtime**。
 *
 * ## 为什么不是 sherpa-onnx 的 AAR
 * 官方并没有发布 Maven AAR（文档里给的是「自己编 .so」或下 release 里的
 * `sherpa-onnx-*-android.tar.bz2`）。而它做的两件事——ONNX 推理、文本转音素——
 * 我们只需要前者：APK 里本来就带 `onnxruntime-android`，中文 VITS 的 G2P 又是
 * **纯词典最长匹配**（`lexicon.txt` 66k 条 + `tokens.txt` 219 个音素），Kotlin 里
 * 一百行就能做完。于是省掉 19MB 原生库和一个新依赖，APK 只增加模型本身。
 *
 * ## 模型
 * `vits-zh-aishell3.int8.onnx`（38MB，Apache-2.0，8kHz，174 个说话人）。
 * 元数据是关键：`add_blank=0`（**不做 0 交织**）、`sample_rate=8000`。
 * 8kHz 是这台设备的"开着就有声"档位；音质档位走「高阶音色包一键下载」。
 *
 * ## 与播放管线的接缝
 * 输出仍然是 **WAV 字节**（8kHz/单声道/16bit），和 [OnnxTtsEngine]、[FakeTtsEngine]
 * 完全同构，所以队列、落盘、`audioUri`、播放器一行都不用改。首尾各加 25ms 淡入淡出，
 * 避免硬切"咔"声（与 [FakeTtsEngine] 里同一处理）。
 */
class VitsZhEngine private constructor(
    private val context: Context,
    private val dir: File,
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val tokenIds: Map<String, Int>,
    private val lexicons: Map<String, IntArray>,
) : TtsEngine {

    private val sampleRate = 8_000

    override fun name(): String = "builtin-zh-vits-8k"

    override fun available(): Boolean = true

    fun status(): String =
        "内置音色就绪｜8kHz｜词表 ${lexicons.size} 条｜音素 ${tokenIds.size} 个"

    override fun synthesize(text: String, voiceId: String): ByteArray? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val ids = textToIds(clean)
        if (ids.size < 3) {
            Log.w(TAG, "too few ids (${ids.size}) for: ${clean.take(20)}")
            return null
        }
        // dsh146：每次合成现读参数（滑块改完下一次生成即生效，不用重启进程）。
        val cfg = BuiltinVoiceConfigStore.load(context)
        val started = System.currentTimeMillis()
        val audio = runCatching { infer(ids, cfg.speed) }
            .onFailure { Log.w(TAG, "infer failed: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull() ?: return null
        if (audio.isEmpty()) return null
        // 音高：模型没有音高输入，只能在输出端移调（重采样 + SOLA 时长补偿）。
        // 先移调再 finish，保证淡入淡出加在最终波形上。
        val shifted = runCatching { pitchShift(audio, sampleRate, cfg.pitch) }
            .onFailure { Log.w(TAG, "pitch shift failed: ${it.javaClass.simpleName}") }
            .getOrDefault(audio)
        val shaped = finish(shifted)
        val wav = wavOf(shaped, sampleRate)
        Log.i(
            TAG,
            "ok ${wav.size}B ids=${ids.size} samples=${shaped.size} " +
                "dur=${"%.2f".format(shaped.size.toFloat() / sampleRate)}s " +
                "speed=${"%.2f".format(cfg.speed)} pitch=${"%+.1f".format(cfg.pitch)}st " +
                "cost=${System.currentTimeMillis() - started}ms",
        )
        return wav
    }

    /** 最长匹配切词（6 字窗口）→ 音素 id。标点转成停顿 `sp`，保证句读不粘。 */
    private fun textToIds(text: String): IntArray {
        val out = ArrayList<Int>(text.length * 3)
        var i = 0
        val sp = tokenIds["sp"] ?: 2
        while (i < text.length) {
            val c = text[i]
            if (c in PAUSES) {
                // 连续标点只留一个停顿；句首标点直接吃掉，避免一开口先静半拍。
                if (out.isNotEmpty() && out.last() != sp) out.add(sp)
                i++
                continue
            }
            var matched = false
            val maxLen = min(6, text.length - i)
            for (len in maxLen downTo 1) {
                val w = text.substring(i, i + len)
                val ids = lexicons[w]
                if (ids != null) {
                    for (id in ids) out.add(id)
                    i += len
                    matched = true
                    break
                }
            }
            if (!matched) {
                // 词表外字符（生僻字/英文/表情）跳过，不让整句失败。
                i++
            }
        }
        while (out.isNotEmpty() && out.last() == sp) out.removeAt(out.size - 1)
        return out.toIntArray()
    }

    private fun infer(ids: IntArray, speed: Float): FloatArray {
        val n = ids.size
        val x = LongArray(n) { ids[it].toLong() }
        // dsh146：语速直接走模型自带的 `length_scale`（1.0 = 原速，越小越快），
        // 只改时长、不动音高——比在输出端拧时间轴干净得多。
        val lengthScale = (LENGTH_SCALE / speed.coerceIn(0.5f, 2.0f))
        val inputs = HashMap<String, OnnxTensor>(6)
        try {
            inputs["x"] = OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(x), longArrayOf(1, n.toLong()))
            inputs["x_length"] = OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(longArrayOf(n.toLong())), longArrayOf(1))
            inputs["noise_scale"] = OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(floatArrayOf(NOISE_SCALE)), longArrayOf(1))
            inputs["length_scale"] = OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(floatArrayOf(lengthScale)), longArrayOf(1))
            inputs["noise_scale_w"] = OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(floatArrayOf(NOISE_SCALE_W)), longArrayOf(1))
            inputs["sid"] = OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(longArrayOf(SPEAKER_ID.toLong())), longArrayOf(1))
            session.run(inputs).use { result ->
                val t = result[0] as OnnxTensor
                @Suppress("UNCHECKED_CAST")
                val v = t.value as Array<Array<FloatArray>>
                return v[0][0]
            }
        } finally {
            inputs.values.forEach { runCatching { it.close() } }
        }
    }

    /**
     * 输出端移调（dsh146）。
     *
     * 两步：①按 2^(半音/12) 重采样 → 音高上去、时长被压短；
     * ②再用 SOLA（同步重叠相加）把时长拉回原长，所以听感只有音高变、语速不变。
     * ±2 这种小幅度下基本听不出破音；幅度大（±12）会有点机械感，属于已知取舍。
     */
    private fun pitchShift(src: FloatArray, sr: Int, semitones: Float): FloatArray {
        if (abs(semitones) < 0.05f || src.size < sr / 20) return src
        val factor = Math.pow(2.0, semitones / 12.0).toFloat()
        // ① 重采样（线性插值）：读到 src 的 i*factor 处
        val resampledLen = (src.size / factor).toInt().coerceAtLeast(16)
        val resampled = FloatArray(resampledLen)
        for (i in 0 until resampledLen) {
            val pos = i * factor
            val i0 = pos.toInt()
            val frac = pos - i0
            val a = src[i0.coerceIn(0, src.size - 1)]
            val b = src[(i0 + 1).coerceIn(0, src.size - 1)]
            resampled[i] = a + (b - a) * frac
        }
        // ② SOLA 拉回原长：输出每步走 half，输入每步走 half/factor（factor>1 时读得慢，
        //    同一段素材被重复使用，时长就被"拉长"了），再在 ±half 内找相关性最好的接缝。
        val win = (sr * 0.032f).toInt().coerceAtLeast(64)   // 32ms 颗粒
        val half = win / 2
        val stepIn = (half / factor).toInt().coerceAtLeast(1)
        val out = FloatArray(src.size + win)
        val window = FloatArray(win) { 0.5f - 0.5f * kotlin.math.cos(2.0 * Math.PI * it / win).toFloat() }
        var inPos = 0
        var outPos = 0
        while (outPos + win < out.size && inPos + win < resampled.size) {
            // 相关性搜索**以标称位置为中心、正负对称**：这样 lag 的期望值≈0，
            // 拉伸比才等于 1/factor（只往正方向搜会把时长越拉越短，实测 +12 半音只剩 75%）。
            var lag = 0
            if (outPos > 0) {
                var best = -1f
                for (cand in -half..half) {
                    val at = inPos + cand
                    if (at < 0 || at + win >= resampled.size) continue
                    var corr = 0f
                    for (k in 0 until half) corr += out[outPos + k] * resampled[at + k]
                    if (corr > best) { best = corr; lag = cand }
                }
            }
            val at = (inPos + lag).coerceIn(0, resampled.size - win)
            for (k in 0 until win) out[outPos + k] += resampled[at + k] * window[k]
            inPos = (inPos + stepIn).coerceAtLeast(0)
            outPos += half
        }
        // 裁到目标长度（原长）；输出没铺满就保留实际长度，别补静音尾巴。
        return out.copyOf(min(src.size, outPos).coerceAtLeast(16))
    }

    /** 淡入淡出 + 峰值归一：和现有管线一致的处理，避免开头"咔"和整体偏轻。 */
    private fun finish(src: FloatArray): FloatArray {
        val out = FloatArray(src.size)
        System.arraycopy(src, 0, out, 0, src.size)
        var peak = 0f
        for (v in out) if (abs(v) > peak) peak = abs(v)
        val gain = if (peak > 1e-4f) (TARGET_PEAK / peak).coerceAtMost(8f) else 1f
        val fade = min((sampleRate * 0.025f).toInt(), out.size / 3)
        for (i in out.indices) {
            var g = gain
            if (i < fade) g *= i.toFloat() / fade
            if (i >= out.size - fade) g *= (out.size - i).toFloat() / fade
            out[i] *= g
        }
        return out
    }

    private fun wavOf(pcm: FloatArray, rate: Int): ByteArray {
        val data = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            val s = (pcm[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            data[i * 2] = (s.toInt() and 0xFF).toByte()
            data[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        val out = ByteArrayOutputStream(data.size + 44)
        fun le32(v: Int) = out.write(
            byteArrayOf(
                (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
                ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
            ),
        )
        fun le16(v: Int) = out.write(byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte()))
        out.write("RIFF".toByteArray()); le32(36 + data.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); le32(16); le16(1); le16(1)
        le32(rate); le32(rate * 2); le16(2); le16(16)
        out.write("data".toByteArray()); le32(data.size); out.write(data)
        return out.toByteArray()
    }

    fun close() {
        runCatching { session.close() }
    }

    companion object {
        private const val TAG = "VitsZh"

        /**
         * dsh149：**丢掉进程内的单例缓存**（形象切换音色时调用）。
         *
         * 注意这里**只清引用、不 close**：调用方（`:tts`）会先对自己持有的引擎调 [close]，
         * 两边都关可能会二次关闭同一个 session。清缓存的作用是让下一次 `get()`/`getFrom()`
         * 重新按新模型建 session，否则"从 A 切到 B"其实还在用 A。
         */
        @Synchronized
        fun forget() {
            cached = null
        }

        /** 内置模型的落地目录（APK assets 在首次使用时释放到这里）。 */
        private const val DIR = "builtin_voice"

        /** 资产版本：换模型时 +1，旧的释放目录会被整体替换。 */
        private const val ASSET_VERSION = 1

        private const val NOISE_SCALE = 0.667f
        private const val NOISE_SCALE_W = 0.8f
        private const val LENGTH_SCALE = 1.0f

        /** 说话人：0 是数据集里的第一个音色（音高偏中性，做兜底最稳）。 */
        private const val SPEAKER_ID = 0

        private const val TARGET_PEAK = 0.9f

        /** 需要变成停顿的标点（模型词表里没有标点 token，只有音素）。 */
        private val PAUSES = "，。！？；：、,.!?;:…—~～ ".toSet()

        @Volatile
        private var cached: VitsZhEngine? = null

        /**
         * dsh145：**便宜的**"内置模型在不在"判断（只列一次 assets，不做释放、不建 session）。
         *
         * UI 的按钮门禁只能用它——旧实现在门禁里跑完整初始化，外部包一删、初始化一慢，
         * 整块语音卡就被判定成"不可用"，用户看到的就是按钮失效。
         */
        fun isBundled(context: Context): Boolean = runCatching {
            context.assets.list("vits")?.any { it.endsWith(".onnx") } == true
        }.getOrDefault(false)

        /**
         * dsh248：**重新安装内置语音** —— 删掉释放目录、再从 APK assets 重铺一遍。
         *
         * 为什么需要它：用户点「重新安装内置语音」时要的是"把我手机上那套坏掉的/删掉的内置
         * 语音恢复回来"，这**不是下载**（GitHub 上那个 `feiyu-voice-model` 拆开就是同一套
         * 文件，下载它等于把内置再装一份，已用 md5 核实）。所以这里不碰网络、不走导入管道，
         * 只做 `releaseAssets()` 本来就会做的那件事，并把结论用布尔值交回 UI。
         *
         * 副作用与正常首次初始化完全一致：释放目录 `filesDir/builtin_voice/` 被整体删掉后
         * 由 [tryInit] → [releaseAssets] 重建；旧的 session 先 [close]，缓存清空。
         *
         * @return true = 已重建且 session 可用；false = 失败（调用方负责给用户人话原因）
         */
        @Synchronized
        fun reinstallBundled(context: Context): Boolean {
            cached?.let { runCatching { it.close() } }
            cached = null
            // assets 里根本没有模型 ⇒ 这个安装包本来就不完整，别白删用户已有的目录。
            val hasAsset = runCatching {
                context.assets.list("vits")?.any { it.endsWith(".onnx") } == true
            }.getOrDefault(false)
            if (!hasAsset) return false
            runCatching { File(context.filesDir, DIR).deleteRecursively() }
            return tryInit(context, null)?.also { cached = it } != null
        }

        /** 单例：38MB 模型只建一次 session（`:tts` 进程里长期存活）。 */
        @Synchronized
        fun get(context: Context): VitsZhEngine? {
            // 230：APK 已不带内置模型；没资产时不要“清目录→重试一次”白折腾。
            // 导入的模型走 getFrom(dir)，不受这条影响。
            if (!isBundled(context)) return null
            cached?.let { return it }
            val first = tryInit(context, null)
            if (first != null) return first.also { cached = it }
            // dsh145：第一次失败（磁盘抖一下、上次释放到一半被杀）就**清干净重来一次**；
            // 仍然失败才认输，绝不把异常抛给 Binder 线程。
            Log.w(TAG, "init failed, wiping release dir and retrying once")
            runCatching { File(context.filesDir, DIR).deleteRecursively() }
            return tryInit(context, null)?.also { cached = it }
        }

        /**
         * dsh148：从**已导入的音色包目录**加载（GitHub release 那 38MB 包下到这里）。
         *
         * 与内置音色是同一套代码路径，只是模型目录换成了 `filesDir/tts_models/<id>`，
         * 所以不需要另写一套推理。加载失败返回 null，调用方继续降级。
         */
        @Synchronized
        fun getFrom(context: Context, dir: File): VitsZhEngine? {
            cached?.let { if (it.dir == dir) return it }
            val built = tryInit(context, dir)
            if (built != null) cached = built
            return built
        }

        private fun tryInit(context: Context, dirOverride: File?): VitsZhEngine? = runCatching {
            if (dirOverride == null && !isBundled(context)) return@runCatching null
            val dir = dirOverride ?: (releaseAssets(context) ?: return null)
            val tokenIds = loadTokens(File(dir, "tokens.txt"))
            val lexicons = loadLexicons(File(dir, "lexicon.txt"), tokenIds)
            if (lexicons.isEmpty() || tokenIds.isEmpty()) {
                Log.w(TAG, "lexicon/tokens empty after release")
                return null
            }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                // 兜底音色不需要抢满 CPU（用户红线：不许吃满），2 线程够用且省电。
                runCatching { setIntraOpNumThreads(2) }
                runCatching { setInterOpNumThreads(1) }
            }
            val session = env.createSession(File(dir, "model.onnx").absolutePath, opts)
            Log.i(TAG, "session ready: lexicon=${lexicons.size} tokens=${tokenIds.size} dir=${dir.name}")
            VitsZhEngine(context, dir, env, session, tokenIds, lexicons)
        }.onFailure { Log.w(TAG, "init threw: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()

        /** 把 assets 里的模型/词表释放到 filesDir（只做一次，带版本号）。 */
        private fun releaseAssets(context: Context): File? {
            val root = File(context.filesDir, DIR)
            val stamp = File(root, "version.txt")
            val upToDate = runCatching {
                stamp.isFile && stamp.readText().trim() == ASSET_VERSION.toString() &&
                    File(root, "model.onnx").length() > 1_000_000 &&
                    File(root, "lexicon.txt").length() > 100_000 &&
                    File(root, "tokens.txt").length() > 100
            }.getOrDefault(false)
            if (upToDate) return root
            return runCatching {
                if (root.exists()) root.deleteRecursively()
                root.mkdirs()
                val names = context.assets.list("vits").orEmpty()
                if (names.isEmpty()) {
                    Log.w(TAG, "no vits assets bundled")
                    return null
                }
                for (n in names) {
                    context.assets.open("vits/$n").use { input ->
                        File(root, n).outputStream().use { output -> input.copyTo(output, 256 * 1024) }
                    }
                }
                stamp.writeText(ASSET_VERSION.toString())
                Log.i(TAG, "assets released: ${names.joinToString()} (${root.walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1048576}MB)")
                root
            }.onFailure { Log.w(TAG, "release failed: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
        }

        private fun loadTokens(f: File): Map<String, Int> {
            val map = HashMap<String, Int>(512)
            f.forEachLine { line ->
                val parts = line.trim().split(' ')
                if (parts.size >= 2) {
                    val id = parts[1].toIntOrNull()
                    if (id != null) map[parts[0]] = id
                }
            }
            return map
        }

        private fun loadLexicons(f: File, tokenIds: Map<String, Int>): Map<String, IntArray> {
            val map = HashMap<String, IntArray>(128 * 1024)
            f.forEachLine { line ->
                val parts = line.trim().split(' ')
                if (parts.size >= 2) {
                    val ids = IntArray(parts.size - 1)
                    var ok = true
                    for (k in 1 until parts.size) {
                        val id = tokenIds[parts[k]]
                        if (id == null) {
                            ok = false
                            break
                        }
                        ids[k - 1] = id
                    }
                    // 有的词条含词表外音素（稀疏音素），整条丢掉比塞错 id 安全。
                    if (ok) map[parts[0]] = ids
                }
            }
            return map
        }
    }
}
