package com.bigfish.dshpet.weather

import com.bigfish.dshpet.WeatherKind
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh245 天气选词：**气候类 / 温度类 每次独立 50/50**（用户 2026-12-06「采用完全随机」）。
 *
 * - 不是"记上次再切另一类"；每次播报独立掷一次；
 * - `scorching` = 晴且≥35，属于**气候类**；随机命中温度类时 36°C 播 `temp_30_plus`（预期）；
 * - 只有一类可用 ⇒ 用那一类；都不可用 ⇒ 不播；`fail1/fail2` 不参与随机。
 */
class WeatherSpeechPolicyTest {

    /** 固定布尔：给 50/50 分支钉边界（true = 气候类）。 */
    private class FixedBool(private val value: Boolean) : Random() {
        override fun nextBits(bitCount: Int): Int = if (value) 1 else 0
    }

    private fun choose(
        category: WeatherSpeechPolicy.Category,
        kind: WeatherKind? = null,
        text: String? = null,
        temp: Double? = null,
        fail: WeatherSpeechPolicy.Fail? = null,
        random: Random = Random.Default,
    ) = WeatherSpeechPolicy.chooseKey(kind, text, temp, fail, category, random)

    // ---- 类别内选词 ---------------------------------------------------------

    @Test
    fun failuresPickOneOfTheTwoLinesRandomly() {
        // dsh256：失败台词不再按原因固定映射，两句随机挑一句。
        assertEquals(
            "weather_fail1",
            choose(
                WeatherSpeechPolicy.Category.CLIMATE,
                fail = WeatherSpeechPolicy.Fail.NETWORK,
                random = FixedBool(true),
            ),
        )
        assertEquals(
            "weather_fail2",
            choose(
                WeatherSpeechPolicy.Category.TEMPERATURE,
                fail = WeatherSpeechPolicy.Fail.DATA,
                random = FixedBool(false),
            ),
        )
    }

    @Test
    fun climateCategoryKeepsTheFiveUserDecisions() {
        val c = WeatherSpeechPolicy.Category.CLIMATE
        assertEquals("晴天 35°C = 烈日", "weather_scorching", choose(c, text = "晴", temp = 35.0))
        assertEquals("晴天 34.9°C = 晴", "weather_clear", choose(c, text = "晴", temp = 34.9))
        assertEquals("阴天 36°C = 多云", "weather_cloudy", choose(c, text = "阴", temp = 36.0))
        assertEquals("雨天 36°C = 雨", "weather_rain", choose(c, text = "雨", temp = 36.0))
        // 枚举路径同理
        assertEquals("weather_scorching", choose(c, kind = WeatherKind.CLEAR, temp = 35.0))
        assertEquals("weather_clear", choose(c, kind = WeatherKind.CLEAR, temp = 34.9))
        assertEquals("weather_storm", choose(c, kind = WeatherKind.RAIN, text = "雷阵雨"))
        assertEquals("暴雪归雪", "weather_snow", choose(c, text = "暴雪"))
        assertEquals("weather_clear", choose(c, text = "晴间多云"))
    }

    @Test
    fun obscuredWeatherHasNoClimateLineAndFallsBackToTemperature() {
        val c = WeatherSpeechPolicy.Category.CLIMATE
        assertNull("雾天没有气候台词", choose(c, text = "雾", temp = 12.0))
        assertNull("扬沙没有气候台词", choose(c, text = "扬沙", temp = 12.0))
        assertEquals(
            "温度类照播",
            "temp_10_19",
            choose(WeatherSpeechPolicy.Category.TEMPERATURE, text = "雾", temp = 12.0),
        )
    }

    @Test
    fun temperatureCategoryIsTheFiveBucketsOnly() {
        val t = WeatherSpeechPolicy.Category.TEMPERATURE
        assertEquals("temp_below_zero", choose(t, temp = -3.0))
        assertEquals("temp_0_9", choose(t, temp = 5.0))
        assertEquals("temp_10_19", choose(t, temp = 15.0))
        assertEquals("temp_20_29", choose(t, temp = 25.0))
        assertEquals("temp_30_plus", choose(t, temp = 36.0))
        assertNull("没有温度就没有温度台词", choose(t))
        // 已知天气时随机命中温度类：36°C 晴天播 temp_30_plus（不是烈日，预期）
        assertEquals("temp_30_plus", choose(t, text = "晴", temp = 36.0))
    }

    // ---- 50/50 随机 ---------------------------------------------------------

    private val now = 1_800_000_000_000L

    private fun pick(
        kind: WeatherKind? = null,
        text: String? = null,
        temp: Double? = null,
        fail: WeatherSpeechPolicy.Fail? = null,
        lastKey: String? = null,
        lastAt: Long = 0L,
        at: Long = now,
        active: Boolean = false,
        random: Random = Random.Default,
    ): String? = WeatherSpeechPolicy.pick(
        kind = kind, text = text, tempC = temp, fail = fail,
        now = at, lastKey = lastKey, lastAt = lastAt, active = active, random = random,
    )

