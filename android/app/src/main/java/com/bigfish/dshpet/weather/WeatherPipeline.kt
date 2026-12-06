package com.bigfish.dshpet.weather

import android.content.Context
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.WeatherKind

/**
 * 一次天气播报请求（UI/定时器 → 服务）。
 *
 * @param key [VoiceLines] 里的天气台词 key
 * @param withVoice 语音开关：false = 只出文字气泡（仍 HIGH、仍 4.5s）
 */
data class WeatherSpeechRequest(
    val key: String,
    val withVoice: Boolean,
)

/**
 * 天气播报的统一入口（dsh241）。
 *
 * 页面、菜单、定时器**都只调这里**，不直接碰 `PetOverlayService`（架构判据：
 * `WeatherWiringTest`「页面不许碰 Overlay」）。选词 + 节流在 [WeatherSpeechPolicy]/
 * [WeatherSpeechGate]；发起通过 [PetRuntime.weatherSpeech] 交给服务。
 *
 * 记账时机：**只有真正发起播报才写 `weather/state.json`**；被节流/没数据/服务没跑都不写
 * （失败写成"已播过"会把冷却白给）。
 */
object WeatherPipeline {

    /**
     * @param active 用户主动（菜单/刷新）：绕过 30 分钟与 2 分钟，只留 5 秒防连点
     * @return 实际发起的 key；null = 没发
     */
    fun request(
        context: Context,
        kind: WeatherKind?,
        text: String?,
        tempC: Double?,
        fail: WeatherSpeechPolicy.Fail?,
        active: Boolean,
        options: PetOptions,
    ): String? = requestOutcome(
        context, kind, text, tempC, fail, active, options,
    ).key

    /** dsh250：带拦截原因的入口（给 `WeatherSay` 日志与冷却提示用）。 */
    fun requestOutcome(
        context: Context,
        kind: WeatherKind?,
        text: String?,
        tempC: Double?,
        fail: WeatherSpeechPolicy.Fail?,
        active: Boolean,
        options: PetOptions,
    ): WeatherSpeechPolicy.PickOutcome {
        if (!options.weatherEnabled) {
            return WeatherSpeechPolicy.PickOutcome(null, WeatherSpeechPolicy.Block("disabled", 0L))
        }
        val now = System.currentTimeMillis()
        val outcome = WeatherSpeechPolicy.pickOutcome(
            kind = kind,
            text = text,
            tempC = tempC,
            fail = fail,
            now = now,
            lastKey = WeatherSpeechGate.lastKey,
            lastAt = WeatherSpeechGate.lastAt,
            active = active,
        )
        val key = outcome.key ?: return outcome
        // 服务没跑 ⇒ 不发起（也不记账）：定时/天气播报依赖桌宠在跑。
        if (!PetRuntime.state.value.running) {
            return WeatherSpeechPolicy.PickOutcome(null, WeatherSpeechPolicy.Block("noPet", 0L))
        }
        WeatherSpeechGate.record(key, now)
        WeatherStateStore.save(
            context.applicationContext.filesDir,
            WeatherState(lastFireAt = now, lastKind = key),
        )
        PetRuntime.weatherSpeech.value = WeatherSpeechRequest(key, options.weatherVoice)
        return outcome
    }
}
