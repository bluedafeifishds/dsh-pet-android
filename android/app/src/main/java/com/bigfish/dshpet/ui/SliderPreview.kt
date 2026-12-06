package com.bigfish.dshpet.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.SettingsRepository

/**
 * 滑块"实时预览"的统一通道（dsh250）。
 *
 * ## 为什么要有这个文件
 *
 * 体型 / 边缘吸附两个滑块都出现过同一个问题：拖动时宠物不跟着变，只有松手才变。
 * 直接恢复「`onValueChange` 里 `onChanged(...)`」是**错的**——那会每移一像素写一次
 * 原子 JSON（整份序列化 + fsync + rename），dsh112 正是为此把它们改成松手才写。
 *
 * 正解是把两件事拆开：
 * - **预览**：[SettingsRepository.preview] 只更新内存里的 `StateFlow`，服务侧照样
 *   `reloadOptions()`，视觉立刻生效；不碰磁盘。
 * - **保存**：`onValueChangeFinished` 走原来的 `onChanged`（真正落盘）。
 *
 * 两份滑块**必须共用这一套**（本项目的教训：同一件事两条路必然漂移）。
 *
 * ## 节流
 *
 * `reloadOptions()` 不是重活（不重建 catalog、不重新解码），但每次会读一遍
 * `actions.json`（见 `PetOverlayService.reloadOptions` 的 KDoc），60Hz 直发没有意义。
 * 33ms ≈ 30Hz：视觉上跟手，磁盘读从 60 次/秒降到 30 次/秒。
 *
 * ## 没提交就离开页面
 *
 * 预览值只在内存里。用户拖到一半切后台/换页时，由 [SliderCommitOnDispose] **提交**
 * （而不是回滚）：用户看到什么就应该是什么；回滚会让宠物在他离开的瞬间跳回去。
 */
internal class PreviewGate(private val minIntervalMs: Long = MIN_INTERVAL_MS) {

    /** `Long.MIN_VALUE / 2` 而不是 0：避免"先用 0、再看 `now - last` 下溢"的边界。 */
    private var lastEmitMs = Long.MIN_VALUE / 2

    /** @return true = 这一次可以发预览（并且已经记账）。 */
    fun shouldEmit(nowMs: Long): Boolean {
        if (nowMs - lastEmitMs < minIntervalMs) return false
        lastEmitMs = nowMs
        return true
    }

    companion object {
        /** 先压到 30Hz；要再提高频率**必须先优化 `reloadOptions()` 里那次 `actions.json` 读**。 */
        const val MIN_INTERVAL_MS = 33L
    }
}

/**
 * 给滑块用的预览函数：已经内置节流，调用方直接 `preview(options.copy(...))` 即可。
 *
 * 纯内存，不落盘；**离开页面必须提交**（见 [SliderCommitOnDispose]）。
 */
@Composable
internal fun rememberLivePreview(): (PetOptions) -> Unit {
    val gate = remember { PreviewGate() }
    return remember(gate) {
        { next ->
            if (gate.shouldEmit(SystemClock.uptimeMillis())) SettingsRepository.preview(next)
        }
    }
}

/**
 * 离开组合时把"预览过的值"提交掉（dsh250）。
 *
 * 选择**提交**而不是回滚：用户拖动时已经看到宠物变了，回滚会让宠物在他切页面的瞬间
 * 跳回旧尺寸——那比"值没保存"更像 bug。`save()` 对相同值不重复落盘，所以正常保存过
 * 之后再 dispose 是 no-op。
 *
 * `previewed()` / `commit()` 都用 `rememberUpdatedState` 包一层：`DisposableEffect(Unit)`
 * 的 onDispose 只注册一次，直接捕获 lambda 会拿到**第一次组合时**的旧值/旧 options。
 */
@Composable
internal fun SliderCommitOnDispose(previewed: () -> Boolean, commit: () -> Unit) {
    val latestPreviewed = rememberUpdatedState(previewed)
    val latestCommit = rememberUpdatedState(commit)
    DisposableEffect(Unit) {
        onDispose {
            if (latestPreviewed.value()) latestCommit.value()
        }
    }
}
