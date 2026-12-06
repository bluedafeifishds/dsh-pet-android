package com.bigfish.dshpet.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.R

/**
 * 精确触摸：固定窗口 + 局部触摸穿透。
 *
 * 这个开关是**降级梯子**，不是功能配置 —— 默认开着就是新版行为；关掉是逐字节等价
 * 退回 0.2.1 的动态窗口（窗口贴在当前贴图上、触摸区 = 整窗、换贴图 resize 一次）。
 *
 * 放在「互动与物理」页而不是开发者选项里：万一某台机器上反射摸不到
 * `OnComputeInternalInsetsListener`，用户自己就能退回去，不用等我们发版。
 */
@Composable
fun TouchSection(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    SettingSwitch(R.string.precise_touch, options.preciseTouch) {
        onChanged(options.copy(preciseTouch = it))
    }
    Text(stringResource(R.string.precise_touch_hint))
}