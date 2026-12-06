package com.bigfish.dshpet.weather

import com.bigfish.dshpet.WeatherKind
import kotlin.random.Random

/**
 * 天气语音的**选词与节流**（dsh240/245，纯函数，JVM 单测可钉）。
 *
 * ## 一次只播一条
 * `showPhrase` 是单音频单气泡通道。把「天气 + 气温」拼成两条要串行播 ≈15–20 秒，
 * 会把碎碎念整段压死；而且每条配音本身就是完整的一句话。所以这里**只返回一个 key**。
 *
 * ## 两个类别，每次独立 50/50（用户 2026-12-06 原话）
 * 「天气温度和气候类的轮换（上次查询报的是气候类的，那下次查询完随机播放温度类的或者气候类的。
 * **采用完全随机**）」⇒ **不是**记上次再切另一类，而是**每次播报独立 50/50**：
 * - **气候类**：晴/多云/雨/雪/雷/风/烈日（含 `scorching`，它是"晴且≥35"的联合判据，本质是天气现象）；
 * - **温度类**：5 档温度；
 * - 只有一类可用时用那一类；都不可用 ⇒ 不播；`fail1/fail2` 仍是最高优先、不参与随机。
 *
 * ## 气候类的内部优先级（命中即停）
 * `雷暴 > 雪 > 雨 > 大风 > 烈日（晴且≥35°C）> 多云 > 晴`
 *
 * **天气类型与温度是两个独立维度**；阴天 35°C、雨天 35°C 都**不是**烈日
 * （用户原话：「有 35 度以上的阴天，也会有 35 度以上的雨天」）。
 *
 * ## 关键词顺序（和风天气 67 个条件码整理，2026-12-06）
 * 雷/暴雨 → 雪/雨夹雪/雨雪 → 雨 → 大风/强风 → 烈日/暴晒/灼热 → 多云/阴 → 晴/少云/晴间多云。
 * - 「雷阵雨」同时含「雷」和「雨」⇒ **必须先判雷**，否则会被 `contains("雨")` 截胡成 rain；
 * - 「雨夹雪 / 雨雪天气 / 阵雨夹雪」有专门码 ⇒ **归雪**，不归雨（"滴滴答答下雨"说不通）；
 * - **「雾 / 霾 / 沙尘」属于视程障碍，没有对应素材** ⇒ 不播天气台词、走温度兜底；
 *   **绝不因为"看着不是晴天"归进多云**（用户看得见窗外是灰的）；
 * - `contains("晴")` 会命中「晴间多云」⇒ 按"晴为主"处理（用户接受），已有专门备注。
 *
 * ## fail1 / fail2 必须对应不同原因（用户口径）
 * 两句台词内容不同（"信号不太好，没看清" vs "连不上气象站"），**不许混用**：
 * - [Fail.NETWORK] = 请求没成功（无网/超时/服务端 5xx）；`NetworkClient.Reason.NETWORK/SERVER`
 * - [Fail.DATA] = 请求成功但数据不可用（解析失败/缺字段/无法归类）；
 *   `NetworkClient.Reason.DATA`；系统天气文字读到了但看不懂也归这一类
 *
 * ## 节流（防"每进一次页就念一遍"）
 * - 任意两次播报至少 [ANY_GAP_MS]（60 秒）——连点刷新也挡
 * - 同一条 key 在 [SAME_KEY_GAP_MS]（30 分钟）内不重复；**手动刷新可提前**（用户主动要听）
 * - 状态变化（不同 key）距上次至少 [STATE_CHANGE_GAP_MS]（2 分钟）——防连切城市把 14 条念一遍
 */
object WeatherSpeechPolicy {

    /** 失败类型见类注释：两句 fail 台词对应两种不同事实。 */
    enum class Fail { NETWORK, DATA }

    /**
     * 播报类别（用户 2026-12-06：每次独立 50/50）。
     *
     * `scorching` 属于 [CLIMATE]（它是"晴且≥35"的联合判据，本质是天气现象）；
     * 随机命中 [TEMPERATURE] 时，36°C 的晴天会播 `temp_30_plus` —— 这是预期。
     */
    enum class Category { CLIMATE, TEMPERATURE }

