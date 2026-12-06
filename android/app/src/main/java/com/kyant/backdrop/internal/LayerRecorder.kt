/*
 * 来源：Kyant0/AndroidLiquidGlass（backdrop 模块，Apache License 2.0）。
 * https://github.com/Kyant0/AndroidLiquidGlass
 *
 * 本工程按 Apache-2.0 第 4(b) 条对本文件做了修改：上游是 KMP 工程（commonMain/androidMain
 * 双源集），这里合并成单源集并做少量 Kotlin/Compose 版本降级，逐条见 assets/NOTICE.txt。
 */
package com.kyant.backdrop.internal

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize

/**
 * 把一层内容录进 [GraphicsLayer]。
 *
 * 上游用的是 Kotlin 2.2+ 的 **context parameters**（`context(node: DelegatableNode)`），
 * 本项目工具链是 Kotlin 2.1.21，不支持该语法；这里改成显式的第一个参数 `node`，
 * 调用处传 `this`（`Modifier.Node` 本身就是 `DelegatableNode`）。行为完全一致。
 */
internal fun DrawScope.recordLayer(
    node: DelegatableNode,
    layer: GraphicsLayer,
    size: IntSize = this.size.toIntSize(),
    block: DrawScope.() -> Unit
) {
    val density = node.requireDensity()
    layer.record(size) {
        val prevDensity = drawContext.density
        drawContext.density = density
        try {
            this.block()
        } finally {
            drawContext.density = prevDensity
        }
    }
}
