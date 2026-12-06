package com.bigfish.dshpet

import kotlin.math.roundToLong

/**
 * 延迟/耗时打点的滚动统计（用户 2026-10-25「死磕拖拽跟手性」）。
 *
 * 为什么要有它：判断「跟手性差」到底是**系统层**（InputDispatcher / Binder / MessageQueue
 * 把事件排队了）还是**代码层**（TouchSlop 判定、16ms 节流、坐标换算），必须在真机上把
 * 每一段时间都量出来，而不是靠猜。logcat 每条都打会自己制造卡顿（字符串 + Binder），
 * 所以这里把样本攒在内存里，只由 `dumpsys` 一次性取 p50/p95/max。
 *
 * 纯 Kotlin、无 Android 依赖，所以语义能在 JVM 单测里钉死（`LatencyStatsTest`）。
 * 单位固定 **微秒**（`System.nanoTime()` 的自然单位），输出时才换算成 ms。
 */
class LatencyStats(private val capacity: Int = DEFAULT_CAPACITY) {

    private val samples = LongArray(capacity.coerceAtLeast(1))
    private var count = 0
    private var cursor = 0

    /** 已采到的样本数（最多 [capacity]，超出后只覆盖最旧的）。 */
    val size: Int get() = count

    /** 记一个耗时（微秒）。负数与非有限值直接丢弃，避免被一次时钟抖动带歪。 */
    fun addMicros(micros: Long) {
        if (micros < 0) return
        samples[cursor] = micros
        cursor = (cursor + 1) % samples.size
        if (count < samples.size) count++
    }

    /** 用纳秒时钟量的一段（`end - start` 直接传进来即可）。 */
    fun addNanos(startNanos: Long, endNanos: Long) = addMicros((endNanos - startNanos) / 1_000)

    fun addMillis(millis: Long) = addMicros(millis * 1_000)

    /** 第 [p] 百分位（0..1）的微秒值；没样本时返回 0。 */
    fun percentile(p: Double): Long {
        if (count == 0) return 0
        val sorted = samples.copyOf(count).also { it.sort() }
        val clamped = p.coerceIn(0.0, 1.0)
        // 用「最近的秩」而不是插值：样本少的时候插值会给出一个不存在的数，
        // 读 dump 的人会对不上号。
        val index = (clamped * (count - 1)).roundToLong().toInt().coerceIn(0, count - 1)
        return sorted[index]
    }

    fun max(): Long {
        if (count == 0) return 0
        var top = 0L
        for (i in 0 until count) if (samples[i] > top) top = samples[i]
        return top
    }

    fun reset() {
        count = 0
        cursor = 0
        samples.fill(0)
    }

    /** `n=120 p50=3.2 p95=11.8 max=24.1`（毫秒，保留一位小数）。 */
    fun summary(label: String = ""): String {
        if (count == 0) return if (label.isEmpty()) "n=0" else "$label=n=0"
        val body = "n=$count p50=${ms(percentile(.50))} p95=${ms(percentile(.95))} max=${ms(max())}"
        return if (label.isEmpty()) body else "$label=$body"
    }

    private fun ms(micros: Long): String = (micros / 1_000.0).let {
        val rounded = (it * 10).roundToLong() / 10.0
        rounded.toString()
    }

    companion object {
        /** 240 个样本 ≈ 120Hz 下 2 秒，足够覆盖一次拖动，又不会撑大 dump 行。 */
        const val DEFAULT_CAPACITY = 240
    }
}