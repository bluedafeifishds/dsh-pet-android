package com.bigfish.dshpet

/**
 * 窗口重排节流（用户 2026-10-24 回炉·问题 4：「ACTION_MOVE 里的 updateViewLayout 必须
 * 做 16ms（60fps）的节流，避免高频刷新阻塞主线程」）。
 *
 * 为什么需要它：`updateViewLayout` 是一次跨进程调用（system_server 改窗口参数），成本远高于
 * 一次绘制。手指移动事件在 120Hz 屏上是每 8ms 一条，逐条重排等于把主线程的预算全花在 IPC 上，
 * 于是「刚开始拖动的那一下」会明显卡；节流到 16ms 之后，同一个 vsync 周期内只排第一次，
 * 观感不受影响（屏幕本来也不会画出更细的中间位置）。
 *
 * 被挡下的那次不是丢掉，而是记成 [pending]：下一帧由帧循环补上最后一次位移
 * （否则手指停下时窗口会停在 16ms 前的旧位置）。松手/点击这类「必须精确」的时刻用
 * `allow(now, force = true)` 直接放行。
 *
 * 纯逻辑、无 Android 依赖，所以能在 JVM 单测里把 16ms 语义钉死（`LayoutThrottleTest`）。
 */
class LayoutThrottle(private val intervalMs: Long = DEFAULT_INTERVAL_MS) {

    /** 上一次真正放行的时刻（毫秒，调用方自带的时钟）；`MIN_VALUE` = 还从没排过。 */
    private var lastMs = Long.MIN_VALUE

    /** 有一次位移被节流挡下了，还没落地——帧循环看到它就补一次。 */
    var pending = false
        private set

    /**
     * 现在能不能真的重排一次。
     *
     * @param nowMs 单调时钟毫秒（服务里是 `SystemClock.uptimeMillis()`）
     * @param force 忽略节流立即放行（松手、切姿势、旋转切换等必须精确的时刻）
     */
    fun allow(nowMs: Long, force: Boolean = false): Boolean {
        val due = force || lastMs == Long.MIN_VALUE || nowMs - lastMs >= intervalMs
        if (due) {
            lastMs = nowMs
            pending = false
            return true
        }
        pending = true
        return false
    }

    /** 彻底忘掉节奏（窗口重挂、旋转重建时用），下一次必然放行。 */
    fun reset() {
        lastMs = Long.MIN_VALUE
        pending = false
    }

    companion object {
        /** 60fps 的一帧。 */
        const val DEFAULT_INTERVAL_MS = 16L
    }
}
