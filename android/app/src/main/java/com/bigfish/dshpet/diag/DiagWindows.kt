package com.bigfish.dshpet.diag

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager

/**
 * 悬浮窗记账的扩展函数（dsh204）。
 *
 * ## 为什么不用 `WindowManager by base` 包一层
 *
 * 试过了，**会在真机上崩**：Kotlin 的接口委托不会为 Java `interface` 的 **default 方法**生成转发，
 * 于是 `getCurrentWindowMetrics()` 落到接口里的默认实现 —— 那里直接抛
 * `UnsupportedOperationException`，`PetOverlayService.onCreate` 当场挂掉
 * （证据：`Diag` 自己记的 crash 堆栈，`PetOverlayService.islandTop` ← `mountIsland` ← `onCreate`）。
 *
 * ⇒ 改成**在调用点记账**：所有 `addView` / `removeView` 换成本文件里的扩展函数。
 * 代价是新增窗口时必须用扩展函数（普通 `addView` 不会被记账）；
 * 收益是**不改变任何 WindowManager 行为**，出错面为零。
 */

fun WindowManager.diagAddView(view: View, params: ViewGroup.LayoutParams) {
    Diag.count("win.add")
    Diag.log("win.add", describe(params))
    addView(view, params)
}

fun WindowManager.diagRemoveView(view: View) {
    Diag.count("win.remove")
    Diag.log("win.remove", "attached=${view.isAttachedToWindow}")
    removeView(view)
}

fun WindowManager.diagRemoveViewImmediate(view: View) {
    Diag.count("win.removeNow")
    Diag.log("win.removeNow", "attached=${view.isAttachedToWindow}")
    removeViewImmediate(view)
}

private fun describe(params: ViewGroup.LayoutParams): String {
    val lp = params as? WindowManager.LayoutParams ?: return "size=${params.width}x${params.height}"
    return "ty=${lp.type} ${lp.width}x${lp.height}@${lp.x},${lp.y} a=${lp.alpha} g=${lp.gravity} fl=${lp.flags}"
}
