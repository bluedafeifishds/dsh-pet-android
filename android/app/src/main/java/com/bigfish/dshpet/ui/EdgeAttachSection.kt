package com.bigfish.dshpet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R
import com.bigfish.dshpet.physics.EdgeAttachController
import com.bigfish.dshpet.physics.PetGeometrySource
import kotlin.math.roundToInt

/**
 * 边缘吸附设置（P4 阶段 E，项目三期第 1 条）。
 *
 * 两个控件都是**真实生效**的（用户 2026-10-31 明确要求「我要在手机上直接点选、
 * 直接拖滑块来测试手感，不能每次都靠连电脑敲命令」）：
 * - 【头部完整度保护】开关 → 决定是否受 `head_box` 夹；
 * - 【出界比例】滑块 10%–40% → 关掉保护时完全按它出界。
 *
 * 页面里直接显示"当前保护上限是多少 px"，让用户知道为什么开到 40% 也只出来一点点。
 */
@Composable
fun EdgeAttachSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingsCard(title = stringResource(R.string.edge_section_title)) {
        // C8 边缘吸附**总开关**（用户需求「边缘吸附开关（新增）」，2026-11-21）。
        // 默认开 = 升级前行为。关掉后：已吸附的当场解吸并夹回屏内（服务侧 `reloadOptions`），
        // 拖到边缘也不再吸。下面两项细则在关掉时仍然可见/可调 —— 它们只在"开着"时才影响观感，
        // 但把它们藏起来会让用户以为设置丢了。
        SettingSwitch(R.string.edge_snap_enabled, options.edgeSnapEnabled) { on ->
            onChanged(options.copy(edgeSnapEnabled = on))
        }
        HintText(stringResource(R.string.edge_snap_hint))
        SettingSlider(
            label = R.string.edge_tilt_degrees,
            valueText = stringResource(
                R.string.edge_tilt_degrees_value,
                options.edgeTiltDegrees.roundToInt(),
            ),
            value = options.edgeTiltDegrees.coerceIn(0f, 45f),
            range = 0f..45f,
            changed = { onChanged(options.copy(edgeTiltDegrees = it.coerceIn(0f, 45f))) },
            onFinished = {},
        )
        HintText(stringResource(R.string.edge_tilt_hint))
        SettingSwitch(R.string.head_guard, options.headGuardEnabled) { on ->
            onChanged(options.copy(headGuardEnabled = on))
        }
        HintText(text = stringResource(R.string.head_guard_hint))

        // 229：出界 1–100%。只在本卡拖完松手写盘，拖动中更新本地数字。
        var draftPercent by remember(options.edgeOutsetPercent) {
            mutableIntStateOf(options.edgeOutsetPercent.coerceIn(1, 100))
        }
        val preview = rememberLivePreview()
        var previewed by remember { mutableStateOf(false) }
        SliderCommitOnDispose(
            previewed = { previewed },
            commit = { onChanged(options.copy(edgeOutsetPercent = draftPercent)) },
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.edge_outset_ratio), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "$draftPercent%",
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.Accent,
            )
        }
        Slider(
            value = draftPercent.toFloat(),
            onValueChange = { v ->
                draftPercent = v.roundToInt().coerceIn(1, 100)
                previewed = true
                preview(options.copy(edgeOutsetPercent = draftPercent))
            },
            onValueChangeFinished = {
                previewed = false
                onChanged(options.copy(edgeOutsetPercent = draftPercent))
            },
            valueRange = 1f..100f,
            modifier = Modifier.fillMaxWidth(),
        )
        HintText(stringResource(R.string.edge_outset_hint))
        RestoreDefaultsButton {
            onChanged(options.copy(edgeTiltDegrees = 25f, edgeOutsetPercent = 20))
        }
    }
}