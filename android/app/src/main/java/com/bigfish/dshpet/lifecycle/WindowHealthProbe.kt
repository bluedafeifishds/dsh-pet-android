package com.bigfish.dshpet.lifecycle

import android.view.View
import android.view.WindowManager

/**
 * 窗口健康采集（P4 阶段 4）。
 *
 * 只做一件事：把 Android 对象上的**真实状态**翻成 [WindowHealth]。
 * 判定逻辑全在 [WindowHealth.verdict] 里（可单测），这里不做任何决策。
 *
 * 之所以单独一层：采集要碰 `View` / `LayoutParams`，而判定不该依赖 Android，
 * 否则六种幽灵化的优先级就只能在真机上试了。
 */
object WindowHealthProbe {

    /**
     * @param view      宠物的 PetView（可能已被服务置空）
     * @param params    当前窗口参数
     * @param insetsCb  累计 `OnComputeInternalInsets` 回调次数
     * @param drawDelta 两次采样间 draws 的增量
     * @param frozenMs  距上次 draws 增长的毫秒数
     */
    fun probe(
        view: View?,
        params: WindowManager.LayoutParams?,
        insetsCb: Long,
        drawDelta: Long,
        frozenMs: Long,
        insetsInstalled: Boolean = true,
    ): WindowHealth {
        if (view == null) {
            // 没有 View 就等于窗口已经没了 —— 直接判 DETACHED，让策略走 L4
            return WindowHealth(
                viewAttached = false,
                parentPresent = false,
                tokenAlive = false,
                visible = false,
                touchable = false,
                insetsInstalled = false,
                insetsCb = insetsCb,
                drawDelta = drawDelta,
                frozenMs = frozenMs,
            )
        }
        val attached = view.isAttachedToWindow
        val tokenAlive = params?.token?.let { runCatching { it.isBinderAlive }.getOrDefault(true) } ?: true
        val flags = params?.flags ?: 0
        return WindowHealth(
            viewAttached = attached,
            parentPresent = view.parent != null,
            tokenAlive = tokenAlive,
            visible = view.visibility == View.VISIBLE && view.alpha >= MIN_ALPHA,
            touchable = (flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0,
            insetsInstalled = insetsInstalled,
            insetsCb = insetsCb,
            drawDelta = drawDelta,
            frozenMs = frozenMs,
        )
    }

    /** alpha 低于这个值，窗口会被系统判"不可见"而穿透（项目踩过）。 */
    const val MIN_ALPHA = 0.01f
}