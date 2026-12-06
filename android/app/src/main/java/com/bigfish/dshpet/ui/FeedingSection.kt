package com.bigfish.dshpet.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.PetOverlayService
import com.bigfish.dshpet.R
import com.bigfish.dshpet.RicePhysics

/**
 * 喂食（需求 5）。
 *
 * 开关就是这个模块的唯一使能位：关掉时模块被销毁，桌上所有白饭一起收走。
 * 按钮是「现在就来一碗」，比长按菜单少两步，方便试味道。
 * 重力系数决定白饭掉得快慢（1.0 = 桌面原值），松手才落库。
 */
@Composable
fun FeedingSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingSwitch(R.string.feeding, options.feeding) { onChanged(options.copy(feeding = it)) }
    Text(stringResource(R.string.feeding_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!options.feeding) return
    var gravity by remember(options.gravity) { mutableStateOf(options.gravity) }
    SettingSlider(label = R.string.feeding_gravity,
        valueText = stringResource(R.string.feeding_gravity_value, gravity),
        value = gravity,
        range = RicePhysics.GRAVITY_MIN.toFloat()..RicePhysics.GRAVITY_MAX.toFloat(),
        changed = { gravity = it },
        onFinished = { onChanged(options.copy(gravity = gravity)) })
    val context = LocalContext.current
    TextButton(onClick = { PetOverlayService.command(context, PetOverlayService.FEED) }) {
        Text(stringResource(R.string.feed_now))
    }
}