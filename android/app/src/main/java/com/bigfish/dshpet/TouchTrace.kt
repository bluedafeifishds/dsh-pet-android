package com.bigfish.dshpet

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/**
 * 拖拽跟手性打点（用户 2026-10-25：「用 System.nanoTime 精确打点，看看到底是系统层
 * （Binder / MessageQueue）吞了时间，还是代码逻辑（TouchSlop）造成的延迟」）。
 *
 * 三类指标，**故意分开**，因为它们的结论完全不同：
 *
 * 1. 系统层 —— [queue]：`SystemClock.uptimeMillis() - event.eventTime`。
 *    事件在 InputDispatcher/MessageQueue 里躺了多久才交到我们手上。这段代码修不了。
 * 2. 代码层 —— [process] 与 [layoutCost]：拿到事件后我们自己的耗时，
 *    以及 `updateViewLayout` 这一次跨进程调用本身花了多少。
 * 3. 代码层·死区 —— [slopDelay] / [jumpPx]：`ACTION_DOWN` 到**真正开始跟手**之间的
 *    时间与「起手跳变」距离。TouchSlop 是**距离**不是时间，慢速起步时 8dp 可能要
 *    上百毫秒才跨过，这是最可能的「0.1~0.5s 延迟」来源，而且是纯代码问题。
 * 4. 视觉 —— [lag]：拖动过程中「期望窗口位置 − 已提交窗口位置」的像素距离。
 *
 * 全部只在内存里攒样本，由 `dumpsys` 一次取走；**绝不逐条打 log**（logcat 自己会制造卡顿）。
 */
object TouchTrace {

    /** 系统层：事件排队延迟（ms）。 */
    val queue = LatencyStats()

    /** 代码层：onTouchEvent 入口 → render/updateViewLayout 跑完（µs）。 */
    val process = LatencyStats()

    /** 代码层：`updateViewLayout` 单次调用耗时（µs），跨进程 Binder 成本。 */
    val layoutCost = LatencyStats()

    /** 代码层死区：`ACTION_DOWN` → **第一次真正跟手**（ms）。这才是「宠物多久才动」的答案。 */
    val dead = LatencyStats()

    /** 外观延迟：`ACTION_DOWN` → 换 drag 贴图（ms）。只影响贴图，不影响跟手。 */
    val poseDelay = LatencyStats()

    /** 视觉：每次 MOVE 的跟手误差「手指走了多远 vs 宠物走了多远」（屏幕 px）。 */
    val lag = LatencyStats()

    val moves = AtomicLong()
    val layouts = AtomicLong()

    /** 因为 16ms 节流被挡下的重排次数（挡下不等于丢，下一帧补）。 */
    val throttled = AtomicLong()

    val renders = AtomicLong()

    @Volatile
    private var downUptime = 0L

    @Volatile
    private var dragged = false

    @Volatile
    private var posed = false

    @Volatile
    var jumpPeakPx = 0.0
        private set

    @Volatile
    var jumpLastPx = 0.0
        private set

    /** 手指按下：开始量「死区时间」。 */
    fun down(nowUptime: Long) {
        downUptime = nowUptime
        dragged = false
        posed = false
    }

    /**
     * 第一次真正跟手（第一次 `dragTo`）。
     *
     * 这是**修复前后唯一可直接对比**的指标：修之前它要到越过 slop 才发生（实测 120ms），
     * 修之后第一条 MOVE 就发生（应 ≈ 8~16ms）。`downUptime` 不清零，[pose] 还要用。
     */
    fun firstDrag(nowUptime: Long) {
        if (dragged || downUptime <= 0L) return
        dragged = true
        if (nowUptime >= downUptime) dead.addMillis(nowUptime - downUptime)
    }

    /** 换 drag 贴图的那一刻。`fingerPx` = 此刻手指已经走过的距离（旧版就是起手跳变量）。 */
    fun pose(nowUptime: Long, fingerPx: Double) {
        if (posed) return
        posed = true
        jumpLastPx = fingerPx
        if (fingerPx > jumpPeakPx) jumpPeakPx = fingerPx
        if (downUptime > 0 && nowUptime >= downUptime) {
            poseDelay.addMillis(nowUptime - downUptime)
        }
    }

    /** 手势收尾。 */
    fun up() {
        downUptime = 0
        dragged = false
        posed = false
    }

    /** 事件排队延迟：现在 − 事件自己的产生时刻（都是 `uptimeMillis` 基准）。 */
    fun queued(nowUptime: Long, eventTime: Long) {
        if (eventTime > 0 && nowUptime >= eventTime) queue.addMillis(nowUptime - eventTime)
    }

    fun reset() {
        queue.reset(); process.reset(); layoutCost.reset()
        dead.reset(); poseDelay.reset(); lag.reset()
        moves.set(0); layouts.set(0); throttled.set(0); renders.set(0)
        jumpPeakPx = 0.0; jumpLastPx = 0.0
        downUptime = 0; dragged = false; posed = false
    }

    /** 一行 dump（`dumpsys` 里紧跟 `windowOps=` 之后）。 */
    fun summary(): String = buildString {
        append("trace[")
        append(queue.summary("queue"))
        append(' ').append(process.summary("proc"))
        append(' ').append(layoutCost.summary("layout"))
        append(' ').append(dead.summary("dead"))
        append(' ').append(poseDelay.summary("pose"))
        append(' ').append(lag.summary("lagPx"))
        append(' ').append("jumpLastPx=").append(round1(jumpLastPx))
        append(' ').append("jumpPeakPx=").append(round1(jumpPeakPx))
        append(' ').append("moves=").append(moves.get())
        append(' ').append("renders=").append(renders.get())
        append(' ').append("layouts=").append(layouts.get())
        append(' ').append("throttled=").append(throttled.get())
        append(']')
    }

    private fun round1(value: Double): String =
        (kotlin.math.round(value * 10) / 10.0).toString()

    /** 便于在测试与调试里确认「事件时间是 uptime 基准」。 */
    fun nowUptime(): Long = SystemClock.uptimeMillis()
}