    const val SAME_KEY_GAP_MS = 30L * 60_000L
    const val ANY_GAP_MS = 60_000L
    const val STATE_CHANGE_GAP_MS = 2L * 60_000L
    /** 主动路径只留 2 秒防连点（用户 2026-12-06：5 秒体感像"点不动"）。 */
    const val ACTIVE_GAP_MS = 2_000L

    /** 一次选词结果：要么有 key，要么有一个**可解释的拦截原因**（给日志/冷却提示用）。 */
    data class Block(val reason: String, val needMs: Long)

    data class PickOutcome(val key: String?, val block: Block?)

    /** 主动路径还要等多久（0 = 可立即播）。UI 用它给冷却提示，不许静默。 */
    fun activeCooldownRemainingMs(now: Long): Long {
        val last = WeatherSpeechGate.lastAt
        if (last <= 0L) return 0L
        val elapsed = now - last
        return if (elapsed >= ACTIVE_GAP_MS) 0L else ACTIVE_GAP_MS - elapsed
    }

    /**
     * 带原因的选词（dsh250）：`pick` 只返回 key，这个把拦截原因也带出来。
     *
     * 原因集合：`gap`（任意两次间隔）、`sameKey`（30 分钟同 key）、`stateChange`（2 分钟换状态）、
     * `noText`（没有可用数据）。`noPet`/`muted`/`hidden` 在 `SpeechModule.sayWeather` 里才可能发生。
     */
    fun pickOutcome(
        kind: WeatherKind?,
        text: String?,
        tempC: Double?,
        fail: Fail?,
        now: Long,
        lastKey: String?,
        lastAt: Long,
        active: Boolean,
        random: Random = Random.Default,
    ): PickOutcome {
        if (fail != null) {
            return PickOutcome(chooseKey(kind, text, tempC, fail, Category.CLIMATE, random), null)
        }
        val climate = climateKey(kind, text, tempC)
        val temperature = temperatureKey(tempC)
        val key = when {
            climate != null && temperature != null ->
                if (random.nextBoolean()) climate else temperature
            climate != null -> climate
            temperature != null -> temperature
            else -> return PickOutcome(null, Block("noText", 0L))
        }
        if (lastAt > 0L) {
            val elapsed = now - lastAt
            if (active) {
                if (elapsed < ACTIVE_GAP_MS) {
                    return PickOutcome(null, Block("gap", ACTIVE_GAP_MS - elapsed))
                }
            } else {
                if (elapsed < ANY_GAP_MS) return PickOutcome(null, Block("gap", ANY_GAP_MS - elapsed))
                if (key == lastKey && elapsed < SAME_KEY_GAP_MS) {
                    return PickOutcome(null, Block("sameKey", SAME_KEY_GAP_MS - elapsed))
                }
                if (key != lastKey && elapsed < STATE_CHANGE_GAP_MS) {
                    return PickOutcome(null, Block("stateChange", STATE_CHANGE_GAP_MS - elapsed))
                }
            }
        }
        return PickOutcome(key, null)
    }

    /**
     * 返回该播的 key；返回 null = 这次不该出声（没数据 / 被节流）。
     *
     * @param random 类别随机源（每次播报独立 50/50）；单测注入固定值。
     * @param active 用户主动触发（点菜单「天气预报」、点刷新）：**绕过** 30 分钟与 2 分钟，
     *   只保留 [ACTIVE_GAP_MS] 防连点；被动路径（进页/自动补拉/定时）严守三条间隔。
     */
    fun pick(
        kind: WeatherKind?,
        text: String?,
        tempC: Double?,
        fail: Fail?,
        now: Long,
        lastKey: String?,
        lastAt: Long,
        active: Boolean,
        random: Random = Random.Default,
    ): String? {
        return pickOutcome(kind, text, tempC, fail, now, lastKey, lastAt, active, random).key
    }

