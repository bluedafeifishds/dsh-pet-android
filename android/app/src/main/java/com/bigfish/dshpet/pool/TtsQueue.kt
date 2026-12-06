package com.bigfish.dshpet.pool

import android.content.Context
import android.util.Log
import com.bigfish.dshpet.tts.TtsClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** 一条赋音任务的状态（UI 直接照着画进度）。 */
enum class TtsJobState { PENDING, RUNNING, DONE, FAILED }

data class TtsJob(
    val phraseId: String,
    val text: String,
    val state: TtsJobState = TtsJobState.PENDING,
)

/** 队列快照（给 UI 与 dump 用）。 */
data class TtsProgress(
    val jobs: List<TtsJob> = emptyList(),
    val running: Boolean = false,
) {
    val total: Int get() = jobs.size
    val done: Int get() = jobs.count { it.state == TtsJobState.DONE }
    val failed: Int get() = jobs.count { it.state == TtsJobState.FAILED }
    val finished: Int get() = done + failed

    /** dsh145：失败的台词正文（UI 要把它们念出来，而不是只给一个"失败 3 条"）。 */
    val failedTexts: List<String>
        get() = jobs.filter { it.state == TtsJobState.FAILED }
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }

    fun label(): String = if (jobs.isEmpty()) "空闲" else "语音生成中 $finished/$total"
}

/**
 * 台词批量赋音队列（dsh125，四期 §5.2「批量赋音流程」）。
 *
 * ## 三条红线（用户/文档反复强调，写死在实现里）
 * 1. **按 UUID 绑定**：任务的 key 是 `PhraseItem.id`，语音文件名也用它做前缀。
 *    **绝不用数组下标配对**——删中间一条会让后面所有录音错位（P4.5 第 6 条的教训）。
 * 2. **并发 2**：多了会把 :tts 进程和磁盘 IO 一起压住；少了手机端又等太久。
 * 3. **异步回调用 id 精准回填**：合成完拿到 `audio/<id>-xxxx.wav` 后，按 id 找条目写
 *    `audioUri`，找不到（条目已被删）就把文件删掉，不留孤儿。
 *
 * ## 为什么队列在主进程
 * `:tts` 进程只负责"文字 → WAV 字节"。命名的权威（`PhraseItem.id`）与落盘目录都在主进程，
 * 放过去得再跨进程搬一遍配置，反而更容易错位。
 */
