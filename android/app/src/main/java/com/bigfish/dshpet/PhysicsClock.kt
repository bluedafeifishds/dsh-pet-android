package com.bigfish.dshpet

import kotlin.math.min

/**
 * 固定步长物理时钟（《00_Project_Charter.md》第一部分第 2 条「物理引擎」）。
 *
 * 宪法原文：「必须采用固定时间步长（Fixed Timestep），物理锁定 60Hz，渲染独立并做
 * `lerp` 插值，确保 60Hz/120Hz/144Hz 屏幕手感绝对一致。」
 *
 * ## 为什么必须这样
 * 旧实现是 `val dt = min(seconds, .05)` —— **变步长**：这一帧过了 16.7ms 就积分 16.7ms，
 * 过了 8.3ms 就积分 8.3ms。同一段抛掷在 120Hz 上会被积分成两倍多的步数，重力、
 * 反弹、摩擦的**离散化误差**都不一样，于是「同一个常量在不同屏幕上手感不同」。
 * 这也是第三方形象与内置形象手感「怎么也调不一致」的结构性原因：我先按比例调
 * 常量，但底层步长本身在漂。
 *
 * ## 结构
 * - [advance] 吃「这一帧真实过去了多久」，吐出**这一帧应该跑几步**，每步恒为 [stepSeconds]；
 * - 余下的时间留在 [alpha]（0..1）里，渲染层用它在上一个物理快照与当前值之间插值，
 *   所以画面仍然是刷新率的帧率，物理却恒为 60Hz；
 * - 追帧有上限 [maxCatchUp]：卡顿/后台回来时不允许一次补几百步（那会把宠物瞬间
 *   「快进」到别处），超出的部分丢弃并计入 [droppedSeconds] 供 dump 取证。
 */
class PhysicsClock(
    /** 物理步长：宪法锁定 60Hz。 */
    val stepSeconds: Double = 1.0 / 60.0,
    /** 一帧最多补几步（5 步 ≈ 83ms，超过就认为卡过，直接丢）。 */
    private val maxCatchUp: Int = 5,
) {
    private var accumulator = 0.0

    /** 上一帧到当前时刻的插值系数（0 = 上一物理快照，1 = 当前物理值）。 */
    var alpha = 0.0
        private set

    /** 上一次 [advance] 真正跑了几步（dump 取证用）。 */
    var lastSteps = 0
        private set

    /** 累计被丢弃的时间（秒），只用于取证：正常运行时它是 0 或极小值。 */
    var droppedSeconds = 0.0
        private set

    /**
     * 推进时钟。
     *
     * @param seconds 这一帧真实经过的秒数（Choreographer 的时间差）。
     * @return 这一帧应当执行的物理步数（每步 [stepSeconds] 秒）。
     */
    fun advance(seconds: Double): Int {
        if (!seconds.isFinite() || seconds <= 0.0) {
            // 时间倒退/异常：不推进，也不插值（保持上一物理帧的画面）。
            alpha = 1.0
            lastSteps = 0
            return 0
        }
        val budget = stepSeconds * maxCatchUp
        val usable = min(seconds, budget)
        if (seconds > usable) droppedSeconds += seconds - usable
        accumulator += usable
        var steps = 0
        // 浮点比较留一点余量：16.666666ms 累加 60 次会差几十纳秒，严格 >= 会偶发少一步，
        // 表现为每 60 帧抖一下（60Hz 与 120Hz 上相位不同）。
        while (accumulator + 1e-9 >= stepSeconds && steps < maxCatchUp) {
            accumulator -= stepSeconds
            steps++
        }
        alpha = (accumulator / stepSeconds).coerceIn(0.0, 1.0)
        lastSteps = steps
        return steps
    }

    /** 屏幕旋转/形象切换等「坐标体系整体换掉」的时刻：清空累加器，物理立刻停一帧。 */
    fun reset() {
        accumulator = 0.0
        alpha = 1.0
        lastSteps = 0
    }

    /** dump 一行摘要。 */
    fun describe(): String = "step=${"%.4f".format(stepSeconds)} steps=$lastSteps " +
        "alpha=${"%.2f".format(alpha)} drop=${"%.2f".format(droppedSeconds)}"
}