    /**
     * 只做选词，不做节流（单测可以直接钉类别与优先级）。
     *
     * @param category 指到哪一类就只取那一类；该类不可用 ⇒ null（随机组合由 [pick] 负责）。
     */
    fun chooseKey(
        kind: WeatherKind?,
        text: String?,
        tempC: Double?,
        fail: Fail?,
        category: Category,
        random: Random = Random.Default,
    ): String? {
        // dsh256：用户新口径 —— 失败时两句 fail 台词**随机挑一句**（不再按原因固定映射）。
        when (fail) {
            Fail.NETWORK, Fail.DATA ->
                return if (random.nextBoolean()) "weather_fail1" else "weather_fail2"
            null -> Unit
        }
        return when (category) {
            Category.CLIMATE -> climateKey(kind, text, tempC)
            Category.TEMPERATURE -> temperatureKey(tempC)
        }
    }

    /** 气候类选词（含 `scorching` 联合判据）；不可用返回 null。 */
    private fun climateKey(kind: WeatherKind?, text: String?, tempC: Double?): String? {
        val hot = (tempC ?: 0.0) >= 35.0
        val raw = text?.trim().orEmpty()
        // 视程障碍（雾/霾/沙尘）没有对应素材：不播天气台词，交给温度类。
        // **绝不归进多云**（用户看得见窗外是灰的，播"多云"就是撒谎）。
        val obscured = raw.isNotEmpty() && listOf("雾", "霾", "沙尘", "浮尘", "扬沙", "尘")
            .any { raw.contains(it) }
        if (raw.isNotEmpty() && !obscured) {
            when {
                // 「暴晒」含「暴」、「暴雪」含「雪」、「暴雨」含「雨」——所以这三个词必须点名，
                // 不能只判单个「暴」（2026-12-06 单测抓到：只判「暴」会把暴晒说成雷暴）。
                raw.contains("烈日") || raw.contains("暴晒") || raw.contains("灼热") ->
                    return "weather_scorching"
                raw.contains("雷") || raw.contains("暴雨") || raw.contains("暴风") ||
                    raw.contains("风暴") || raw.contains("雷暴") -> return "weather_storm"
                raw.contains("雪") -> return "weather_snow"
                raw.contains("雨") -> return "weather_rain"
                raw.contains("大风") || raw.contains("强风") -> return "weather_windy"
                // 晴天：高温才能叫烈日；否则就是晴。**35°C 的阴天不走这里**。
                // 注意 `contains("晴")` 也会命中「晴间多云」——按"晴为主"处理（用户 2026-12-06 接受），
                // 所以晴的判断必须在「多云」**前面**，否则「晴间多云」会被播成多云。
                raw.contains("晴") || raw.contains("少云") ->
                    return if (hot) "weather_scorching" else "weather_clear"
                raw.contains("多云") || raw.contains("阴") -> return "weather_cloudy"
                else -> Unit
            }
        }

        if (!obscured) {
            kind?.let { k ->
                return when (k) {
                    WeatherKind.THUNDER -> "weather_storm"
                    WeatherKind.SNOW -> "weather_snow"
                    WeatherKind.RAIN -> "weather_rain"
                    WeatherKind.CLOUDY -> "weather_cloudy"
                    // 同样只有"晴"能联合温度判成烈日
                    WeatherKind.CLEAR ->
                        if (hot) "weather_scorching" else "weather_clear"
                }
            }
        }
        return null
    }

    /** 温度类选词（5 档）；没有温度返回 null。 */
    private fun temperatureKey(tempC: Double?): String? = when {
        tempC == null -> null
        tempC <= 0.0 -> "temp_below_zero"
        tempC < 10.0 -> "temp_0_9"
        tempC < 20.0 -> "temp_10_19"
        tempC < 30.0 -> "temp_20_29"
        else -> "temp_30_plus"
    }
}

/**
 * 进程内的天气播报账本（**不落盘、不新增持久化键**）。
 *
 * 为什么挂单例而不是 `remember`：用户来回进出天气页时，`remember` 会随页面销毁重置，
 * 于是每进一次就念一遍。进程重启后清空是可接受的（重启后第一次听到天气播报是合理的）。
 */
object WeatherSpeechGate {
    @Volatile
    var lastKey: String? = null
        private set

    @Volatile
    var lastAt: Long = 0L
        private set

    fun record(key: String, now: Long) {
        lastKey = key
        lastAt = now
    }
}
