package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 打点统计的语义（用户 2026-10-25「死磕拖拽跟手性，测准为止」）。
 *
 * 这组数字直接决定结论往哪边走：如果 `queueLatency`（事件排队）就几十毫秒，
 * 那是 realme UI 的系统天花板，不该继续优化代码；如果 `slopDelay`（按下到开始跟手）
 * 上百毫秒，那是我们自己的 TouchSlop 逻辑，必须加坐标补偿。所以它必须准。
 */
class LatencyStatsTest {

    @Test
    fun emptyStatsReportZeroAndSaySo() {
        val stats = LatencyStats()
        assertEquals(0, stats.size)
        assertEquals(0L, stats.percentile(.5))
        assertEquals(0L, stats.max())
        assertEquals("n=0", stats.summary())
    }

    @Test
    fun negativeAndOutOfOrderSamplesAreHandled() {
        val stats = LatencyStats()
        stats.addMicros(-5)            // 时钟抖动，丢弃
        stats.addMicros(0)             // 0 是合法值（同一微秒内完成）
        stats.addMicros(2_000)
        assertEquals("负数不许进样本，否则 p50 会被拉低", 2, stats.size)
        assertEquals(0L, stats.percentile(0.0))
        assertEquals(2_000L, stats.max())
    }

    @Test
    fun percentilesLandOnRealSamples() {
        val stats = LatencyStats()
        for (ms in 1..100) stats.addMillis(ms.toLong())
        assertEquals("p50 落在第 51 个样本（最近秩）", 51_000L, stats.percentile(.50))
        assertEquals(95_000L, stats.percentile(.95))
        assertEquals(100_000L, stats.percentile(1.0))
        assertEquals("p0 是最小值", 1_000L, stats.percentile(0.0))
        assertEquals(100_000L, stats.max())
    }

    @Test
    fun theRingKeepsTheNewestSamples() {
        val stats = LatencyStats(capacity = 4)
        for (value in listOf(1L, 2L, 3L, 4L, 5L, 6L)) stats.addMillis(value)
        assertEquals("容量满了以后仍然只报 4 个", 4, stats.size)
        assertEquals("留下的是最新的 3,4,5,6", 6_000L, stats.max())
        assertEquals(3_000L, stats.percentile(0.0))
    }

    @Test
    fun nanosHelperConvertsToMicrosWithoutLosingTheOrder() {
        val stats = LatencyStats()
        stats.addNanos(1_000_000_000L, 1_016_000_000L)   // 16ms
        assertEquals(16_000L, stats.percentile(.5))
    }

    @Test
    fun summaryCarriesLabelAndMilliseconds() {
        val stats = LatencyStats()
        stats.addMillis(3)
        stats.addMillis(11)
        val text = stats.summary("queue")
        assertTrue("要带上标签，dump 才看得懂是哪一项：$text", text.startsWith("queue=n=2"))
        assertTrue("毫秒口径：$text", text.contains("max=11"))
    }

    @Test
    fun resetForgetsEverything() {
        val stats = LatencyStats()
        stats.addMillis(7)
        stats.reset()
        assertEquals(0, stats.size)
        assertEquals(0L, stats.max())
    }
}