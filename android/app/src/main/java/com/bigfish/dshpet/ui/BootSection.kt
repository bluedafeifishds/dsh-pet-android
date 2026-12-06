package com.bigfish.dshpet.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.AccessibilityStatus
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R

/**
 * 开机自启（需求 6）。
 *
 * 用户 2026-10-25 任务1：这一页（权限与兼容性）「只保留真正的系统权限申请（悬浮窗、通知等）
 * 和自检功能」。开机自启属系统集成（受厂商自启动白名单限制），留在这里；
 * **欢迎语不是权限也不是系统能力**，已移到 [PoolPage]（它本质是"说一句话"，归台词/互动）。
 */
@Composable
fun BootSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingSwitch(R.string.boot_start, options.bootStart) { onChanged(options.copy(bootStart = it)) }
    HintText(stringResource(R.string.boot_start_hint))
}

/**
 * 灵动岛整块（0.b 前置：用户口径「灵动岛」在高级 Tab 是**独立一块**，不再塞在权限页里）。
 *
 * 内容三件：总开关 + （开着时）「显示在状态栏里」状态行 + 一句免责声明。
 * **进页先检测权限**这件事由 [IslandStatusBarRow] 自己完成：它读系统的
 * `ENABLED_ACCESSIBILITY_SERVICES` 与服务实例，分三态给出「去开启 / 重新检查」的防呆跳转。
 *
 * 默认关：一条常驻屏幕顶部的胶囊属于「会一直占地方」的改动，必须由用户明确打开。
 */
@Composable
fun IslandSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingSwitch(R.string.island_enabled, options.islandEnabled) {
        onChanged(options.copy(islandEnabled = it))
    }
    HintText(stringResource(R.string.island_hint))
    // 239：用户 2026-12-05 实测踩过 —— 开关打开后岛不会立刻出现，容易误判成"没生效"。
    // 文案按用户口径写"重新打开应用"，**不许**出现"重建窗口/重建 island"这类技术词。
    HintText(stringResource(R.string.island_rebuild_hint))
    if (options.islandEnabled) {
        Spacer(Modifier.height(8.dp))
        // 2026-11-20：「驻留行为」两档（超时淡出 / 跟随状态栏）已整档删除 —— 用户拍板
        // 「跟随状态栏基本上可以删了，以后驻留行为就只有超时淡出了」。这里不再有选择行，
        // 岛的超时行为只有一种：淡出（`IslandHost.DIM_ALPHA`），位置尺寸都不变。
        IslandStatusBarRow()
    }
    // 免责声明（用户 2026-10-25 要求）：把"小胶囊是什么"讲清楚，免得被当成 bug 反复报。
    Text(stringResource(R.string.island_disclaimer), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
}

/**
 * 「显示在状态栏里」—— 灵动岛无障碍开关的状态行（2026-11-20）。
 *
 * ## 为什么这里必须能分三种状态
 *
 * 岛能不能嵌进状态栏，取决于无障碍服务**有没有连上**。而「没连上」有两种完全不同的原因：
 *
 * | 状态 | 用户该做什么 |
 * |---|---|
 * | 已开启 · 已连上 | 什么都不用做 |
 * | **已开启 · 还没连上** | **别让他去重开开关**（开着呢）—— 等一会儿，或重开应用 |
 * | 未开启 | 引导他去系统无障碍页打开 |
 *
 * 探针那轮就栽在分不清后两者：日志只有一行 `svc=NULL`，只能瞎猜。
 * 判定逻辑抽在 [AccessibilityStatus]（纯函数，有 JVM 单测）。
 *
 * ## 会不会自己刷新
 *
 * 系统绑定服务有延迟（装包/重启应用之后尤其明显），所以处于"已开启但没连上"时会
 * **每秒重查一次、最多 5 秒**；另外给一个「重新检查」按钮兜底。
 * 这段"什么时候重查"的判定与轮询已经收进 [rememberAccessibilityState]（dsh339），
 * 本文件不再自己写 `LaunchedEffect`/`delay`，也不引入生命周期库。
 */
@Composable
private fun IslandStatusBarRow() {
    val context = LocalContext.current
    // dsh339：判定/现查/自动重查全部改用共享函数（内联副本删掉了）。
    // 「重新检查」按钮仍要能手动现查，所以它走 `a11y.refresh()`。
    val a11y = rememberAccessibilityState()
    val state = a11y.state
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.island_a11y_title), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                if (state == AccessibilityStatus.State.OFF) {
                    // 直接跳系统无障碍页。**不要**试图用 adb/直接写 Secure 设置绕过，
                    // 那是特权路径，普通用户装完包没有。
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                } else {
                    a11y.refresh()
                }
            }) {
                Text(
                    stringResource(
                        if (state == AccessibilityStatus.State.OFF) R.string.island_a11y_action_on
                        else R.string.island_a11y_action_retry,
                    ),
                )
            }
        }
        Text(
            stringResource(
                when (state) {
                    AccessibilityStatus.State.BOUND -> R.string.island_a11y_state_bound
                    AccessibilityStatus.State.ENABLED_NOT_BOUND ->
                        R.string.island_a11y_state_enabled_not_bound
                    AccessibilityStatus.State.OFF -> R.string.island_a11y_state_off
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = if (state == AccessibilityStatus.State.BOUND) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Text(
            stringResource(R.string.island_a11y_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}

/**
 * 欢迎语（需求 6）：桌宠每次出现时先说的一句。
 *
 * 文本的提交方式与台词池保持一致——离开输入框或点保存才写库，不在每次按键时落盘。
 */
@Composable
fun WelcomeSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingSwitch(R.string.welcome_enabled, options.welcomeEnabled) {
        onChanged(options.copy(welcomeEnabled = it))
    }
    if (!options.welcomeEnabled) return

    val saved = options.welcomeText
    var draft by remember(options.welcomeText) { mutableStateOf(saved) }
    val commit = { onChanged(options.copy(welcomeText = draft.trim())) }
    OutlinedTextField(value = draft, onValueChange = { draft = it },
        modifier = Modifier.fillMaxWidth().onFocusChanged {
            if (!it.isFocused && draft.trim() != saved) commit()
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        label = { Text(stringResource(R.string.welcome_text)) })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = commit, enabled = draft.trim() != saved) {
            Text(stringResource(R.string.welcome_save))
        }
        TextButton(onClick = {
            draft = ""
            onChanged(options.copy(welcomeText = ""))
        }) { Text(stringResource(R.string.welcome_clear)) }
    }
    Text(stringResource(R.string.welcome_hint, stringResource(R.string.welcome_default)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}