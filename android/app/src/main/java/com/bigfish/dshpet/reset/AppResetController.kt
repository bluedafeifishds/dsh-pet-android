package com.bigfish.dshpet.reset

import android.content.Context
import com.bigfish.dshpet.PetRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 重置的**唯一执行入口**（界面只负责展示和点按钮）。
 *
 * 为什么状态挂在这里而不是 Composable 里：删 1.4 GB 形象要几秒，用户完全可能中途返回/锁屏；
 * 用 `rememberCoroutineScope()` 会在离开页面时把协程取消掉——**删到一半**是最糟的形态。
 * 所以协程挂在应用级 scope 上，页面只是订阅 [state]。
 */
object AppResetController {

    sealed interface Phase {
        data object Idle : Phase
        data object Running : Phase
        data class Done(val outcome: ResetOutcome) : Phase
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<Phase>(Phase.Idle)

    val state: StateFlow<Phase> = _state.asStateFlow()

    /** 上一次真正发起的勾选集。结果页的「重试没删掉的项」必须沿用它 —— 不传就会退化成
     *  **全选重置**（连用户没勾的应用设置一起清掉），是数据破坏级的口径错误（dsh338 review）。 */
    var lastSelection: Set<String>? = null
        private set

    /** 开始重置；已经在跑就**忽略**（连点不会删两遍）。 */
    fun start(context: Context, selectedKeys: Set<String>? = null) {
        if (_state.value is Phase.Running) return
        lastSelection = selectedKeys
        val app = context.applicationContext
        val wasRunning = runCatching { PetRuntime.state.value.running }.getOrDefault(false)
        _state.value = Phase.Running
        scope.launch {
            val outcome = runCatching {
                AppResetRuntime.reset(app, wasRunning, selectedKeys)
            }.getOrElse { error ->
                // 编排本身抛了（理论上不该发生：每步都包了 runCatching）⇒ 当成"拆除后中止"，
                // 界面必须看到一个结论，不许永远停在"正在清除"。
                ResetOutcome(
                    items = emptyList(),
                    releasedBytes = 0L,
                    wasRunning = wasRunning,
                    aborted = true,
                    abortReason = ResetAbort.CRASHED,
                )
            }
            _state.value = Phase.Done(outcome)
        }
    }

    /** 离开结果视图（回到"待确认"）。 */
    fun dismiss() {
        if (_state.value is Phase.Done) _state.value = Phase.Idle
    }

    /** 上次重置没做完（进程被杀/失败）时，进页面要能看见。 */
    fun pending(context: Context): AppResetJournal.Snapshot? {
        val file = java.io.File(context.applicationContext.filesDir, ResetPlan.JOURNAL)
        return AppResetJournal(file).read()?.takeIf { it.unfinished }
    }
}
