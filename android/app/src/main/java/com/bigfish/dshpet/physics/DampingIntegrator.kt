package com.bigfish.dshpet.physics

import kotlin.math.abs
import kotlin.math.pow

/**
 * 阻尼积分（P4 阶段 E）。纯函数，零 Android 依赖。
 *
 * ## 为什么必须做 dt 归一化
 * 最经典的手感 bug：写成 `v *= damping`（每帧乘一次），60Hz 机器上每秒衰减
 * `damping^60`，120Hz 机器上就是 `damping^120`——**同一份代码在高刷屏上"更粘"**。
 * 正确写法是 `v *= damping^dt`，让衰减率与帧率无关。
 *
 * ## 两条规则必须分开，不能合成一个
 * - `restitution` 管**看起来弹不弹**（撞击后损失多少能量），审查文档要求 ≤0.2；
 * - `minBounce` 管**永远不停**（每次反弹给一个初速下限）。
 *
 * 如果只有 restitution，0.2 意味着三次弹跳就静止，那叫"会停的弹跳"，不叫"无限弹跳"；
 * 如果只有 minBounce，弹跳会永动且不可控。两个参数各管一半，调一个不会毁另一个。
 */
object DampingIntegrator {

    /** 速度低于此值就算停住（合并 P2「速度<1px/s 强制归零」）。 */
    const val SLEEP_SPEED = 1.0f

    /** 连续多少帧低于阈值才入睡（避免过零点瞬间误判）。 */
    const val SLEEP_FRAMES = 3

    /** 参数合法区间（超出即夹，防止调参把宠物调成永动或粘墙）。 */
    val DAMPING_RANGE = 0.50f..0.99f
    val RESTITUTION_RANGE = 0f..0.20f

    data class Result(
        val moved: Boolean,
        val slept: Boolean,
    )

    /**
     * 推进一帧。
     *
     * @param dtSec 本帧时长（秒）。必须是**真实**帧间隔，不要用固定 1/60。
     * @param gravity 重力加速度（引擎单位/秒²）。0 = 关重力（需求-J 的匀速直线）
     * @param damping 每秒保留比例（0.90 = 一秒后剩 90%）
     * @return 是否移动/是否入睡
     */
    fun step(
        m: MotionState,
        dtSec: Float,
        gravity: Float,
        damping: Float,
        sleepFrames: IntArray,
        slot: Int = 0,
    ): Result {
        if (m.sleeping) return Result(moved = false, slept = true)
        if (!dtSec.isFinite() || dtSec <= 0f) return Result(moved = false, slept = false)
        if (!m.vx.isFinite() || !m.vy.isFinite()) {
            // 物理量被算坏了：直接归零，绝不让 NaN 顺着坐标传下去
            m.zeroVelocity()
            return Result(moved = false, slept = false)
        }

        val d = damping.coerceIn(DAMPING_RANGE)
        // 帧率无关的衰减：damping 是"每秒保留比例"
        val factor = if (d >= 1f) 1f else d.pow(dtSec)

        if (gravity.isFinite() && gravity != 0f) {
            m.vy += gravity * dtSec
        }
        m.vx *= factor
        m.vy *= factor

        if (m.speed() < SLEEP_SPEED) {
            sleepFrames[slot] = sleepFrames[slot] + 1
            if (sleepFrames[slot] >= SLEEP_FRAMES) {
                m.zeroVelocity()
                m.sleeping = true
                return Result(moved = false, slept = true)
            }
        } else {
            sleepFrames[slot] = 0
        }

        val nx = m.x + m.vx * dtSec
        val ny = m.y + m.vy * dtSec
        // 单帧位移上限：极端丢帧（比如锁屏回来 dt=3s）时不让宠物瞬移穿墙
        val maxStep = MAX_STEP_PER_FRAME
        val clampedX = if (abs(nx - m.x) > maxStep) m.x + maxStep * sign(nx - m.x) else nx
        val clampedY = if (abs(ny - m.y) > maxStep) m.y + maxStep * sign(ny - m.y) else ny
        m.x = clampedX
        m.y = clampedY
        return Result(moved = true, slept = false)
    }

    /**
     * 撞墙反弹速度。
     *
     * @param impact 撞前法向速度绝对值
     * @param restitution 弹性（0..0.2）
     * @param minBounce 反弹初速下限（保证"永不停止"）
     * @return 反弹后的法向速度绝对值（始终为正）
     */
    fun bounceSpeed(impact: Float, restitution: Float, minBounce: Float): Float {
        if (!impact.isFinite() || impact <= 0f) return minBounce.coerceAtLeast(0f)
        val r = restitution.coerceIn(RESTITUTION_RANGE)
        val bounced = impact * r
        return maxOf(bounced, minBounce.coerceAtLeast(0f))
    }

    /** 单帧最大位移（引擎单位）。丢帧时防止穿透，不是视觉参数。 */
    const val MAX_STEP_PER_FRAME = 200f

    private fun sign(v: Float): Float = if (v < 0f) -1f else 1f
}