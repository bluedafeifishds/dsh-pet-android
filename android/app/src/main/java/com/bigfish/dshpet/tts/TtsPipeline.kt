package com.bigfish.dshpet.tts

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * GPT-SoVITS v2Pro 端上推理管线（dsh129，丐版但真出声）。
 *
 * 链路（与桌面 Python 验证版逐行对应，探针结果 `.tmp/chain_result.json`）：
 * ```
 * 文本 --G2P--> 音素 id                 （assets/g2p_zh.json，20897 字，逐字与官方 chinese.g2p 一致）
 * 参考音频 --STFT(2048/640)--> refer_spec
 *          --16k 重采样--> ssl.onnx --> ssl_content[1,768,N]
 *   → t2s_encoder(ref_seq, text_seq, ref_bert, text_bert, ssl) → x[1,L,512], prompts[1,N]
 *   → t2s_fsdec(x, prompts)                                    → y, k, v, y_emb, x_example
 *   → t2s_sdec 自回归：每步传完整历史，图内自行加一帧          → 语义码字 codes[]
 *   → vits(text_seq, pred_semantic[1,1,T], ref_audio, sv_emb)  → 32kHz PCM
 * ```
 *
 * ## 三条已踩过的硬约定（改这里之前必读）
 * 1. **`sdec` 每步必须传完整历史**（`iy`/`ik`/`iv`/`iy_emb` 全长）。只传最后一帧会报
 *    `GatherElements: Rank of input 'data' needs to be equal to rank of input 'indices'`。
 * 2. **`ix_example` 必须是 float**（不是 int64），否则 `Unexpected input data type`。
 * 3. **EOS(1024) 不能喂给 `vits`**：码本只有 0..1023，否则 `Gather: idx=1024 out of bounds`。
 *
 * ## 内存纪律（dsh129 修订，用户死命令「别让进程又飙升到 600MB 以上」）
 * - **`ssl.onnx` 377MB 只在一处用一次**：算完 `ssl_content` 立刻 `close()`，特征（768×N float
 *   ≈ 0.6MB）缓存起来复用。绝不常驻。
 * - **四图懒加载**：`open()` 只校验文件、读音素表、读参考音频（几十 MB），
 *   真正建 session 推迟到第一次 `synthesize()`；`releaseIdle()` 可随时关掉回收。
 * - 自回归每步打一行 stage（含 RSS），进程被杀也能在 `files/audio/probe-stages.txt` 里留证。
 *
 * ## 丐版取舍（这一版明确不做）
 * - `sv_emb` 固定零向量（用户"先 A 后 B"），音色会偏；
 * - `ref_bert`/`text_bert` 传零（缺 `bert.onnx`）；
 * - G2P 不做变调与多音字消歧。
 * 声音会"像外星人"，但采样率、时长、波形都是真的。
 */
class TtsPipeline(private val context: Context, private val modelDir: File) {

    /** 群主的大肥鱼单体（SoVITS 解码器单图）。 */
    private val hasSingle: Boolean = File(modelDir, TtsModelStore.SINGLE_GRAPH).isFile

    /** GPT 三图（encoder/fsdec/sdec）—— 负责把文字变成 codes，**不含 vits**。 */
    private val gptGraphs: List<String> = TtsModelStore.REQUIRED_GRAPHS.dropLast(1)

    private val hasGpt: Boolean = gptGraphs.all { File(modelDir, it).isFile }

    /**
     * **纯单体模式**：只有大肥鱼单图、没有 GPT 三图。
     * 此时 `codes` 只能占位（能出音色、出不了这句话的内容）。
     */
    private val singleOnly: Boolean get() = hasSingle && !hasGpt

    /**
     * **混合模式**（dsh132，推荐形态）：GPT 三图负责 `文本 → codes`，
     * `vits` 用群主的大肥鱼单体 → 既读字、又是大肥鱼音色。
     * 前提是 GPT 由用户走 BYOM 外部导入（不内置）。
     */
    private val hybrid: Boolean get() = hasSingle && hasGpt

