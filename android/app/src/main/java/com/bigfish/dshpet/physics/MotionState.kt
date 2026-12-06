package com.bigfish.dshpet.physics

/**
 * 一只宠物的运动状态（P4 阶段 E）。
 *
 * 刻意用**可变字段**而不是每帧 `copy()` 出新对象：60fps × N 只宠物 × 每帧一次分配，
 * 在悬浮窗服务里就是每秒几十次 GC 压力，而项目已经在跟 `decoded/reused` 这类
 * 位图分配较劲了，没必要再添一份。
 *
 * 坐标口径**沿用引擎坐标**（不是屏幕像素）——`WorldSpace.WorldBox` 那套。
 * 混一次就会得到「1080px 屏上右边界只有 651.857」那种错位（历史踩过）。
 */
class MotionState(
    var x: Float = 0f,
    var y: Float = 0f,
    var vx: Float = 0f,
    var vy: Float = 0f,
) {
    /** 入睡标志：进入后不再积分，直到被外部唤醒。 */
    var sleeping: Boolean = false

    fun speed(): Float = kotlin.math.hypot(vx, vy)

    fun zeroVelocity() {
        vx = 0f
        vy = 0f
    }

    fun wake() {
        sleeping = false
    }

    fun copyFrom(other: MotionState) {
        x = other.x
        y = other.y
        vx = other.vx
        vy = other.vy
        sleeping = other.sleeping
    }

    override fun toString(): String =
        "x=%.2f y=%.2f v=(%.1f,%.1f) sleeping=%s".format(x, y, vx, vy, sleeping)
}