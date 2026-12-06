package com.bigfish.dshpet.physics

import kotlin.math.abs

/**
 * 临界阻尼弹簧（P4 阶段 E）。用于两类 130ms 过渡：
 * 1. 滑块松手后把碰撞盒插值到新尺寸（避免宠物被一帧推出屏幕）；
 * 2. 解除吸附时把倾斜角平滑回正（避免角度突兀跳变）。
 *
 * 为什么不用简单线性插值：线性插值在终点有硬拐角，观感上像"咔"一下停住；
 * 临界阻尼减速曲线先快后慢，落点自然。这也是它叫"弹簧"而不是"补间"的原因。
 */
object SpringSolver {

    /**
     * 临界阻尼逼近：`value += (target - value) * k`，`k` 由 ω 与 dt 推。
     *
     * 用指数形式而不是固定步长，保证不同帧率下**同样时长到达同样进度**。
     *
     * @param omega 角频率（越大越快）。130ms 到位对应 ω ≈ 45
     */
    fun step(value: Float, target: Float, omega: Float, dtSec: Float): Float {
        if (!value.isFinite() || !target.isFinite()) return target
        if (!omega.isFinite() || omega <= 0f) return target
        if (!dtSec.isFinite() || dtSec <= 0f) return value
        val k = 1f - Math.exp((-omega * dtSec).toDouble()).toFloat()
        return value + (target - value) * k.coerceIn(0f, 1f)
    }

    /**
     * 是否已经足够接近（可以停止插值）。
     *
     * @param epsilon 0.5px 级别：比一像素还小就看不出来了
     */
    fun settled(value: Float, target: Float, epsilon: Float = 0.5f): Boolean =
        abs(target - value) <= epsilon

    /**
     * 按目标时长推 ω：`ω ≈ 5 / duration`（约 99% 到位用 5 个时间常数）。
     */
    fun omegaFor(durationMs: Long): Float {
        if (durationMs <= 0L) return Float.MAX_VALUE
        return 5f / (durationMs / 1000f)
    }

    /** 常用的碰撞盒过渡时长（审查文档给的 100–150ms 取中值）。 */
    const val CLIP_BOX_TRANSITION_MS = 130L
}