class TtsQueue(
    private val context: Context,
    private val filesDir: File,
    private val client: TtsClient = TtsClient(context),
    private val concurrency: Int = 2,
) {
    private val _progress = MutableStateFlow(TtsProgress())
    val progress: StateFlow<TtsProgress> = _progress

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * ⚠️ **进程级**运行标记（dsh173）。
     *
     * 原先是实例字段 `AtomicInteger`，而 UI 里 **`PhraseEditorPage` 与 `SubPages` 各自
     * `remember { TtsQueue(...) }` 建了一个实例** —— 两个实例的守卫互相看不见。
     * 于是「批量赋音进行中再点单条赋音」会让**两个合成任务并发进 `:tts`**，
     * 用户看到的就是「进程一直跑个不停」。
     *
     * 改成 companion 级别的单一来源：任何入口想开始，都必须先抢到这个标记。
     * UI 侧也据此把按钮置灰（`TtsQueue.busy`），**不是靠轮询猜**。
     */
    companion object {
        const val TAG = "TtsQueue"

        /** 单条合成的兜底预算：四图实测 17~34s/条，取 180s 留足余量。 */
        private const val MAX_PER_ITEM_MS = 180_000L

        private val globalRunning = java.util.concurrent.atomic.AtomicInteger(0)

        private val _busy = MutableStateFlow(false)

        /** 是否有合成任务正在跑（任何入口）。UI 用它决定按钮是否可点。 */
        val busy: StateFlow<Boolean> = _busy

        /** 抢标记；已经有人在跑就返回 false。 */
        internal fun tryBegin(): Boolean {
            if (!globalRunning.compareAndSet(0, 1)) return false
            _busy.value = true
            return true
        }

        /**
         * 释放标记。**必须与 [tryBegin] 成对**，放漏了按钮会永久变灰。
         *
         * **幂等**：`cancelAll()` 与收尾 `finally` 会各调一次，重复调用必须安全 ——
         * 这里用 `set(0)` 而不是自减，所以调 N 次结果都是"已释放"，
         * 不会出现"减成负数导致下次 `tryBegin` 永远失败"的情况。
         */
        internal fun end() {
            globalRunning.set(0)
            _busy.value = false
        }
    }

    /** 合成回调：`(phraseId, audioRelativeOrNull)`。由调用方负责把结果写回自己的数据源。 */
    fun interface OnSynthesized {
        fun onResult(phraseId: String, audioUri: String?)
    }

    /**
     * 开始批量赋音。已经带录音的条目由调用方事先过滤掉（不在这里猜）。
     *
     * @param items 待合成条目（只读快照，id + text）
     * @param onResult 每条合成完成时回调（**可能来自任意 IO 线程**）
     */
    fun start(items: List<PhraseItem>, onResult: OnSynthesized) {
        if (items.isEmpty()) return
        if (!tryBegin()) {
            Log.w(TAG, "already running (process-wide), ignored")
            return
        }
        _progress.value = TtsProgress(items.map { TtsJob(it.id, it.text) }, running = true)
        val gate = Semaphore(concurrency)
        items.forEach { item ->
            scope.launch {
                gate.withPermit {
                    // ⚠️ dsh173：**每条任务都必须落到终态**，任何异常都要记账。
                    //
                    // 之前这里没有 try/catch：只要有一条 `client.synthesize` 抛异常，
                    // 那个协程就死了、`finished` 永远涨不到 `items.size`，
                    // 底下那个 `while (finished < items.size) delay(50)` 变成**死循环**，
                    // `end()` 永远不执行 ⇒ **单条赋音按钮永久变灰**。
                    // 这比"批量跑一半"严重得多，所以异常路径必须显式走到终态。
                    try {
                        markJob(item.id, TtsJobState.RUNNING)
                        val bytes = client.synthesize(item.text)
                        val relative = bytes?.let { AudioStore.writeWav(filesDir, item.id, it) }
                        if (relative == null) {
                            markJob(item.id, TtsJobState.FAILED)
                            runCatching { onResult.onResult(item.id, null) }
                        } else {
                            markJob(item.id, TtsJobState.DONE)
                            runCatching { onResult.onResult(item.id, relative) }
                        }
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        Log.w(TAG, "synthesize throw for ${item.id}: $t")
                        markJob(item.id, TtsJobState.FAILED)
                        runCatching { onResult.onResult(item.id, null) }
                    }
                }
            }
        }
        // 收尾：等所有任务都到终态后释放引擎绑定。
        scope.launch {
            // 加个上限：万一某条任务因极端情况没落终态，也不能让循环永不退出。
            val deadline = System.currentTimeMillis() + items.size * MAX_PER_ITEM_MS + 30_000L
            while (_progress.value.finished < items.size && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(50)
            }
            if (_progress.value.finished < items.size) {
                Log.w(TAG, "batch ended by deadline: finished=${_progress.value.finished}/${items.size}")
            }
            try {
                _progress.value = _progress.value.copy(running = false)
                runCatching { client.release() }
                Log.i(TAG, "batch finished: ${_progress.value.label()}")
            } finally {
                // `end()` 必须无条件执行 —— 它是"按钮能不能点"的唯一开关。
                end()
            }
        }
    }

    private fun markJob(id: String, state: TtsJobState) {
        _progress.value = _progress.value.copy(
            jobs = _progress.value.jobs.map { if (it.phraseId == id) it.copy(state = state) else it },
        )
    }

    fun reset() {
        _progress.value = TtsProgress()
    }

    fun cancelAll() {
        // 这是"取消剩余"的最小实现：scope 取消会把未开始的协程直接掐掉；
        // 已生成的录音保留（它们本身是有效资产）。
        scope.cancel()
        // ⚠️ 必须释放进程级标记，否则单条赋音按钮会永久变灰（dsh173）。
        end()
        _progress.value = _progress.value.copy(running = false)
    }
}