    @Test
    fun bothCategoriesAvailableMeansIndependentFiftyFifty() {
        assertEquals(
            "random=true ⇒ 气候类",
            "weather_clear",
            pick(kind = WeatherKind.CLEAR, temp = 20.0, random = FixedBool(true)),
        )
        assertEquals(
            "random=false ⇒ 温度类",
            "temp_20_29",
            pick(kind = WeatherKind.CLEAR, temp = 20.0, random = FixedBool(false)),
        )
        // 同一个输入连续两次掷不同结果 = 独立（不记上次）
        assertEquals("weather_clear", pick(kind = WeatherKind.CLEAR, temp = 20.0, random = FixedBool(true)))
        assertEquals("temp_20_29", pick(kind = WeatherKind.CLEAR, temp = 20.0, random = FixedBool(false)))
    }

    @Test
    fun onlyOneCategoryAvailableIgnoresTheRandom() {
        // 只有气候（无温度）
        assertTrue(pick(kind = WeatherKind.RAIN, temp = null, random = FixedBool(true)) == "weather_rain")
        assertTrue(pick(kind = WeatherKind.RAIN, temp = null, random = FixedBool(false)) == "weather_rain")
        // 只有温度（文本看不懂、无 kind）
        assertEquals("temp_0_9", pick(text = "看不懂的天气", temp = 5.0, random = FixedBool(true)))
        assertEquals("temp_0_9", pick(text = "看不懂的天气", temp = 5.0, random = FixedBool(false)))
        // 都没有 ⇒ 不播
        assertNull(pick(random = FixedBool(true)))
        assertNull(pick(text = "看不懂的天气", random = FixedBool(false)))
    }

    @Test
    fun failStillWinsOverTheRandomChoice() {
        assertEquals(
            "weather_fail2",
            pick(fail = WeatherSpeechPolicy.Fail.NETWORK, random = FixedBool(false)),
        )
        assertEquals(
            "weather_fail1",
            pick(fail = WeatherSpeechPolicy.Fail.DATA, random = FixedBool(true)),
        )
    }

    // ---- 节流（用只有气候的数据，避免随机干扰） ------------------------------

    @Test
    fun passivePathKeepsAllThreeGaps() {
        assertNull(pick(kind = WeatherKind.RAIN, lastKey = "weather_rain", lastAt = now - 30_000L))
        assertNull(pick(kind = WeatherKind.RAIN, lastKey = "weather_rain", lastAt = now - 60_000L))
        assertEquals(
            "weather_rain",
            pick(kind = WeatherKind.RAIN, lastKey = "weather_clear", lastAt = now - 120_000L),
        )
        assertNull(pick(kind = WeatherKind.RAIN, lastKey = "weather_rain", lastAt = now - 10 * 60_000L))
        assertEquals(
            "weather_rain",
            pick(kind = WeatherKind.RAIN, lastKey = "weather_rain", lastAt = now - 30 * 60_000L),
        )
    }

    @Test
    fun activePathBypassesThirtyMinutesAndTwoMinutesButKeepsTwoSeconds() {
        assertEquals(
            "weather_rain",
            pick(kind = WeatherKind.RAIN, lastKey = "weather_rain", lastAt = now - 10 * 60_000L, active = true),
        )
        assertEquals(
            "weather_rain",
            pick(kind = WeatherKind.RAIN, lastKey = "weather_clear", lastAt = now - 60_000L, active = true),
        )
        assertNull(pick(kind = WeatherKind.RAIN, lastKey = "weather_rain", lastAt = now - 1_000L, active = true))
        assertEquals(
            "weather_rain",
            pick(kind = WeatherKind.RAIN, lastKey = "weather_rain", lastAt = now - 3_000L, active = true),
        )
    }

    @Test
    fun activeCooldownRemainingIsExposedForTheUi() {
        // 没有记录 ⇒ 0
        assertEquals(0L, WeatherSpeechPolicy.activeCooldownRemainingMs(System.currentTimeMillis()))
        WeatherSpeechGate.record("weather_rain", 10_000L)
        assertEquals("刚播过 ⇒ 满 2 秒", 2_000L, WeatherSpeechPolicy.activeCooldownRemainingMs(10_000L))
        assertEquals("过 1.5 秒 ⇒ 剩 0.5 秒", 500L, WeatherSpeechPolicy.activeCooldownRemainingMs(11_500L))
        assertEquals("超过 2 秒 ⇒ 0", 0L, WeatherSpeechPolicy.activeCooldownRemainingMs(12_000L))
    }

    @Test
    fun pickOutcomeExplainsWhyItWasBlocked() {
        val active = WeatherSpeechPolicy.pickOutcome(
            kind = WeatherKind.RAIN, text = null, tempC = null, fail = null,
            now = now, lastKey = "weather_rain", lastAt = now - 1_000L, active = true,
        )
        assertEquals("active 只查 2 秒", "gap", active.block?.reason)
        assertEquals(1_000L, active.block?.needMs)

        val same = WeatherSpeechPolicy.pickOutcome(
            kind = WeatherKind.RAIN, text = null, tempC = null, fail = null,
            now = now, lastKey = "weather_rain", lastAt = now - 10 * 60_000L, active = false,
        )
        assertEquals("被动同 key 走 30 分钟", "sameKey", same.block?.reason)
        assertEquals(20 * 60_000L, same.block?.needMs)

        val changed = WeatherSpeechPolicy.pickOutcome(
            kind = WeatherKind.RAIN, text = null, tempC = null, fail = null,
            now = now, lastKey = "weather_clear", lastAt = now - 60_000L, active = false,
        )
        assertEquals("换状态走 2 分钟", "stateChange", changed.block?.reason)
        assertEquals(60_000L, changed.block?.needMs)
    }
}
