/*
 * 来源：Kyant0/AndroidLiquidGlass（backdrop 模块，Apache License 2.0）。
 * https://github.com/Kyant0/AndroidLiquidGlass
 *
 * 本工程按 Apache-2.0 第 4(b) 条对本文件做了修改：上游是 KMP 工程（commonMain/androidMain
 * 双源集），这里合并成单源集并做少量 Kotlin/Compose 版本降级，逐条见 assets/NOTICE.txt。
 */
package com.kyant.backdrop.effects

import androidx.annotation.FloatRange
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.isRenderEffectSupported

fun BackdropEffectScope.blur(
    @FloatRange(from = 0.0) radius: Float,
    edgeTreatment: TileMode = TileMode.Clamp
) {
    if (!isRenderEffectSupported()) return
    if (radius <= 0f) return

    if (edgeTreatment != TileMode.Clamp || renderEffect != null) {
        if (radius > padding) {
            padding = radius
        }
    }

    renderEffect =
        BlurEffect(
            renderEffect,
            radius,
            radius,
            edgeTreatment
        )
}