    private val assets = context.applicationContext.assets
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        // 必须关优化：fp16/Pow 常量折叠在 ORT 上会 0xC0000005 崩进程（宪法红榜 P6）。
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
        setIntraOpNumThreads(2)
        // CPU arena 必须**关**（dsh132 又实测了一次）：开着时每步 KV 拷贝的缓冲被池子屯住，
        // 混合模式 `:tts` RSS 从 983MB 爬到 1581MB；关掉 + 阶段独占才是 700MB 级的组合。
        // 注意 ORT 1.20 的 Java 方法名是 setCPUArenaAllocator（不是 setEnableCpuMemArena）。
        runCatching { setCPUArenaAllocator(false) }
    }

    /** 四图 session（懒加载；`releaseIdle()` 会清空）。 */
    private val sessions = HashMap<String, OrtSession>()
    private var symbols: List<String> = emptyList()
    private var symbolIndex: Map<String, Int> = emptyMap()
    private var charPhones: Map<String, List<String>> = emptyMap()
    private var punctPhones: Map<String, List<String>> = emptyMap()
    private var refPcm: FloatArray? = null

    /** 参考音频特征缓存（STFT + ssl），算一次用一辈子；ssl 图算完即关。 */
    private var features: RefFeatures? = null

    var lastError: String? = null
        private set

    /** 最近一次合成的分段耗时（UI/探针排障用）。 */
    var lastTiming: String = ""
        private set

    /**
     * dsh173：最近一次成功合成产生的**语义码个数**；`-1` = 没成功过。
     *
     * [MAX_STEPS] 是硬截断上限，所以 `lastCodes == MAX_STEPS` 就是「这句被截断」的
     * **铁证** —— 与字数、音素数、参考音频、模型版本全都无关。
     * 有了它判断 UB-30 不需要任何"多少字会打满"的预测（预测那套跨版本就失效）。
     */
    var lastCodes: Int = -1
        private set

    private class RefFeatures(
        val specFlat: FloatArray,
        val frames: Int,
        val sslFlat: FloatArray,
        val sslBins: Int,
        val sslFrames: Int,
        /** dsh130：真实说话人嵌入（20480 维）；没导 sv.onnx 时为 null，vits 回落到零向量。 */
        val svEmb: FloatArray? = null,
    )

    companion object {
        private const val TAG = "TtsPipeline"
        const val SR = 32000
        const val N_FFT = 2048
        const val HOP = 640
        const val WIN = 2048
        const val EOS = 1024

        /** 自回归步数上限：桌面约 185ms/步，手机更慢，必须设上限防卡死。 */
        const val MAX_STEPS = 120

        /**
         * 最短语义码字数（dsh130）：sdec 采样是**随机的**，同一句可能第 9 步就吐 EOS
         * （实测出现过 0.36s 的"半句"）。低于这个长度就重采样，最多试 [SDEC_ATTEMPTS] 轮。
         * 25Hz 语义帧 → 24 帧 ≈ 1 秒。
         */
        const val MIN_CODES = 24

        /** 重采样轮数上限（用户口径：不许静默变成 N 倍耗时）。 */
        const val SDEC_ATTEMPTS = 4

        /** 参考音频文件名（与四图同目录）。 */
        const val REFERENCE = "reference.wav"

    /**
     * dsh137：参考音频的**转写**（一行文本）。
     *
     * encoder 的 `ref_seq` 官方要求是"参考音频说了什么"的音素，而我们以前喂的是
     * **目标台词的前 16 个 id**（等于把 prompt 前缀写错）。内置 `greet1.ogg` 的台词在
     * `VoiceLines.kt` 里写着「爸爸！我来啦！」，所以这里读同目录的 `reference.txt`；
     * 文件不在就退回旧行为（不报错、不影响出声）。
     */
    const val REFERENCE_TEXT = "reference.txt"

    /**
     * dsh139：首尾修剪的**绝对上限**阈值（20ms 帧峰值）。
     *
     * 实测同一句合成音频开头 500ms 的帧 RMS 是 `0.001, 0.01, 0.055, 0.122, 0.167…`，
     * 用户听到的"开头一声哀叹"落在 **0.055~0.122**——之前阈值 0.02 让 `loud()` 第一帧就为真，
     * 于是一帧都没切。取 0.08：噪声之上、正常音节（0.15+）之下。
     *
     * ⚠️ **它不是唯一阈值**：实际用 `min(峰值 × [SILENCE_REL_RATIO], 本值)`。
     * 本值只在"整句峰值接近 1.0"时才是生效的那个（此时两者相等）。
     * **两个 0.08 数值相同是巧合，语义不同**（dsh172 拆名，别合并）。
     */
    private const val SILENCE_ABS_CAP = 0.08f

    /**
     * dsh172：静音判定的**相对**比例（相对这句话自己的峰值）。
     *
     * 原绝对值 [SILENCE_ABS_CAP] 隐含假设了"音频峰值接近 1.0"。参考音频偏轻时
     * （`greet2.ogg` peak 0.203 / `family2.ogg` peak 0.140），生成输出同样偏轻，
     * 于是绝大多数 20ms 帧的 peak 都低于 0.08，`trimSilence` 把整句判成静音并裁掉。
     *
     * 实测：3.25 秒的句子被裁到 **130ms**（`trim scan: head=440ms tail=2600ms`），
     * 用户听到「点了台词几乎没声音」。
     *
     * 现在阈值 = `min(峰值 × 8%, 0.08)`：
     * - 正常响度（峰值 ≈ 1.0）时结果与旧行为**完全一致**（8% ≈ 0.08）；
     * - 整体偏轻时阈值等比下降，**不会因为"整句都轻"就全裁掉**。
     */
    private const val SILENCE_REL_RATIO = 0.08f

    /**
     * dsh141：vits 的 `noise_scale`。
     *
     * 用户反馈「都没有感情」——这个标量控制潜变量采样的随机度，越大语调越有变化。
     * 原来写死 0.5（GPT-SoVITS 的保守默认），这里提到 **0.667**（社区常用值）作为一次尝试；
     * 如果听感变糊/发飘，改回 0.5 只需动这一行。
     */
    private const val NOISE_SCALE = 0.667f

        /** 前置 SSL 图（不在四图之内，导出见 tools/export_features.py）。 */
        const val SSL = "ssl.onnx"

    /** dsh135：可选的文本特征模型（剪层 + int8 的 roberta，`input_ids[1,L]` → `hidden[1,L,1024]`）。 */
    const val BERT = "bert.onnx"
    const val BERT_VOCAB = "bert_vocab.json"
    private const val BERT_CLS = 101L
    private const val BERT_SEP = 102L
    private const val BERT_UNK = 100

    /** char → bert 词表 id（懒加载，文件不在就一直是空表 = 不启用 bert）。 */
    private var bertVocab: Map<String, Int> = emptyMap()

        /** 前置说话人验证图（dsh130 新增；输入 `feat[1,1,80,T]`，fbank 由 [KaldiFbank] 算）。 */
        const val SV = "sv.onnx"
    }

    /**
     * 就绪判据：音素表 + 参考音频 + 6 个模型文件都在。
     *
     * 注意这里**不再**要求 `sessions.size`：四图是懒加载的，`open()` 之后进程应该只有几十 MB。
     */
    val ready: Boolean
        get() = refPcm != null && missingFiles().isEmpty() &&
            (singleOnly || symbolIndex.isNotEmpty())

    /** 四图 session 当前是否已建（UI/日志用，不代表可用）。 */
    val graphsLoaded: Boolean get() = sessions.size == TtsModelStore.REQUIRED_GRAPHS.size

    /** 缺哪些文件（空 = 齐）。三种布局分别要求。 */
    fun missingFiles(): List<String> = buildList {
        // ① 纯单体：只要单图 + 参考音频
        if (singleOnly) {
            listOf(TtsModelStore.SINGLE_GRAPH, REFERENCE)
                .forEach { if (!File(modelDir, it).isFile) add(it) }
            return@buildList
        }
        // ② 混合：GPT 三图 + 两组权重 + ssl + 参考音频 + 大肥鱼单图（vits）
        if (hybrid) {
            gptGraphs.forEach { if (!File(modelDir, it).isFile) add(it) }
            listOf("cpu_enc.bin", "gpt_shared.bin").forEach {
                if (!File(modelDir, it).isFile) add(it)
            }
            listOf(TtsModelStore.SINGLE_GRAPH, SSL, REFERENCE)
                .forEach { if (!File(modelDir, it).isFile) add(it) }
            return@buildList
        }
        // ③ 四图通用包
        TtsModelStore.REQUIRED_GRAPHS.forEach { if (!File(modelDir, it).isFile) add(it) }
        val split = TtsModelStore.WEIGHT_FILES.all { File(modelDir, it).isFile }
        if (!split && !File(modelDir, TtsModelStore.SHARED).isFile) {
            add(TtsModelStore.WEIGHT_FILES.joinToString("/"))
        }
        listOf(SSL, REFERENCE, TtsModelStore.MANIFEST)
            .forEach { if (!File(modelDir, it).isFile) add(it) }
    }

    fun status(): String = when {
        ready -> "pipeline 就绪（四图${if (graphsLoaded) "已加载" else "待懒加载"}｜音素表 " +
            "${charPhones.size} 字｜参考音频 ${(refPcm?.size ?: 0) / SR}s）"
        else -> "pipeline 未就绪：${lastError ?: "缺 " + missingFiles().joinToString("、")}"
    }

    /**
     * 打开：只读音素表 + 参考音频 + 校验文件，**不建图**。
     *
     * 为什么把建图推到 `synthesize()`：`ssl.onnx`(377MB) + 四图(582MB) 同时驻留就是 960MB，
     * 直接把整机红线踩爆（上次峰值 3.59GB 的根因之一）。
     */
    fun open(): Boolean {
        runCatching { loadG2p() }.onFailure {
            lastError = "音素表加载失败：${it.javaClass.simpleName}"
            Log.w(TAG, "g2p load failed", it)
        }
        runCatching { refPcm = readWavPcm16(File(modelDir, REFERENCE), SR) }.onFailure {
            if (lastError == null) lastError = "参考音频不可用：${it.message?.take(60)}"
        }
        val missing = missingFiles()
        if (missing.isNotEmpty() && lastError == null) lastError = "缺 " + missing.joinToString("、")
        runCatching { stageFile.writeText("") }
        Log.i(TAG, "open: symbols=${symbols.size}, chars=${charPhones.size}, " +
            "ref=${(refPcm?.size ?: 0) / SR}s, missing=$missing, rss=${rssMb()}MB, err=$lastError")
        return ready
    }

    // ---- 资源加载 --------------------------------------------------------

    private fun loadG2p() {
        val text = assets.open("g2p_zh.json").bufferedReader().use { it.readText() }
        val root = JSONObject(text)
        val sym = root.getJSONArray("symbols")
        symbols = (0 until sym.length()).map { sym.getString(it) }
        symbolIndex = symbols.withIndex().associate { (i, s) -> s to i }
        val chars = root.getJSONObject("chars")
        charPhones = chars.keys().asSequence().associateWith { k ->
            val a = chars.getJSONArray(k)
            (0 until a.length()).map { a.getString(it) }
        }
        val p = root.optJSONObject("punct")
        punctPhones = if (p == null) emptyMap() else p.keys().asSequence().associateWith { k ->
            val a = p.getJSONArray(k)
            (0 until a.length()).map { a.getString(it) }
        }
    }

    /**
     * dsh135：**可选**的 BERT 文本特征。
     *
     * 为什么需要：encoder 的文本通路是 `Add(ar_text_embedding(text_seq), bert_proj(text_bert))`，
     * 桌面 A/B 实测同一句台词「你好呀，我是大肥鱼」——`text_bert` 全零与喂真 bert 产出的码字序列
     * **不同**（zero 80/72、real 108/66，随采样波动但分布可辨），也就是说文字语义确实要靠它补。
     * 没有 bert 时保持全零（能出声，但读字更差），**不影响启动**。
     *
     * 载体：模型目录里的 `bert.onnx`（`input_ids[1,L] int64` → `hidden[1,L,1024]`，已剪层 + int8）
     * + `bert_vocab.json`（char → id）。两者缺一就跳过。
     */
    @Synchronized
    private fun textBert(text: String): FloatArray? {
        val bertFile = File(modelDir, BERT)
        val vocabFile = File(modelDir, BERT_VOCAB)
        if (!bertFile.isFile || !vocabFile.isFile) return null
        if (bertVocab.isEmpty()) {
            runCatching {
                val o = JSONObject(vocabFile.readText())
                bertVocab = o.keys().asSequence().associateWith { o.getInt(it) }
            }.onFailure {
                Log.w(TAG, "bert vocab load failed", it)
                return null
            }
        }
        // 只保留真正能出音素的字（与 word2ph 一致），空格/标点跳过
        val used = text.filter { charPhones[it.toString()]?.isNotEmpty() == true }
        if (used.isEmpty()) return null
        // 按 textToIds 的同一顺序把音素"归属"到字（标点归属为 null → 该段用零向量），
        // 这样拼出来的长度必然等于 textIds.size，避免像 v1 那样因标点多一个音素就整体退回零向量。
        val owners = ArrayList<String?>(text.length * 3)
        for (ch in text) {
            val cs = ch.toString()
            val ph = charPhones[cs] ?: punctPhones[cs] ?: continue
            repeat(ph.size) { owners.add(if (charPhones[cs] != null) cs else null) }
        }
        if (owners.isEmpty()) return null
        val wordsInOrder = owners.filterNotNull().distinctBy { owners.indexOf(it) }
        if (wordsInOrder.isEmpty()) return null

        val ids = LongArray(wordsInOrder.size + 2)
        ids[0] = BERT_CLS
        wordsInOrder.forEachIndexed { i, c -> ids[i + 1] = (bertVocab[c] ?: BERT_UNK).toLong() }
        ids[wordsInOrder.size + 1] = BERT_SEP

        val hidden = runCatching {
            ensureSession(BERT)
            var out: FloatArray? = null
            runSession(BERT, mapOf("input_ids" to long2d(ids, 1, ids.size))) { r ->
                out = floatOf(r[0])
            }
            out
        }.onFailure { Log.w(TAG, "bert run failed: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
            ?: return null

        if (hidden.size < (wordsInOrder.size + 2) * 1024) return null
        val indexOfWord = wordsInOrder.withIndex().associate { (i, c) -> c to i }
        val out = FloatArray(owners.size * 1024)
        owners.forEachIndexed { i, c ->
            val w = c?.let { indexOfWord[it] }
            if (w != null) System.arraycopy(hidden, (w + 1) * 1024, out, i * 1024, 1024)
        }
        Log.i(TAG, "bert text_bert=${owners.size}x1024 (words=${wordsInOrder.size})")
        return out    }

    /** 读 16-bit PCM WAV（只接受单声道；多声道取第 0 声道）。 */
    private fun readWavPcm16(file: File, expectSr: Int): FloatArray {
        require(file.isFile) { "缺 ${file.name}" }
        val b = file.readBytes()
        require(b.size > 44) { "${file.name} 太小" }
        var pos = 12
        var channels = 1
        var bits = 16
        var sr = expectSr
        var dataOff = -1
        var dataLen = 0
        while (pos + 8 <= b.size) {
            val id = String(b, pos, 4, Charsets.US_ASCII)
            val size = le32(b, pos + 4)
            if (id == "fmt ") {
                channels = le16(b, pos + 10)
                sr = le32(b, pos + 12)
                bits = le16(b, pos + 22)
            } else if (id == "data") {
                dataOff = pos + 8
                dataLen = minOf(size, b.size - dataOff)
                break
            }
            pos += 8 + size + (size and 1)
        }
        require(dataOff > 0 && dataLen > 0) { "${file.name} 没有 data 块" }
        require(bits == 16) { "${file.name} 不是 16-bit" }
        val frames = dataLen / 2 / channels
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            val o = dataOff + i * 2 * channels
            out[i] = le16(b, o).toShort() / 32768f
        }
        return if (sr == expectSr) out else resample(out, sr, expectSr)
    }

    private fun le16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    // ---- 文本 → 音素 id ---------------------------------------------------

    /**
     * 台词 → `text_seq`。
     *
     * dsh171：进表之前先过一次 [TextNormalizer]（只做「阿拉伯数字逐位读」这一件事）。
     * 起因：用户写「2026」时，`2026` 四个字符在 `charPhones`/`punctPhones` 里都没有，
     * 被下面的 `?: continue` **静默跳过** —— 句子里凭空少一段。
     * **只归一化送进 TTS 的这份**，UI 上显示的台词必须保持用户原文（`PhraseItem.text` 不动）。
     */
    fun textToIds(text: String): LongArray {
        val normalized = TextNormalizer.normalize(text)
        val ids = ArrayList<Int>(normalized.length * 3)
        for (ch in normalized) {
            val phones = charPhones[ch.toString()] ?: punctPhones[ch.toString()] ?: continue
            for (ph in phones) symbolIndex[ph]?.let { ids.add(it) }
        }
        if (ids.isEmpty()) symbolIndex["."]?.let { ids.add(it) }
        return LongArray(ids.size) { ids[it].toLong() }
    }

    /** 这句台词能读出几个音素（UI 提示/探针自检用；0 就是"读不出来"）。 */
    fun phoneCount(text: String): Int = textToIds(text).size

    // ---- STFT / 重采样 ---------------------------------------------------

    /** 幅度谱 `[bins][frames]`，hann(2048)/hop 640/reflect 填充。 */
    private fun spectrogram(pcm: FloatArray): Array<FloatArray> {
        val hann = FloatArray(WIN) { i -> (0.5 - 0.5 * cos(2.0 * Math.PI * i / WIN)).toFloat() }
        val pad = (N_FFT - HOP) / 2
        val padded = FloatArray(pcm.size + 2 * pad)
        for (i in padded.indices) {
            val src = i - pad
            padded[i] = when {
                src < 0 -> pcm[(-src).coerceAtMost(pcm.size - 1)]
                src >= pcm.size -> pcm[(2 * (pcm.size - 1) - src).coerceAtLeast(0)]
                else -> pcm[src]
            }
        }
        val frames = 1 + (padded.size - WIN) / HOP
        val bins = N_FFT / 2 + 1
        val spec = Array(bins) { FloatArray(frames) }
        val re = DoubleArray(N_FFT)
        val im = DoubleArray(N_FFT)
        for (f in 0 until frames) {
            java.util.Arrays.fill(re, 0.0)
            java.util.Arrays.fill(im, 0.0)
            for (n in 0 until WIN) re[n] = (padded[f * HOP + n] * hann[n]).toDouble()
            fft(re, im)
            for (b in 0 until bins) spec[b][f] = sqrt(re[b] * re[b] + im[b] * im[b] + 1e-6).toFloat()
        }
        return spec
    }

    /** 迭代基 2 FFT（就地，长度须为 2 的幂）。 */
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
            val ang = -2.0 * Math.PI / len
            val wr = cos(ang)
            val wi = sin(ang)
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

    private fun resample(pcm: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || pcm.isEmpty()) return pcm
        val n = (pcm.size.toLong() * to / from).toInt().coerceAtLeast(1)
        val out = FloatArray(n)
        for (i in 0 until n) {
            val pos = i.toDouble() * from / to
            val i0 = pos.toInt().coerceIn(0, pcm.size - 1)
            val i1 = (i0 + 1).coerceAtMost(pcm.size - 1)
            val frac = (pos - i0).toFloat()
            out[i] = pcm[i0] * (1 - frac) + pcm[i1] * frac
        }
        return out
    }

    // ---- 分段日志（进程被杀也能留证） -------------------------------------

    private val stageFile: File by lazy {
        File(File(context.filesDir, "audio"), "probe-stages.txt").also { it.parentFile?.mkdirs() }
    }

    private fun stage(t0: Long, msg: String) {
        val line = "[${System.currentTimeMillis() - t0}ms] $msg rss=${rssMb()}MB"
        runCatching { stageFile.appendText(line + "\n") }
        Log.i(TAG, "stage $line")
    }

    /** 本进程 RSS（MB），取 /proc/self/statm 的常驻页数；取不到返回 -1。 */
    private fun rssMb(): Int = runCatching {
        val pages = File("/proc/self/statm").readText().trim().split(" ")[1].toLong()
        (pages * 4096L / 1024 / 1024).toInt()
    }.getOrDefault(-1)

    // ---- 会话生命周期 -----------------------------------------------------

    /** 懒加载单张图（已建则直接返回）。 */
    @Synchronized
    private fun ensureSession(name: String): OrtSession = sessions[name] ?: run {
        val f = File(modelDir, name)
        if (!f.isFile) throw IllegalStateException("缺 $name")
        env.createSession(f.absolutePath, opts).also {
            sessions[name] = it
            // 可观测：批量赋音后 `grep -c "session created"` 就能数出每句建了几次。
            Log.i(TAG, "session created: $name (live=${sessions.size})")
        }
    }

    /** 关掉四图回收内存（`:tts` 空闲 60s 或服务销毁时调用）。 */
    @Synchronized
    fun releaseGraphs() {
        if (sessions.isEmpty()) return
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        Log.i(TAG, "graphs released, rss=${rssMb()}MB")
        runCatching { stageFile.appendText("[release] graphs released rss=${rssMb()}MB\n") }
    }

    /**
     * 只保留指定图，其余关掉。
     *
     * 逐阶段瘦身：encoder/fsdec 用完就卸、sdec 跑完再卸，最后只剩 vits。
     * 真机实测这一步把峰值 RSS 从 1119MB 压到 ~800MB（见 progress_tts.md §81）。
     */
    @Synchronized
    private fun keepOnly(keep: Set<String>) {
        val drop = sessions.keys.filter { it !in keep }
        if (drop.isEmpty()) return
        drop.forEach { name -> sessions.remove(name)?.let { runCatching { it.close() } } }
        val line = "[keeponly] released ${drop.size} graphs rss=${rssMb()}MB"
        runCatching { stageFile.appendText(line + "\n") }
        Log.i(TAG, line)
    }

    /**
     * 参考音频特征：STFT + ssl，只算一次。
     *
     * **ssl.onnx(377MB) 在这里创建、用完立刻关闭**——这是 dsh129 内存约束的核心动作。
     *
     * **@Synchronized**（dsh131）：`features` 缓存是"读-算-写"，两个线程同时进来会各建一份
     * 377MB 的 ssl session（"重复加载"的第二个来源）。
     */
    @Synchronized
    private fun referenceFeatures(t0: Long): RefFeatures? {
        features?.let { return it }
        val ref = refPcm ?: run {
            lastError = "参考音频未加载"
            return null
        }
        val spec = spectrogram(ref)
        val frames = spec[0].size
        val flat = FloatArray(1025 * frames)
        for (b in 0..1024) System.arraycopy(spec[b], 0, flat, b * frames, frames)
        stage(t0, "stft frames=$frames")

        val ref16 = resample(ref, SR, 16000)
        var bins = 768
        var sFrames = 0
        var ssl: FloatArray? = null
        val sslFile = File(modelDir, SSL)
        if (!sslFile.isFile) {
            lastError = "缺 $SSL"
            return null
        }
        var sslSession: OrtSession? = null
        try {
            sslSession = env.createSession(sslFile.absolutePath, opts)
            stage(t0, "ssl session ready")
            val input = float2d(ref16, 1, ref16.size)
            val result = sslSession.run(mapOf("ref_audio_16k" to input))
            try {
                val t = result[0] as OnnxTensor
                val shape = t.info.shape
                bins = shape[1].toInt()
                sFrames = shape[2].toInt()
                val fb = t.floatBuffer
                ssl = FloatArray(fb.remaining())
                fb.get(ssl)
            } finally {
                runCatching { input.close() }
                runCatching { result.close() }
            }
            stage(t0, "ssl content bins=$bins frames=$sFrames")
        } catch (t: Throwable) {
            lastError = "$SSL 推理失败：${t.javaClass.simpleName}: ${t.message?.take(80)}"
            Log.w(TAG, "ssl failed", t)
            return null
        } finally {
            // 377MB 用完即卸，绝不常驻。
            runCatching { sslSession?.close() }
            sslSession = null
            stage(t0, "ssl session closed")
        }
        val sslFlat = ssl ?: return null

        // dsh130：说话人嵌入（sv.onnx 182MB，同样"算完立刻关"）。
        // 之前 sv_emb 传零向量，音色是靠零向量撑着的；有了它 vits 才知道"这是谁的声音"。
        var svEmb: FloatArray? = null
        val svFile = File(modelDir, SV)
        if (!svFile.isFile) {
            stage(t0, "sv.onnx 缺失 → sv_emb 用零向量")
        } else {
            var svSession: OrtSession? = null
            try {
                svSession = env.createSession(svFile.absolutePath, opts)
                val fb = KaldiFbank.compute(ref16, KaldiFbank.NUM_BINS)   // frames × 80
                val n = fb.size
                val packed = FloatArray(KaldiFbank.NUM_BINS * n)
                for (b in 0 until KaldiFbank.NUM_BINS) {
                    for (f2 in 0 until n) packed[b * n + f2] = fb[f2][b]
                }
                val input = float4d(packed, 1, 1, KaldiFbank.NUM_BINS, n)
                val res = svSession.run(mapOf("feat" to input))
                try {
                    svEmb = floatOf(res[0])
                } finally {
                    runCatching { input.close() }
                    runCatching { res.close() }
                }
                val head = svEmb?.take(3)?.joinToString(",") { String.format("%.4f", it) }
                stage(t0, "sv emb n=${svEmb?.size} fbank=$n head=$head")
            } catch (t: Throwable) {
                lastError = "$SV 推理失败：${t.javaClass.simpleName}: ${t.message?.take(80)}"
                Log.w(TAG, "sv failed", t)
            } finally {
                runCatching { svSession?.close() }
                stage(t0, "sv session closed")
            }
        }

        return RefFeatures(flat, frames, sslFlat, bins, sFrames, svEmb).also { features = it }
    }

    // ---- 主流程 ---------------------------------------------------------

    /**
     * 合成 32kHz 单声道 PCM；失败返回 null 并写 [lastError]。
     *
     * **必须 @Synchronized**（dsh131）：`TtsQueue` 并发 2，两个 Binder 线程会同时进来；
     * 而 `ensureSession/keepOnly/releaseGraphs` 各自有锁、`synthesize` 没有，于是 A 线程
     * 正在 `session.run` 时 B 线程可能 `close()` 同一个 session —— 轻则
     * `OrtException: session is closed`，重则 native SIGSEGV。
     */
    @Synchronized
    fun synthesize(text: String): FloatArray? {
        if (singleOnly) return synthesizeSingle(text)
        val ref = refPcm
        if (!ready || ref == null) {
            lastError = status()
            Log.w(TAG, "refuse: $lastError")
            return null
        }
        val t0 = System.currentTimeMillis()
        lastTiming = ""
        val timings = StringBuilder()
        fun mark(msg: String) {
            timings.append(msg).append(' ')
            stage(t0, msg)
        }
        return runCatching {
            val textIds = textToIds(text)
            if (textIds.isEmpty()) {
                lastError = "台词里没有可发音的字（丐版 G2P 只认汉字与标点）"
                Log.w(TAG, "no phones for: $text")
                return null
            }
            mark("g2p phones=${textIds.size}")

            val feat = referenceFeatures(t0) ?: return null
            ensureSession("dfy_t2s_encoder.onnx")
            mark("encoder session ready")

            // dsh137：ref_seq 用**参考音频的转写**（reference.txt），不是目标台词的前 16 个 id。
            val refText = runCatching { File(modelDir, REFERENCE_TEXT).takeIf { it.isFile }?.readText()?.trim() }
                .getOrNull()
            val refFromFile = if (!refText.isNullOrEmpty()) textToIds(refText) else LongArray(0)
            val refIds = if (refFromFile.isNotEmpty()) {
                Log.i(TAG, "ref_seq from $REFERENCE_TEXT: '${refText}' -> ${refFromFile.size} phones")
                refFromFile
            } else {
                Log.i(TAG, "ref_seq falls back to head of target text (no $REFERENCE_TEXT)")
                textIds.copyOf(minOf(textIds.size, 16))
            }
            // dsh135：有 bert.onnx 就用真 text_bert（桌面 A/B 证明它会改变码字序列），否则保持全零。
            val realBert = runCatching { textBert(text) }.getOrNull()
            if (realBert != null && realBert.size == textIds.size * 1024) {
                Log.i(TAG, "using real text_bert (${textIds.size}x1024)")
            } else {
                Log.i(TAG, "text_bert = zeros (bert.onnx/${BERT_VOCAB} 未提供)")
            }
            val encFeed = mapOf(
                "ref_seq" to long2d(refIds, 1, refIds.size),
                "text_seq" to long2d(textIds, 1, textIds.size),
                "ref_bert" to float2d(FloatArray(refIds.size * 1024), refIds.size, 1024),
                "text_bert" to (if (realBert != null && realBert.size == textIds.size * 1024) {
                    float2d(realBert, textIds.size, 1024)
                } else {
                    float2d(FloatArray(textIds.size * 1024), textIds.size, 1024)
                }),
                "ssl_content" to float3d(feat.sslFlat, 1, feat.sslBins, feat.sslFrames),
            )
            var xFlat = FloatArray(0)
            var xLen = 0
            var prompts = LongArray(0)
            runSession("dfy_t2s_encoder.onnx", encFeed) { r ->
                xFlat = floatOf(r[0])
                val sh = (r[0] as OnnxTensor).info.shape
                xLen = sh[1].toInt()
                prompts = longOf(r[1])
            }
            if (xLen == 0) {
                lastError = "encoder 输出为空"
                return null
            }
            mark("encoder x=$xLen prompts=${prompts.size}")

            var yArr = LongArray(0)
            var kArr = FloatArray(0)
            var vArr = FloatArray(0)
            var embArr = FloatArray(0)
            var xExample = FloatArray(0)
            ensureSession("dfy_t2s_fsdec.onnx")
            runSession(
                "dfy_t2s_fsdec.onnx",
                mapOf(
                    // x 是 rank3 `[1, x_length, 512]`。传 rank2 会报
                    // `Invalid rank for input: x Got: 2 Expected: 3`（dsh129 真机首响就炸在这）。
                    "x" to float3d(xFlat, 1, xLen, 512),
                    "prompts" to long2d(prompts, 1, prompts.size),
                ),
            ) { r ->
                yArr = longOf(r[0])
                kArr = floatOf(r[1])
                vArr = floatOf(r[2])
                embArr = floatOf(r[3])
                xExample = floatOf(r[4])
            }
            mark("fsdec y=${yArr.size} k=${kArr.size}")

            // dsh131：这里**不再关图**。旧版在 encoder→sdec、sdec→vits 各关一次全部 session，
            // 于是每合成一句要建 4 次 session、每次都 mmap 260~305MB 外部权重——批量赋音时就是
            // "疯狂重试模型请求"的真因（4N 次加载）。现在统一交给 `releaseGraphs()`（60s idle / 销毁）。
            // 同理：进自回归前把（上一句留下的）vits 关掉，避免 262MB 与 306MB 叠加。
            keepOnly(emptySet())
            ensureSession("dfy_t2s_sdec.onnx")

            // dsh130：sdec 采样是随机的，同一句可能第 9 步就 EOS（出现过 0.36s 的半句）。
            // 低于 MIN_CODES 就**从 fsdec 的原始状态重来**（每轮都从同一份 y/k/v/y_emb 起算，
            // KV 语义与第一轮完全一致），最多 SDEC_ATTEMPTS 轮，取最长的那次。
            val baseY = yArr
            val baseK = kArr
            val baseV = vArr
            val baseEmb = embArr
            var best: IntArray? = null
            var attempt = 0
            while (attempt < SDEC_ATTEMPTS) {
                yArr = baseY.copyOf()
                kArr = baseK.copyOf()
                vArr = baseV.copyOf()
                embArr = baseEmb.copyOf()
                val codes = ArrayList<Int>(MAX_STEPS)
                for (step in 0 until MAX_STEPS) {
                    val kLen = kArr.size / (24 * 512)
                    var sample = EOS
                    runSession(
                        "dfy_t2s_sdec.onnx",
                        mapOf(
                            "iy" to long2d(yArr, 1, yArr.size),
                            "ik" to float4d(kArr, 24, kLen, 1, 512),
                            "iv" to float4d(vArr, 24, kLen, 1, 512),
                            "iy_emb" to float3d(embArr, 1, embArr.size / 512, 512),
                            "ix_example" to float2d(xExample, 1, xExample.size),
                        ),
                    ) { r ->
                        yArr = longOf(r[0])
                        kArr = floatOf(r[1])
                        vArr = floatOf(r[2])
                        embArr = floatOf(r[3])
                        val ib = (r[5] as OnnxTensor).intBuffer
                        if (ib.remaining() > 0) sample = ib.get(0)
                    }
                    codes.add(sample)
                    if (step % 20 == 0 || sample == EOS) {
                        mark("sdec a$attempt step=$step sample=$sample y=${yArr.size}")
                    }
                    if (sample == EOS) break
                }
                val sem = codes.filter { it != EOS }
                if (best == null || sem.size > best!!.size) best = sem.toIntArray()
                mark("sdec attempt=$attempt codes=${sem.size} best=${best?.size}")
                if ((best?.size ?: 0) >= MIN_CODES) break
                attempt++
            }

            val semantic = best ?: IntArray(0)
            if (semantic.isEmpty()) {
                lastError = "自回归只出 EOS"
                return null
            }
            mark("sdec done best=${semantic.size} (min=$MIN_CODES)")
            // dsh132：vits 有两条喂法，按**签名**分支（不是按文件名猜）：
            //   大肥鱼单体：codes / text / refer_spec / sv_emb / noise_scale
            //   四图 dfy_vits：text_seq / pred_semantic / ref_audio / sv_emb
            // 混合模式走前者 → 文字真的驱动了 codes，音色又是大肥鱼。
            // dsh132 内存约束（实测教训，别再删）：**GPT 三图与大肥鱼单体不许同时活着**。
            // 两者各自 mmap 306MB / 262MB，同进程叠加 + sdec 每步 KV 拷贝 → 整机 Pss 1280MB（破 1GB 红线）。
            // 所以进 vits 前先关干净；代价是下一句要重建 GPT 三图（约 +1.5s），内存红线优先。
            keepOnly(emptySet())
            val vitsName = if (hasSingle) TtsModelStore.SINGLE_GRAPH else "dfy_vits.onnx"
            ensureSession(vitsName)
            var pcm: FloatArray? = null
            val svVec = feat.svEmb?.takeIf { it.size == 20480 } ?: FloatArray(20480)
            if (hasSingle) {
                stage(t0, "vits=大肥鱼单体 codes=${semantic.size}")
                val noise = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(NOISE_SCALE)), longArrayOf())
                runSession(
                    vitsName,
                    mapOf(
                        "codes" to long3d(LongArray(semantic.size) { semantic[it].toLong() }, 1, 1, semantic.size),
                        "text" to long2d(textIds, 1, textIds.size),
                        "refer_spec" to float3d(feat.specFlat, 1, 1025, feat.frames),
                        "sv_emb" to float2d(svVec, 1, 20480),
                        "noise_scale" to noise,
                    ),
                ) { r -> pcm = floatOf(r[0]) }
            } else {
                runSession(
                    vitsName,
                    mapOf(
                        // 签名实测（tools/sig 检查）：text_seq / pred_semantic 都是 tensor(int64)，
                        // 传 int32 会报 `Unexpected input data type`。
                        "text_seq" to long2d(textIds, 1, textIds.size),
                        "pred_semantic" to long3d(LongArray(semantic.size) { semantic[it].toLong() }, 1, 1, semantic.size),
                        "ref_audio" to float2d(ref, 1, ref.size),
                        "sv_emb" to float2d(svVec, 1, 20480),
                    ),
                ) { r -> pcm = floatOf(r[0]) }
            }
            val raw = pcm ?: return null
            val out = normalizeLevel(trimSilence(raw))
            mark("vits samples=${out.size}${if (out === raw) "" else " (level-normalized)"}")
            lastTiming = timings.toString()
            // dsh173：记录语义码个数。`== MAX_STEPS` 即本句被硬截断（UB-30 的硬证据）。
            lastCodes = semantic.size
            if (semantic.size >= MAX_STEPS) {
                Log.w(
                    TAG,
                    "TRUNCATED: codes=${semantic.size} == MAX_STEPS=$MAX_STEPS，" +
                        "后半段没被合成（chars=${text.length} phones=${textIds.size}）",
                )
            }
            Log.i(TAG, "synth ok: chars=${text.length} phones=${textIds.size} codes=${semantic.size} " +
                "samples=${out.size} (${"%.2f".format(out.size.toFloat() / SR)}s) " +
                "${System.currentTimeMillis() - t0}ms")
            out
        }.onFailure {
            lastError = "合成失败：${it.javaClass.simpleName}: ${it.message?.take(120)}"
            Log.w(TAG, "synth failed", it)
            runCatching { stageFile.appendText("[FAIL] ${it.javaClass.simpleName}: ${it.message}\n") }
        }.getOrNull().also { lastTiming = timings.toString() }
    }

    /**
     * 单体包（大肥鱼 v2Pro 单图）合成。
     *
     * 图签名：`codes[1,1,T] int64` / `text[1,N] int64` / `refer_spec[1,1025,F] float` /
     * `sv_emb[1,20480] float` / `noise_scale` 标量 → `audio[S] float`。
     *
     * ## ⚠️ 必须知道的事：这版**不是"把这句话读出来"**
     * `codes` 是 GPT 阶段产出的**语义码字**，而群主这套只有 SoVITS 解码器、没有 GPT，
     * 所以文本→码字这一步在端上无解。这里用**确定性占位码字**（由句长派生，同一句每次一样），
     * 效果是：听到的是**大肥鱼音色的音节串**，不是这句话的内容。要真读出来，必须补 GPT 阶段。
     */
    private fun synthesizeSingle(text: String): FloatArray? {
        val ref = refPcm ?: run {
            lastError = "参考音频未加载"
            return null
        }
        val t0 = System.currentTimeMillis()
        lastTiming = ""
        return runCatching {
            val spec = spectrogram(ref)
            val frames = spec[0].size
            val specFlat = FloatArray(1025 * frames)
            for (b in 0..1024) System.arraycopy(spec[b], 0, specFlat, b * frames, frames)
            stage(t0, "single: refer_spec 1025x$frames")

            val rawIds = textToIds(text)
            val ids = if (rawIds.isEmpty()) LongArray(4) { 0L } else rawIds
            val n = (text.length * 6).coerceIn(16, 160)
            val codes = LongArray(n) { ((it * 53 + 17) % 1024).toLong() }
            stage(t0, "single: codes=$n（占位，无 GPT） phones=${ids.size}")

            ensureSession(TtsModelStore.SINGLE_GRAPH)
            val noise = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(NOISE_SCALE)), longArrayOf())
            var pcm: FloatArray? = null
            runSession(
                TtsModelStore.SINGLE_GRAPH,
                mapOf(
                    "codes" to long3d(codes, 1, 1, n),
                    "text" to long2d(ids, 1, ids.size),
                    "refer_spec" to float3d(specFlat, 1, 1025, frames),
                    "sv_emb" to float2d(FloatArray(20480), 1, 20480),
                    "noise_scale" to noise,
                ),
            ) { r -> pcm = floatOf(r[0]) }
            val raw = pcm ?: run {
                lastError = "单体图没有输出"
                return null
            }
            val out = normalizeLevel(trimSilence(raw))
            stage(t0, "single: audio samples=${out.size} (${"%.2f".format(out.size.toFloat() / SR)}s)")
            Log.i(TAG, "single-package synth ok: codes=$n samples=${out.size} " +
                "${System.currentTimeMillis() - t0}ms")
            out
        }.onFailure {
            lastError = "单体合成失败：${it.javaClass.simpleName}: ${it.message?.take(120)}"
            Log.w(TAG, "single synth failed", it)
            runCatching { stageFile.appendText("[FAIL-single] ${it.javaClass.simpleName}: ${it.message}\n") }
        }.getOrNull()
    }

    /**
     * dsh134：输出电平归一化。
     *
     * 真机实测同一句台词，参考音频不同会让 vits 输出电平差 12dB 以上
     * （暖暖参考 peak 0.98 / rms 0.27；大肥鱼招呼语参考 peak 0.23 / rms 0.043，几乎听不见）。
     * 这里**只放大不压缩**：峰值低于目标就整体提到 0.9，已经够响的原样返回。
     */
    /**
     * dsh138：掐掉首尾的**气口/叹息**。
     *
     * 用户反馈「生成后的语音前面有哀叹声」——模型在参考音的起始静音/吸气处会渲出一段低频噪声，
     * 归一化之后被放大成一声"唉"。这里按 20ms 帧的能量找第一个超过阈值的帧，
     * 保留 30ms 前导（避免切掉字头），尾部同理各留 60ms。
     */
    private fun trimSilence(pcm: FloatArray): FloatArray =
        SilenceTrimmer.trim(pcm, SR, SILENCE_ABS_CAP, SILENCE_REL_RATIO, TAG)

    private fun normalizeLevel(pcm: FloatArray, target: Float = 0.9f): FloatArray {
        var peak = 0f
        for (v in pcm) {
            val a = if (v < 0) -v else v
            if (a > peak) peak = a
        }
        if (peak < 1e-4f || peak >= target) return pcm
        val g = target / peak
        return FloatArray(pcm.size) { (pcm[it] * g).coerceIn(-1f, 1f) }
    }

    /** 跑一个 session 并交出 `Result`（用 use 关闭，避免 native 句柄泄漏）。 */
    private inline fun runSession(
        name: String,
        feed: Map<String, ai.onnxruntime.OnnxValue>,
        crossinline block: (OrtSession.Result) -> Unit,
    ) {
        val s = sessions[name] ?: throw IllegalStateException("缺 session $name")
        @Suppress("UNCHECKED_CAST")
        val tensors = feed as Map<String, OnnxTensor>
        try {
            s.run(tensors).use { r -> block(r) }
        } finally {
            feed.values.forEach { runCatching { it.close() } }
        }
    }

    // ---- 张量小工具 ------------------------------------------------------

    private fun long2d(a: LongArray, r: Int, c: Int): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(a), longArrayOf(r.toLong(), c.toLong()))

    private fun long3d(a: LongArray, d0: Int, d1: Int, d2: Int): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(a),
            longArrayOf(d0.toLong(), d1.toLong(), d2.toLong()))

    private fun float2d(a: FloatArray, r: Int, c: Int): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(a), longArrayOf(r.toLong(), c.toLong()))

    private fun float3d(a: FloatArray, d0: Int, d1: Int, d2: Int): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(a), longArrayOf(d0.toLong(), d1.toLong(), d2.toLong()))

    private fun float4d(a: FloatArray, d0: Int, d1: Int, d2: Int, d3: Int): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(a),
            longArrayOf(d0.toLong(), d1.toLong(), d2.toLong(), d3.toLong()))

    private fun floatOf(t: ai.onnxruntime.OnnxValue): FloatArray {
        val fb = (t as OnnxTensor).floatBuffer
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
    }

    private fun longOf(t: ai.onnxruntime.OnnxValue): LongArray {
        val lb = (t as OnnxTensor).longBuffer
        val out = LongArray(lb.remaining())
        lb.get(out)
        return out
    }

    fun close() {
        releaseGraphs()
        features = null
        refPcm = null
    }
}



