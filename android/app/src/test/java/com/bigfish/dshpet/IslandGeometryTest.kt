package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 灵动岛竖向位置的两条契约（2026-11-20 新增，配套"岛嵌入状态栏"）。
 *
 * **这个测试不测"算出 72 这个数"，测的是"嵌入与否只影响这一个函数"**，
 * 以及"降级路径的形状跟着 [IslandGeometry.ISLAND_EMBED_DP] 走"。
 */
class IslandGeometryTest {

    /**
     * 降级态（没开无障碍）必须与历史行为一致：`状态栏下沿 - 8dp`。
     *
     * ⚠️ **这里故意引用 [IslandGeometry.ISLAND_EMBED_DP]，不写死 `8f`**。
     * 写死的话，哪天常量改成 10，测试照样绿而形态已经悄悄变了 ——
     * 那正是这个项目栽过的"阈值改了不等于生效了"。
     */
    @Test
    fun fallback_keeps_the_historical_overlap() {
        val density = 3.0f // 1080px / 360dp，真机 GT2 Pro 的实测密度
        val safeTop = 96 // 真机实测状态栏高度
        val expected = safeTop - (IslandGeometry.ISLAND_EMBED_DP * density).toInt()
        assertEquals(expected, IslandGeometry.topOffset(safeTop, density, embedded = false))
    }

    /** 同样的输入、换一组密度与状态栏高度，公式仍然是"下沿减重叠"。 */
    @Test
    fun fallback_scales_with_density_and_bar_height() {
        assertEquals(
            60 - (IslandGeometry.ISLAND_EMBED_DP * 2.0f).toInt(),
            IslandGeometry.topOffset(60, 2.0f, embedded = false),
        )
        assertEquals(
            72 - (IslandGeometry.ISLAND_EMBED_DP * 3.0f).toInt(),
            IslandGeometry.topOffset(72, 3.0f, embedded = false),
        )
    }

    /** 嵌入态**恒为 0**，完全不依赖 `safeTop` —— 这是"只影响这一个函数"的正面证据。 */
    @Test
    fun embedded_is_always_flush_to_the_screen_top() {
        for (safeTop in intArrayOf(0, 1, 48, 96, 120, 300)) {
            assertEquals(
                "safeTop=$safeTop 时嵌入态必须是 0",
                0,
                IslandGeometry.topOffset(safeTop, 3.0f, embedded = true),
            )
        }
    }

    /** 状态栏隐藏（`safeTop = 0`）时降级态别算出负数，钳到 0。 */
    @Test
    fun fallback_never_goes_negative() {
        assertEquals(0, IslandGeometry.topOffset(0, 3.0f, embedded = false))
        assertEquals(0, IslandGeometry.topOffset(-12, 3.0f, embedded = false))
    }

    /** 降级态与嵌入态**必须不同**，否则"嵌入"这件事没有发生。 */
    @Test
    fun embedded_and_fallback_differ_when_a_status_bar_exists() {
        val fallback = IslandGeometry.topOffset(96, 3.0f, embedded = false)
        val embedded = IslandGeometry.topOffset(96, 3.0f, embedded = true)
        assertEquals(true, fallback > embedded)
    }
}
