/*
 * 来源：Kyant0/AndroidLiquidGlass（backdrop 模块，Apache License 2.0）。
 * https://github.com/Kyant0/AndroidLiquidGlass
 *
 * 本工程按 Apache-2.0 第 4(b) 条对本文件做了修改：上游是 KMP 工程（commonMain/androidMain
 * 双源集），这里合并成单源集并做少量 Kotlin/Compose 版本降级，逐条见 assets/NOTICE.txt。
 */
package com.kyant.backdrop.internal

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path

internal fun Canvas.clipOutline(outline: Outline, path: Path?) {
    when (outline) {
        is Outline.Rectangle -> clipRect(outline.rect)
        is Outline.Rounded -> {
            path!!.rewind()
            path.addRoundRect(outline.roundRect)
            clipPath(path)
        }

        is Outline.Generic -> clipPath(outline.path)
    }
}
