package com.bigfish.dshpet

/**
 * 帧调度（2026-10-18 用户红牌：动画严重卡顿）。
 *
 * 老写法是 `doFrame` 里判「距上次出帧 ≥ 1/fps 就出帧」，这在 60Hz 的 vsync 时钟上会把
 * 24fps **量化成 20fps**：41.7ms 的间隔永远跨不过两个 vsync（33.4ms），总要等到第三个
 * （50.1ms）才够——于是每一帧都晚 8ms、还都是同一个 50ms 步长，动画看起来就是一顿一顿的。
 *
 * 这里改成按「下一个到期时刻」累加：24fps 在 60Hz 上按 2-2-3 个 vsync 的节奏出帧
 * （33/33/50ms，平均 41.7ms），帧时长与素材一致，肉眼只剩 24fps 本身该有的节奏。
 *
 * 纯函数，没有 Android 依赖，单测可直接钉住节奏。
 */
object FramePacing {

    /** 这个 clip 的帧间隔（秒）。非法值回落到 24fps。 */
    fun intervalSeconds(fps: Double): Double {
        val safe = if (fps.isFinite()) fps.coerceIn(1.0, 60.0) else 24.0
        return 1.0 / safe
    }

    /**
     * 这一刻该出帧吗？返回**新的到期时刻**（纳秒）；还没到期返回 null。
     *
     * 落后超过一个间隔（卡顿、被系统挂起）不补帧，直接对齐到现在，避免醒来后追赶雪崩。
     */
    fun due(nowNanos: Long, dueNanos: Long, intervalNanos: Long): Long? {
        if (intervalNanos <= 0L) return nowNanos
        if (nowNanos < dueNanos) return null
        val next = dueNanos + intervalNanos
        return if (next <= nowNanos) nowNanos + intervalNanos else next
    }
}