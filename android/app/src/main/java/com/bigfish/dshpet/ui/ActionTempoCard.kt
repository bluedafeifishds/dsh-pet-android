package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.R
import com.bigfish.dshpet.actions.ActionWeights

/**
 * 动作策略（216/217）：全局四类权重 + 动作等待间隔。
 *
 * 权重是 **A 方案**（quick-raven 217 裁决）：四个滑块各自独立 0–100，
 * 拉一个**其他三个数值不动**；不显示归一化百分比，只显示该滑块自己的数字。
 * 掷骰时内部按四项总和换算比例（`ActionTempoPolicy`），用户不需要看见这层。
 *
 * gap 的 UI 上限 60 秒。桌面版 `animation_gap_seconds` 允许 0..3600（1 小时），
 * 这里收窄：超过 1 分钟用户会以为卡死；数据层仍按 0..3600 clamp 兼容旧值。
 */
@Composable
fun ActionTempoCard(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    var weights by remember(options.actionWeights) { mutableStateOf(options.actionWeights) }
    var gap by remember(options.animationGapSeconds) { mutableStateOf(options.animationGapSeconds) }
    var showPool by remember { mutableStateOf(false) }
    val actionActs by PetRuntime.actionActs.collectAsState()

    fun saveWeights() {
        onChanged(options.copy(actionWeights = weights))
    }

    SettingsCard(title = stringResource(R.string.action_tempo_title)) {
        Text(
            text = stringResource(R.string.action_tempo_hint),
            style = MaterialTheme.typography.bodySmall,
            color = PetPalette.TextSecondary,
        )
        Text(
            text = stringResource(R.string.action_tempo_global),
            style = MaterialTheme.typography.labelSmall,
            color = PetPalette.TextSecondary,
        )
        Spacer(Modifier.height(4.dp))

        WeightSlider(
            label = R.string.action_weight_idle,
            value = weights.idle,
            changed = { weights = weights.copy(idle = it); saveWeights() },
        )
        WeightSlider(
            label = R.string.action_weight_move,
            value = weights.move,
            changed = { weights = weights.copy(move = it); saveWeights() },
        )
        WeightSlider(
            label = R.string.action_weight_turn,
            value = weights.turn,
            changed = { weights = weights.copy(turn = it); saveWeights() },
        )
        ActionWeightRow(
            label = R.string.action_weight_action,
            value = weights.action,
            changed = { weights = weights.copy(action = it); saveWeights() },
            onView = { showPool = true },
        )
        Text(
            text = stringResource(R.string.action_weight_sum_hint),
            style = MaterialTheme.typography.labelSmall,
            color = PetPalette.TextSecondary,
        )

        Spacer(Modifier.height(8.dp))
        SettingSlider(
            label = R.string.action_gap_title,
            valueText = if (gap <= 0f) stringResource(R.string.action_gap_zero)
            else stringResource(R.string.action_gap_value, gap),
            value = gap,
            range = 0f..60f,
            changed = { gap = it },
            onFinished = { onChanged(options.copy(animationGapSeconds = gap)) },
        )
        Text(
            text = stringResource(R.string.action_gap_hint),
            style = MaterialTheme.typography.labelSmall,
            color = PetPalette.TextSecondary,
        )
        RestoreDefaultsButton {
            // 223 直接恢复默认，不做二次确认；只动这张卡的两类字段。
            onChanged(
                options.copy(
                    actionWeights = ActionWeights(),
                    animationGapSeconds = 0f,
                ),
            )
        }
    }

    if (showPool) {
        AlertDialog(
            onDismissRequest = { showPool = false },
            title = { Text(stringResource(R.string.action_pool_title)) },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (actionActs.isEmpty()) {
                        Text(
                            text = stringResource(R.string.action_pool_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = PetPalette.TextSecondary,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.action_pool_count, actionActs.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = PetPalette.TextSecondary,
                        )
                        actionActs.forEach { clip ->
                            Text(
                                text = clip.name,
                                modifier = Modifier.padding(vertical = 4.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = PetPalette.TextPrimary,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPool = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun ActionWeightRow(
    label: Int,
    value: Int,
    changed: (Int) -> Unit,
    onView: () -> Unit,
) {
    // 「动作」行单独排版：标题/数字/查看在同一行，滑杆下一行铺满。
    // 不再把 SettingSlider 塞进 Row+Box；那样会被「查看」按钮压成 6px 高（219 实测）。
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(label),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(value.toString())
            TextButton(onClick = onView) {
                Text(stringResource(R.string.action_weight_view))
            }
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { changed(it.toInt().coerceIn(0, 100)) },
            valueRange = 0f..100f,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun WeightSlider(label: Int, value: Int, changed: (Int) -> Unit) {
    SettingSlider(
        label = label,
        // A 方案：只显示它自己的数字，不显示归一化百分比。
        valueText = value.toString(),
        value = value.toFloat(),
        range = 0f..100f,
        changed = { changed(it.toInt().coerceIn(0, 100)) },
        onFinished = {},
    )
}
