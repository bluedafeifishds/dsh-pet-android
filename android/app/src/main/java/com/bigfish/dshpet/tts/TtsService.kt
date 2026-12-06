package com.bigfish.dshpet.tts

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * TTS 服务：跑在 **`:tts` 独立进程**（见 AndroidManifest 的 `android:process=":tts"`）。
 *
 * dsh127 起支持 **BYOM 动态加载**（用户 2026-11-14 死命令）：
 * 启动时扫描 `filesDir/tts_models/`，找到完整模型就换真引擎，找不到就**静默降级**回假引擎。
 * 主程序永不内置任何 TTS 模型（版权合规）。
 *
 * 为什么保留假引擎：①用户没导入模型时，赋音流程仍要能整条跑通（写文件/进度条/回填）；
 * ②真引擎的前置件（SSL/BERT/sv_emb）还没导出，假引擎是当前唯一能出声的路径。
 */
class TtsService : Service() {

    private var engine: TtsEngine? = null

    /**
     * dsh145：**建图失败过的模型目录名**。
     *
     * `TtsModelStore.check()` 只看文件在不在，所以"删了一半的外部包"会被判成完整；
     * 这种目录一旦建图失败就记下来，`status()` 不再自称 onnx（否则 UI 会显示
     * 「当前引擎 onnx」但实际上在用内置音色，排查时最容易误判）。
     */
    private val badModelDirs = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * dsh149：**当前想要的音色包**（形象 ↔ 音色绑定）。
     *
     * `null` = 自动（沿用 dsh132 的确定性排序：`builtin` 优先）。
     * [VoiceBindingStore.BUILTIN] = 用户/形象明确要求用内置音色，即使有导入的包也不用。
     * 其他值 = 期望的模型目录名；若该目录不存在或文件不全，**静默回落到自动选**（用户要求）。
     */
    @Volatile
    private var desiredModel: String? = null

    /** 空闲回收：四图（579MB external data）合上后进程回到几十 MB。 */
    private val handler = Handler(Looper.getMainLooper())

    /**
     * dsh173：上一次成功合成产生了多少个语义码；`-1` = 没成功过。
     *
     * `codes == MAX_STEPS` 是「这句被截断」的**硬证据**，与字数、音素数、参考音频、
     * 模型版本全都无关 —— 所以判断 UB-30 不需要任何"多少字会打满"的预测。
     */
    @Volatile
    private var lastCodes: Int = -1
    private val idleRelease = Runnable {
        val e = engine as? OnnxTtsEngine
        Log.i(TAG, "idle ${IDLE_RELEASE_MS}ms, releasing graphs")
        runCatching { e?.releaseIdle() }
    }

