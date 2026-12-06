package com.bigfish.dshpet.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import com.bigfish.dshpet.AccessibilityStatus
import com.bigfish.dshpet.IslandA11yService

/**
 * 「此刻状态 + 主动重查」。
 *
 * 为什么不直接返回 [AccessibilityStatus.State]：状态行上还有一个「重新检查」按钮，它必须能
 * **手动**触发一次现查（`shouldPoll` 的自动轮询最多 5 秒就停了，之后只能靠返回页面）。
 * 只返回 State 的话，每个调用方都得自己再抄一遍 `tick++` —— 那正是本文件当初要消灭的分叉。
 */
internal class AccessibilityUiState(
    val state: AccessibilityStatus.State,
    private val onRefresh: () -> Unit,
) {
    fun refresh() = onRefresh()
}

/**
 * 「无障碍此刻是哪种状态」的**唯一** Compose 读法（200 抽出来，dsh339 收口）。
 *
 * 为什么要抽：这段判定（三态 + `ON_RESUME` 现查 + 两个"没连上"状态自动重查）原本只活在
 * `BootSection.IslandStatusBarRow()` 里一段内联代码。200 又要在两处读它
 * （高级 Tab 的开关下方引导行、选择应用页顶部提示），照抄两遍就是同一先决条件写三份 ——
 * 那种东西迟早有人只改一处（`dsh252` 那次就是"只轮询一种状态"的漏改）。
 *
 * 判据本体仍是 [AccessibilityStatus.of]（纯函数、有单测）；这里只负责"把系统值喂进去"
 * 与"什么时候该重查"，不新增第二套判定。
 *
 * dsh339：`BootSection.IslandStatusBarRow()` 的内联副本也换成这个函数了（它要的「重新检查」
 * 按钮走 [AccessibilityUiState.refresh]），三处不再各写一份。
 */
@Composable
internal fun rememberAccessibilityState(): AccessibilityUiState {
    val context = LocalContext.current
    val component = remember { AccessibilityStatus.component(context.packageName) }
    // tick 只用来强制重算：状态不是 Compose 能观察到的系统值。
    var tick by remember { mutableStateOf(0) }
    val state = remember(tick, component) {
        val enabled = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull()
        AccessibilityStatus.of(
            bound = IslandA11yService.instance != null,
            enabledServicesCsv = enabled,
            component = component,
        )
    }
    // dsh252（用户 2026-11-28：「已经授予了无障碍权限桌宠内还是显示未开启」）：
    // 从系统设置授权完**返回页面**时必须现查一次 —— 缓存不随 ON_RESUME 失效的话，
    // 页面会一直停在授权前的旧状态。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 两个"没连上"状态都要重查（`shouldPoll`）：授权刚返回时 CSV 常常还是旧值。
    LaunchedEffect(state) {
        if (AccessibilityStatus.shouldPoll(state)) {
            repeat(5) {
                delay(1000)
                tick++
            }
        }
    }
    return AccessibilityUiState(state) { tick++ }
}

/** 跳系统无障碍设置页。普通应用没有写 `Settings.Secure` 的特权，只能引导用户自己开。 */
fun openAccessibilitySettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
