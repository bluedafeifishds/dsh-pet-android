package com.bigfish.dshpet.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 屏幕换算。
 *
 * 这里的每个用例都对应一次历史事故：写死 96px 状态栏、写死 1080 宽度、
 * 横屏后安全区没重算。所以断言全部按「注入的 Snapshot」给，不依赖任何真机常量。
 *
 * 不构造 `ScreenMetrics` 本身（需要 Android Context），只测纯数据部分。
 */
class ScreenMetricsTest {

    /** GT2 Pro 的真实量级：1080×2412 / density 3.0 / 状态栏 96px。 */
    private val phone = ScreenMetrics.Snapshot(
        width = 1080,
        height = 2412,
        density = 3f,
        statusBar = 96,
        navBar = 48,
        cutoutTop = 0,
    )

    @Test
    fun `dp converts using injected density`() {
        assertEquals("8dp @3x = 24px", 24, phone.dp(8f))
        assertEquals("16dp @3x = 48px", 48, phone.dp(16))
        assertEquals("96px @3x = 32dp", 32.0f, phone.pxToDp(96), 0.001f)
    }

    @Test
    fun `top limit takes the larger of status bar and cutout`() {
        assertEquals("无挖孔时就是状态栏", 96, phone.topLimit)
        val notched = phone.copy(cutoutTop = 120)
        assertEquals("挖孔更深时取挖孔", 120, notched.topLimit)
        val shallowNotch = phone.copy(cutoutTop = 40)
        assertEquals("挖孔比状态栏浅时仍取状态栏", 96, shallowNotch.topLimit)
    }

    @Test
    fun `usable height excludes both bars`() {
        assertEquals(2412 - 96 - 48, phone.usableHeight)
        val gestureNav = phone.copy(navBar = 0)
        assertEquals("手势导航时导航栏为 0，可用高度变大", 2412 - 96, gestureNav.usableHeight)
    }

    @Test
    fun `percent helpers follow the snapshot not constants`() {
        assertEquals(540, phone.percentX(0.5f))
        assertEquals(1080, phone.percentX(1f))
        // 换一台窄屏，同样的比例必须给出不同像素 —— 这就是不写死 1080 的意义
        val narrow = phone.copy(width = 720)
        assertEquals(360, narrow.percentX(0.5f))
    }

    @Test
    fun `overhang pixels derive from body width`() {
        // shenshen 身体宽 216，head_box 允许的最大出界正好是 27px = 12.5%
        assertEquals(27, phone.overhangPx(216, 0.125f))
        // 用户设的 25% 会被调用方夹到 27，这里只验换算本身
        assertEquals(54, phone.overhangPx(216, 0.25f))
    }

    @Test
    fun `orientation is derived not configured`() {
        assertTrue(phone.isPortrait)
        assertFalse(phone.copy(width = 2412, height = 1080).isPortrait)
    }

    @Test
    fun `bottom limit never collapses below top`() {
        // 极端值：导航栏高度被错误地报成整屏高度时，不能得到负数安全区
        val broken = phone.copy(navBar = 2412)
        assertTrue("bottomLimit 必须大于 topLimit", broken.bottomLimit > broken.topLimit)
        assertTrue("usableHeight 至少为 1", broken.usableHeight >= 1)
    }
}