    private val binder = object : ITtsService.Stub() {
        override fun engineName(): String = runCatching { engineOrCreate().name() }.getOrDefault("none")

        /**
         * dsh145：**可用性判断必须便宜且乐观**。
         *
         * 用户实测「删掉外部大包后【赋予语音】直接废了」：旧实现在这里同步跑完整初始化
         * （释放 40MB 资产 + 建 ORT session），一旦慢或失败就返回 false，UI 把整块语音卡
         * 藏起来，看起来就是"按钮死了"。现在只要有**任一条路能出声**就返回 true，
         * 初始化留到真正合成时做。
         */
        override fun isAvailable(): Boolean = runCatching {
            val api = TtsApiConfigStore.load(applicationContext)
            if (api.ready()) return@runCatching true
            if (pickModel() != null) return@runCatching true
            if (VitsZhEngine.isBundled(applicationContext)) return@runCatching true
            engineOrCreate().available()
        }.getOrDefault(false)

        override fun synthesize(text: String, voiceId: String): ByteArray? = synchronized(engineLock) {
            // dsh131：**进入时先拆定时器**。旧版只在返回后挂，若上一句 60s 前结束、这句又开始，
            // idle 回收会在合成途中把正在用的 session 关掉（长句 120 步可能 >60s）。
            handler.removeCallbacks(idleRelease)
            // dsh173：每次合成都把上次的 codes 重置，避免"上次成功、这次失败"时读到陈旧值。
            lastCodes = -1
            var out = runCatching { engineOrCreate().synthesize(text, voiceId) }
                .onFailure { Log.w(TAG, "synthesize failed: ${it.javaClass.simpleName}: ${it.message}") }
                .getOrNull()
            if (out == null) {
                // dsh145 运行时降级：外部模型当场挂了（文件被删/图损坏）就**换成内置音色再试一次**，
                // 绝不把 null 直接甩给 UI 说"模型未就绪"。
                out = fallbackToBuiltin(text, voiceId)
            }
            // dsh173：从**实际使用的引擎**取 codes —— 降级到内置后取到的就是内置的，口径不会错。
            lastCodes = runCatching { (engineOrCreate() as? OnnxTtsEngine)?.lastCodes() ?: -1 }
                .getOrDefault(-1)
            if (lastCodes >= TtsPipeline.MAX_STEPS) {
                // 打满 = **确实被截断**（与字数/phones/参考/模型版本全都无关的硬证据）。
                // 只打日志不做拆分：拆分涉及"一条台词两个音频 + 播放串行"，是数据结构变更，
                // 要先定方案（见台账 §116.9(c)）。
                Log.w(TAG, "TRUNCATED: codes=$lastCodes == MAX_STEPS，这句后半段没被合成（chars=${text.length}）")
            }
            // 合成结束再挂定时器：连续合成期间不会把刚建好的图拆掉。
            scheduleIdleRelease()
            out
        }

        /** dsh173：上一次合成的语义码个数，`-1` = 没成功过。 */
        override fun lastCodes(): Int = lastCodes

        /**
         * dsh149：切音色 = **换掉当前引擎**，所以必须与 [synthesize] 互斥。
         *
         * 真机踩到的坑（03:35 那次）：探针正在 `infer()` 里跑 ORT，主进程因为形象切换调了
         * 本方法，直接把 `OrtSession.close()` 掉了 → `:tts` 进程原生崩溃（DEBUG tombstone 里
         * 栈顶就是 `VitsZhEngine.infer`）。因为 binder 线程池是并发的，`engine` 这个字段
         * 的读写本身也没被保护。
         * 现在整个"合成/释放/切换"都串在 [engineLock] 上：切换会**等这一句说完**再动，
         * 用户听到的最坏情况是"延迟到下一句生效"，而不是进程没了。
         */
        override fun shutdown() {
            synchronized(engineLock) {
                handler.removeCallbacks(idleRelease)
                releaseEnginesLocked()
                Log.i(TAG, "engine released")
            }
        }

        /**
         * dsh145：状态串**不建引擎**（只是报告"会用哪条路"），这样 UI 的门禁判断不会被
         * 40MB 资产释放卡住，也不会因为一次初始化失败就一直显示"未就绪"。
         */
        override fun status(): String {
            val api = TtsApiConfigStore.load(applicationContext)
            if (api.ready()) return "web-api | ${api.baseUrl}"
            // dsh149：形象/用户明确要内置音色时不报 onnx（否则 UI 说"高阶音色"其实在用内置）。
            // 230：内置模型已从 APK 移除，只有资产真的在时才走 builtin 分支；
            // 没有资产继续往下看用户导入的模型，最终没有就返回 none（不能再无条件报可用）。
            if (wantedVoice() == VoiceBindingStore.BUILTIN &&
                VitsZhEngine.isBundled(applicationContext)) {
                return "builtin-zh-vits-8k | 内置音色（8kHz，无需导入）"
            }
            pickModel()?.let { dir ->
                if (dir.name !in badModelDirs) {
                    val info = runCatching { TtsModelStore.check(dir) }.getOrNull()
                    if (info?.vits == true) {
                        return "vits-pack | ${dir.name}｜${info.bytes / 1048576}MB"
                    }
                    return "onnx | ${dir.name}｜" + (info?.describe() ?: "")
                }
            }
            if (VitsZhEngine.isBundled(applicationContext)) {
                return "builtin-zh-vits-8k | 内置音色（8kHz，无需导入）"
            }
            // 230：没有内置资产、也没有可用导入模型 = 明确 none；UI 据此统一降级。
            return "none"
        }

        /**
         * dsh149：形象切换时改"想要谁"。**不建图**，只清引擎，下次合成自然重建。
         *
         * 这样即使绑的是 944MB 大包，切形象也不会卡住主进程——用户明确要求
         * 「热切换 TTS 模型会耗时，请确保切换在后台线程进行，不要卡死 UI」。
         */
        override fun selectVoice(modelId: String): String = synchronized(engineLock) {
            val wanted = modelId.trim().takeUnless { it.isEmpty() }
            desiredModel = wanted
            Log.i(TAG, "selectVoice -> ${wanted ?: "auto"}")
            // 丢掉当前引擎：下次合成按新 desiredModel 重新选（内置 vits 也一起放掉，
            // 否则"从 A 切到 B"其实还在用 A 的 session）。
            handler.removeCallbacks(idleRelease)
            releaseEnginesLocked()
            badModelDirs.clear()
            status()
        }
    }

