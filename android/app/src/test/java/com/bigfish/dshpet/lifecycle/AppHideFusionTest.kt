package com.bigfish.dshpet.lifecycle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 200：`AppHideFusion.shouldHide` 的**16 行真值表**（2×2×2×2 全组合，一个不落）。
 *
 * 为什么要把 16 行一条条写出来而不是算几个代表：
 * 这条算式决定「宠物此刻在不在屏幕上」。它的输入来自两套完全独立的信号源
 * （Activity 生命周期 / 无障碍事件），组合起来正好 16 种，而其中**最容易写错的三类**是：
 *
 * 1. 写成与（`&&`）⇒ 只开一个功能的用户看到"开关是假的"；
 * 2. 只留一个开关 ⇒ 另一条功能被悄悄吞掉；
 * 3. 把 `appForeground` 当"只要开着应用就藏" ⇒ 桌面也藏（那是 196 已被验收的行为）。
 *
 * 逐行钉死之后，任何一处改动都会在**具体某一行**上报红，而不是变成"看起来还能跑"。
 */
class AppHideFusionTest {

    /** 期望值一律手写（不用 `hideInApp && a || w && b` 复算，否则等于拿实现验证实现）。 */
    @Test
    fun allSixteenCombinations() {
        // hideInApp, appForeground, watchApps, watchedForeground, 期望
        val table = listOf(
            // ── 两个开关都关：无论信号如何，都不许藏 ──
            Row(false, false, false, false, false),
            Row(false, false, false, true, false),
            Row(false, false, true, false, false),
            Row(false, false, true, true, true),
            Row(false, true, false, false, false),
            Row(false, true, false, true, false),
            Row(false, true, true, false, false),
            Row(false, true, true, true, true),
            // ── hideInApp 开、watchApps 关：只听 196 那一路 ──
            Row(true, false, false, false, false),
            Row(true, false, false, true, false),
            Row(true, false, true, false, false),
            Row(true, false, true, true, true),
            Row(true, true, false, false, true),
            Row(true, true, false, true, true),
            Row(true, true, true, false, true),
            Row(true, true, true, true, true),
        )
        table.forEach { row ->
            val actual = AppHideFusion.shouldHide(
                hideInApp = row.hideInApp,
                appForeground = row.appForeground,
                watchApps = row.watchApps,
                watchedForeground = row.watchedForeground,
            )
            val label = "hideInApp=${row.hideInApp} appForeground=${row.appForeground} " +
                "watchApps=${row.watchApps} watchedForeground=${row.watchedForeground}"
            if (row.expect) {
                assertTrue("这一组必须藏：$label", actual)
            } else {
                assertFalse("这一组不许藏：$label", actual)
            }
        }
    }

    /** 单开任一功能都必须真的生效（防"写成与"）。 */
    @Test
    fun eitherFeatureAloneIsEnough() {
        assertTrue("只开 196、人在我们自己应用里 ⇒ 藏",
            AppHideFusion.shouldHide(true, true, false, false))
        assertTrue("只开 200、筛的应用在前台 ⇒ 藏",
            AppHideFusion.shouldHide(false, false, true, true))
    }

    /** 开关关着时信号再怎么抖都不许藏（防止"信号是自己算的所以无所谓"）。 */
    @Test
    fun aSignalWithoutItsSwitchNeverHides() {
        assertFalse("开关关着，信号为真也不许藏",
            AppHideFusion.shouldHide(false, false, false, true))
        assertFalse("watchApps 关着，watchedForeground 为真也不许藏",
            AppHideFusion.shouldHide(true, false, false, true))
        assertFalse("hideInApp 关着，appForeground 为真也不许藏",
            AppHideFusion.shouldHide(false, true, true, false))
    }

    private data class Row(
        val hideInApp: Boolean,
        val appForeground: Boolean,
        val watchApps: Boolean,
        val watchedForeground: Boolean,
        val expect: Boolean,
    )
}
