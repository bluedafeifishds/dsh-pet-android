package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 岛尺寸/内容不透明度变化的契约（2026-11-20，dsh189 起**双向**）。
 *
 * **这个测试不测"380ms 好不好看"**（那是用户的眼睛），测的是能写错的地方：
 * ① 空岛/等宽/零起点不许动画；② **缩小与放大都要动画**；③ 端点值必须精确命中；
 * ④ **隐身目标值的映射只有一份**（dsh187 就是漏了这条对称性，导致"以淡出颜色展开"）。
 */
class IslandResizeTest {

    /**
     * 双向都动画（用户 2026-11-20：「点开的时候也可以把缩小的动画倒放」）。
     *
     * ⚠️ 旧约定是"只有缩小才动画"，理由是"放大会圈出死区"——
     * 那条**抄自另一个项目**（窗口是超集、内容在里面动的结构），我们的 capsule 撑满窗口，
     * 放大时每一像素都是看得见的胶囊，**没有死区**。
     */
    @Test
    fun both_directions_animate() {
        // 展开(504) -> 缩回(168)：缩小，动画
        assertTrue(IslandResize.shouldAnimate(currentWidth = 504, targetWidth = 168, occupied = true))
        // 缩回(168) -> 展开(504)：放大，**也动画**（这条就是本批改的）
        assertTrue(IslandResize.shouldAnimate(currentWidth = 168, targetWidth = 504, occupied = true))
        // 等宽：没有可动的东西
        assertFalse(IslandResize.shouldAnimate(currentWidth = 504, targetWidth = 504, occupied = true))
    }

    /**
     * 空岛不参与动画。`!occupied` 时窗口 alpha 是 0，
     * 给它做动画等于让用户看一段"看不见的东西在动"，纯属白烧帧。
     */
    @Test
    fun empty_island_never_animates() {
        assertFalse(IslandResize.shouldAnimate(currentWidth = 504, targetWidth = 168, occupied = false))
        assertFalse(IslandResize.shouldAnimate(currentWidth = 168, targetWidth = 504, occupied = false))
    }

    /** `params.width` 还没写过（0）时不能当起点，否则第一帧会从 0 长出来。 */
    @Test
    fun zero_width_is_not_a_valid_start() {
        assertFalse(IslandResize.shouldAnimate(currentWidth = 0, targetWidth = 168, occupied = true))
        assertFalse(IslandResize.shouldAnimate(currentWidth = 0, targetWidth = 0, occupied = true))
    }

    /**
     * 隐身目标值的映射**只有一份**（dsh187 的 bug：跳变分支漏了它 ⇒ 用淡出颜色展开）。
     *
     * 三种状态的唯一落点：空岛 0 / 淡出 dimAlpha / 正常 1f。
     */
    @Test
    fun visual_alpha_target_is_a_single_mapping() {
        assertEquals(1f, IslandResize.visualAlphaFor(occupied = true, dimmed = false, dimAlpha = 0.15f), 0f)
        assertEquals(0.15f, IslandResize.visualAlphaFor(occupied = true, dimmed = true, dimAlpha = 0.15f), 0f)
        assertEquals(0f, IslandResize.visualAlphaFor(occupied = false, dimmed = false, dimAlpha = 0.15f), 0f)
        // 空岛哪怕 dimmed 记着 true（`dimmed` 不清是合法中间态），也不该有一丝可见度
        assertEquals(0f, IslandResize.visualAlphaFor(occupied = false, dimmed = true, dimAlpha = 0.15f), 0f)
    }

    /**
     * 端点必须**精确**命中：`t=1` 时差 1px 就会在动画结束时"跳一下"，
     * 那一跳正好发生在用户盯着看的时候。
     */
    @Test
    fun endpoints_are_exact() {
        assertEquals(504, IslandResize.lerp(504, 168, 0f))
        assertEquals(168, IslandResize.lerp(504, 168, 1f))
        // 放大方向的端点同样精确
        assertEquals(168, IslandResize.lerp(168, 504, 0f))
        assertEquals(504, IslandResize.lerp(168, 504, 1f))
        assertEquals(1f, IslandResize.lerpAlpha(1f, 0.15f, 0f), 0f)
        assertEquals(0.15f, IslandResize.lerpAlpha(1f, 0.15f, 1f), 0f)
        // 展开：内容 alpha 从 0.15 回到 1
        assertEquals(0.15f, IslandResize.lerpAlpha(0.15f, 1f, 0f), 0f)
        assertEquals(1f, IslandResize.lerpAlpha(0.15f, 1f, 1f), 0f)
    }

    /** 越界进度要夹住，不能因为调用方多传了一点就插到目标之外。 */
    @Test
    fun progress_is_clamped() {
        assertEquals(504, IslandResize.lerp(504, 168, -0.5f))
        assertEquals(168, IslandResize.lerp(504, 168, 1.5f))
        assertEquals(1f, IslandResize.lerpAlpha(1f, 0.15f, -3f), 0f)
        assertEquals(0.15f, IslandResize.lerpAlpha(1f, 0.15f, 9f), 0f)
    }

    /** 中间值必须单调（两个方向都不许回弹）。 */
    @Test
    fun midpoints_are_monotonic_in_both_directions() {
        var lastShrinkW = Int.MAX_VALUE
        var lastShrinkA = Float.MAX_VALUE
        var lastGrowW = Int.MIN_VALUE
        var lastGrowA = Float.MIN_VALUE
        for (i in 0..10) {
            val t = i / 10f
            val shrinkW = IslandResize.lerp(504, 168, t)
            val shrinkA = IslandResize.lerpAlpha(1f, 0.15f, t)
            assertTrue("shrink width not monotonic at t=$t", shrinkW <= lastShrinkW)
            assertTrue("shrink alpha not monotonic at t=$t", shrinkA <= lastShrinkA)
            lastShrinkW = shrinkW
            lastShrinkA = shrinkA

            val growW = IslandResize.lerp(168, 504, t)
            val growA = IslandResize.lerpAlpha(0.15f, 1f, t)
            assertTrue("grow width not monotonic at t=$t", growW >= lastGrowW)
            assertTrue("grow alpha not monotonic at t=$t", growA >= lastGrowA)
            lastGrowW = growW
            lastGrowA = growA
        }
    }
}