    /** 把当前引擎换成内置音色并重试一次；内置也失败才认输。 */
    private fun fallbackToBuiltin(text: String, voiceId: String): ByteArray? {
        if (engine is VitsZhEngine) return null
        Log.w(TAG, "primary engine returned null, falling back to builtin vits")
        val builtin = runCatching { VitsZhEngine.get(applicationContext) }.getOrNull() ?: return null
        runCatching { (engine as? OnnxTtsEngine)?.close() }
        engine = builtin
        return runCatching { builtin.synthesize(text, voiceId) }
            .onFailure { Log.w(TAG, "builtin synth failed: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
    }

    /**
     * 取引擎（幂等）。
     *
     * **必须 @Synchronized**：Binder 线程池会并发进 `isAvailable()` / `synthesize()` / `status()`，
     * 不同步的话两个线程会各自看到 `engine == null` 各建一套 4 图（真机实测出现过两次
     * `TtsPipeline: open:` 同毫秒双打），而且空闲回收会作用在"没人用"的那套上（关了等于没关）。
     *
     * ## dsh145：改成"候选链"，每一步都自己兜住异常
     * 用户实测「删掉外部大包后按钮直接废了」——旧实现里有一条**死路**：外部目录 `check()`
     * 说完整、但 `OnnxTtsEngine` 建图失败时，它把已经 `close()` 的引擎返回给调用方，
     * 之后每次合成都是 null，UI 只能报"模型未就绪或引擎忙"。
     * 现在按 网页接口 → 导入模型 → **内置音色** → 系统语音 → 假引擎 依次尝试，
     * 任何一步抛异常/不可用就 `.getOrNull()` 掉继续下一档，**最后一定有能出声的东西**。
     */
    @Synchronized
    private fun engineOrCreate(): TtsEngine {
        engine?.let { return it }

        // 1) 网页端接口（dsh142）：配了地址就走服务端推理。
        val api = TtsApiConfigStore.load(applicationContext)
        if (api.ready()) {
            Log.i(TAG, "using web api: ${api.baseUrl}")
            return RemoteTtsEngine(api).also { engine = it }
        }

        // 2) 用户导入的音色包：VITS 包（38MB，release 上那个）走内置引擎的加载路径，
        //    GPT-SoVITS 大包（大肥鱼）走 OnnxTtsEngine。
        val onnxDir = if (wantedVoice() == VoiceBindingStore.BUILTIN) null else pickModel()
        if (onnxDir != null) {
            val info = runCatching { TtsModelStore.check(onnxDir) }.getOrNull()
            if (info?.vits == true) {
                val v = runCatching { VitsZhEngine.getFrom(applicationContext, onnxDir) }
                    .onFailure { Log.w(TAG, "vits pack threw: ${it.javaClass.simpleName}: ${it.message}") }
                    .getOrNull()
                if (v != null) {
                    Log.i(TAG, "using imported vits pack: ${onnxDir.name} (${info.bytes / 1048576}MB)")
                    return v.also { engine = it }
                }
                Log.w(TAG, "imported vits pack not loadable (${onnxDir.name}), falling through")
            } else {
                val onnx = runCatching { OnnxTtsEngine(onnxDir, applicationContext) }
                    .onFailure { Log.w(TAG, "onnx ctor threw: ${it.javaClass.simpleName}: ${it.message}") }
                    .getOrNull()
                if (onnx != null && onnx.loaded) {
                    Log.i(TAG, "using ${onnx.status()}")
                    return onnx.also { engine = it }
                }
                // 建图失败：**关掉它并且继续往下走**（旧版在这里把死引擎交了出去）。
                badModelDirs.add(onnxDir.name)
                Log.w(TAG, "onnx not usable (${onnxDir.name}), falling through to builtin")
                runCatching { onnx?.close() }
            }
        } else {
            Log.i(TAG, "no imported model dir, going to builtin")
        }

        // 3) 内置音色（dsh144/145）：APK 自带 38MB 中文 VITS，装完就有声。
        val builtin = runCatching { VitsZhEngine.get(applicationContext) }
            .onFailure { Log.w(TAG, "builtin init threw: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
        if (builtin != null) {
            Log.i(TAG, "using builtin vits")
            return builtin.also { engine = it }
        }

        // 4) 系统语音（多数国产机没有引擎，聊胜于无）。
        val sys = runCatching { SystemTtsEngine(applicationContext) }.getOrNull()
        if (sys != null && runCatching { sys.available() }.getOrDefault(false)) {
            Log.i(TAG, "builtin unavailable, using system tts")
            return sys.also { engine = it }
        }

        // 5) 假引擎：只为证明链路通，绝不会返回 null。
        Log.w(TAG, "nothing else works, using fake engine")
        return FakeTtsEngine().also { engine = it }
    }

    /** 合成/释放的唯一串行闸：见 binder 里 [ITtsService.selectVoice] 的注释（真机崩溃复盘）。 */
    private val engineLock = Any()

    /** 松开所有引擎（调用方必须已持有 [engineLock]）。 */
    private fun releaseEnginesLocked() {
        runCatching { (engine as? OnnxTtsEngine)?.close() }
        runCatching { (engine as? SystemTtsEngine)?.close() }
        runCatching { (engine as? VitsZhEngine)?.close() }
        engine = null
        // 内置引擎是进程内单例：不清缓存的话"从 A 切到 B"之后还在用 A 的 session。
        VitsZhEngine.forget()
    }

    /**
     * 当前**想要的音色**：内存里的（刚切换过）优先，否则读主进程落盘的那份。
     *
     * 落盘兜底是 dsh149 真机教训：`:tts` 被系统回收重启后，内存里的 `desiredModel`
     * 就没了，用户会发现"绑定的音色说完一句又变回去"。
     */
    private fun wantedVoice(): String? = desiredModel ?: VoiceBindingStore.readEffective(filesDir)

    /**
     * 选模型目录（**必须确定性**）。
     *
     * dsh132 用户反馈「语音生成极其不稳定」：旧实现用 `listFiles()` 的原始顺序取第一个完整目录，
     * 而目录枚举顺序由文件系统决定 —— 只要 `files/tts_models/` 下同时存在两个完整目录
     * （比如内置包 + 用户导入），每次进程重启就可能选中不同的模型，听感自然"时好时坏"。
     * 现在：按名字排序 + 优先 `builtin`，并把候选与结果打进日志（可核对）。
     */
    private fun pickModel(): java.io.File? {
        val root = java.io.File(filesDir, TtsModelStore.DIR)
        if (!root.isDirectory) return null
        val dirs = root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (dirs.isEmpty()) return null
        val checks = dirs.map { it to TtsModelStore.check(it) }
        Log.i(TAG, "model dirs: " + checks.joinToString { (d, c) ->
            d.name + "(" + (if (c.complete) "ok" else "缺" + c.missing.size) +
                (if (c.single) ",single" else ",4graph") + ")"
        })
        val complete = checks.filter { it.second.complete }
        // dsh149：先看形象绑定的音色，命中且完整就用它；否则回落自动排序。
        val wanted = wantedVoice()
        val bound = wanted?.takeUnless { it == VoiceBindingStore.BUILTIN }
            ?.let { id -> complete.firstOrNull { it.first.name == id } }
        val picked = bound
            ?: complete.sortedBy { if (it.first.name == "builtin") 0 else 1 }.firstOrNull()
        if (wanted != null && bound == null && complete.isNotEmpty()) {
            Log.w(TAG, "bound voice '$wanted' unavailable, falling back to ${picked?.first?.name}")
        }
        Log.i(TAG, "picked model dir: ${picked?.first?.name} layout=" +
            (if (picked?.second?.single == true) "single" else "4graph"))
        return picked?.first
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.i(TAG, "bound")
        return binder
    }

    override fun onDestroy() {
        handler.removeCallbacks(idleRelease)
        (engine as? OnnxTtsEngine)?.close()
        (engine as? SystemTtsEngine)?.close()
        (engine as? VitsZhEngine)?.close()
        engine = null
        super.onDestroy()
    }

    private fun scheduleIdleRelease() {
        handler.removeCallbacks(idleRelease)
        handler.postDelayed(idleRelease, IDLE_RELEASE_MS)
    }

    private companion object {
        const val TAG = "TtsService"

        /** 合成结束后多久回收四图：太短会反复重建 session，太长（10min+）会长期贴红线。 */
        const val IDLE_RELEASE_MS = 60_000L
    }
}
