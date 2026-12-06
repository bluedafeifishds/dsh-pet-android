package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.R

/** 229：三处「恢复默认」共用同一个入口，禁止各卡手写一份导致样式/确认行为漂移。 */
@Composable
fun RestoreDefaultsButton(onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(stringResource(R.string.restore_defaults))
    }
}

/** Interval values keep the unit from the resources, so English reads "60 s". */
@Composable
internal fun secondsText(seconds: Float): String = stringResource(R.string.seconds_value, seconds)

/** Bubble duration keeps one decimal: 3.2 s is the desktop default. */
@Composable
internal fun durationText(seconds: Float): String = stringResource(R.string.duration_value, seconds)

/** A whole-row switch: the label, not just the control, is the target. */
@Composable
fun SettingSwitch(label: Int, checked: Boolean, changed: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = PetTokens.Size.SwitchRowMinHeight)
        .toggleable(checked, role = Role.Switch,
            onValueChange = changed), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f).padding(end = PetTokens.Spacing.PageH))
        // 必须把 `changed` 也接到 Switch 上：`onCheckedChange = null` 在 Material3 里是
        // "受控但不可交互"——Switch 仍会**消费掉落在自己身上的点击**却什么都不做，
        // 于是"点文字能切、点开关本体没反应"（真机实测）。
        // 行与开关两条点击路径都设同一个值（`changed` 是"设为此值"而非"翻转"），幂等无害。
        Switch(checked, onCheckedChange = changed)
    }
}

/** Label plus current value above a slider, so the value is never colour-only. */
@Composable
fun SettingSlider(label: Int, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>,
                  changed: (Float) -> Unit, onFinished: () -> Unit) {
    val labelText = stringResource(label)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(labelText, modifier = Modifier.weight(1f))
        Text(valueText)
    }
    Slider(value = value, onValueChange = changed, onValueChangeFinished = onFinished,
        valueRange = range, modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = labelText
        })
}

/**
 * 多选一（用户在 2026-10-25 要求「灵动岛驻留行为」给选择权时引入）。
 *
 * 用 FilterChip 而不是 RadioButton：两三个短选项在窄屏上并排一行的可点面积更大，
 * 也和全屏配置中心其它卡片的视觉重量一致。选项文案走资源，不做硬编码中文。
 */
@Composable
fun SettingChoice(label: Int, selected: String, choices: List<Pair<String, Int>>,
                  changed: (String) -> Unit) {
    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    FlowRow(Modifier.fillMaxWidth().padding(top = PetTokens.Spacing.Xs),
        horizontalArrangement = Arrangement.spacedBy(PetTokens.Spacing.S)) {
        choices.forEach { (value, textRes) ->
            FilterChip(selected = value == selected, onClick = { changed(value) },
                label = { Text(stringResource(textRes)) })
        }
    }
}

@Composable
fun SectionTitle(label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
}
