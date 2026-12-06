package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2.5/P2.8 预备 UI 的**契约测试**（2026-10-25 挂机任务）。
 *
 * 注意：这里测的是「新增设置项的默认值与持久化语义」，不是 bug 修复，
 * 所以没有"先红"阶段——字段一落地就是绿的。红→绿的纪律留给真正的缺陷修复。
 *
 * 三个字段的共同要求：**默认值必须安全**。
 * - `gravityMode = TILT`（FR-03 后取代 `gravityEnabled`）：现有用户升级后行为不变；
 * - `weatherOnline = false`：联网必须由用户明确打开，不能默认偷偷联网；
 * - `weather = CLEAR`：认不出的 key 退回晴天，绝不抛异常让 App 起不来。
 */
class P25ShellTest {

    @Test
    fun gravityFollowsThePhoneByDefaultSoUpgradesDoNotChangeBehavior() {
        assertEquals(GravityMode.TILT, PetOptions().gravityMode)
    }

    @Test
    fun networkingIsOffByDefault() {
        assertFalse(PetOptions().weatherOnline)
    }

    @Test
    fun manualWeatherDefaultsToClear() {
        assertEquals(WeatherKind.CLEAR, PetOptions().weather)
    }

    @Test
    fun everyWeatherKeyRoundTrips() {
        for (kind in WeatherKind.entries) {
            assertEquals(kind, WeatherKind.fromKey(kind.key))
        }
    }

    @Test
    fun unknownOrMissingWeatherKeyFallsBackToClear() {
        // 用户手改坏了 pet.xml 不该让 App 起不来。
        assertEquals(WeatherKind.CLEAR, WeatherKind.fromKey(null))
        assertEquals(WeatherKind.CLEAR, WeatherKind.fromKey(""))
        assertEquals(WeatherKind.CLEAR, WeatherKind.fromKey("tornado"))
    }

    @Test
    fun normalizationKeepsTheThreeNewFieldsUntouched() {
        // normalized() 只管数值区间；新增的三个位必须原样穿过，否则保存一次就被重置。
        val options = PetOptions(gravityMode = GravityMode.OFF, weatherOnline = true,
            weather = WeatherKind.SNOW)
        val normalized = options.normalized()
        assertEquals(GravityMode.OFF, normalized.gravityMode)
        assertTrue(normalized.weatherOnline)
        assertEquals(WeatherKind.SNOW, normalized.weather)
    }
}