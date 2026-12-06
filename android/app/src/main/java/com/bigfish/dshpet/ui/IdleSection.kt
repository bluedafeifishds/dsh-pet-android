package com.bigfish.dshpet.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R

/**
 * 长时间闲置会生气（改进-02）。
 *
 * 开关就是这个模块的唯一使能位：关掉时模块根本不会被构造，一帧都不跑。
 * 用户 2026-10-24 拍板：点击必须是减压互动、永远不生气；生气只有两个来源——
 * 「吃完一碗饭」与「长时间闲置」。
 */
@Composable
fun IdleSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingSwitch(R.string.idle_anger, options.idleAnger) {
        onChanged(options.copy(idleAnger = it))
    }
    Text(stringResource(R.string.idle_anger_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
