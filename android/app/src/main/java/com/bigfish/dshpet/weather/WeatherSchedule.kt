package com.bigfish.dshpet.weather

import java.io.File
import java.util.Calendar

/**
 * 天气定时播报的**时间计算**（dsh241，纯函数，JVM 单测可钉）。
 *
 * ## 选型：Handler + 墙钟，不用 AlarmManager / WorkManager
 * - **AlarmManager** `setExactAndAllowWhileIdle` 在 Android 12+ 需要 `SCHEDULE_EXACT_ALARM`
 *   用户授权；为"一句天气"要权限/唤醒设备不划算；不用 exact 又会漂。
 * - **WorkManager** 最小周期 15 分钟、Doze 下还会延后，做不了"每天几点"。
 * - **Handler**（前台服务内）基于 `uptimeMillis`：深度休眠时暂停、唤醒后继续 ⇒ **天然不堆叠**；
 *   定点模式用墙钟记账，唤醒后按 [CATCH_UP_WINDOW_MS] 决定要不要补报一次。
 *
 * ⚠️ 前提：**定时只在桌宠前台服务在跑时生效**；服务停 = 天气功能不运作（与总开关语义一致）。
 */
object WeatherSchedule {

    const val MODE_OFF = "off"
    const val MODE_DAILY = "daily"
    const val MODE_INTERVAL = "interval"
    const val MODE_DAILY_AT = "dailyAt"

    /** "每天几点"错过之后，首次亮屏在 3 小时内补报一次（用户口径）。 */
    const val CATCH_UP_WINDOW_MS = 3L * 60L * 60_000L

    /** 解析 `HH:mm`；非法返回 null（设置层已经 sanitize 过，这里仍兜一次）。 */
    fun parseClock(at: String): Pair<Int, Int>? {
        val parts = at.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h to m
    }

    /**
     * 下一次该触发的墙钟时刻；null = 不需要定时。
     *
     * @param lastFireAt 上次**播报成功**的时刻（运行时状态文件里的值；0 = 从没播过）
     */
    fun nextFireAt(
        mode: String,
        hours: Int,
        at: String,
        lastFireAt: Long,
        now: Long,
    ): Long? = when (mode) {
        MODE_DAILY -> if (lastFireAt <= 0L) now else lastFireAt + 24L * 60L * 60_000L
        MODE_INTERVAL -> {
            val n = hours.coerceIn(1, 12)
            if (lastFireAt <= 0L) now else lastFireAt + n * 60L * 60_000L
        }

        MODE_DAILY_AT -> {
            val clock = parseClock(at) ?: return null
            val today = todayAt(now, clock.first, clock.second)
            when {
                // 今天这个点还没到 → 就是今天
                today > now -> today
                // 刚过点不久、且"这一期还没报过" → 立刻补报（≤3 小时窗口）
                now - today <= CATCH_UP_WINDOW_MS && lastFireAt < today -> now
                // 否则等明天
                else -> today + 24L * 60L * 60_000L
            }
        }

        else -> null
    }

    /**
     * 亮屏/启动补偿：返回 true = 立刻补报一次。
     *
     * 只对"每天几点"有意义：间隔模式从上次播报完成算，本来就不需要补。
     */
    fun shouldCatchUp(mode: String, at: String, lastFireAt: Long, now: Long): Boolean {
        if (mode != MODE_DAILY_AT) return false
        val clock = parseClock(at) ?: return false
        val today = todayAt(now, clock.first, clock.second)
        if (now < today) return false
        val overdue = now - today
        return overdue <= CATCH_UP_WINDOW_MS && lastFireAt < today
    }

    /** 今天 hh:mm 的墙钟时刻（按设备本地时区）。 */
    private fun todayAt(now: Long, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

/**
 * 天气运行时状态：`files/weather/state.json`。
 *
 * **为什么不进 `pet.json`**（quick-raven 2026-12-06 拍板）：
 * 1. `pet.json` 是用户设置容器（`WATCHED_KEYS` / options 快照 / 重置 reset()），这是运行时状态，混在一起语义就乱；
 * 2. 写 `pet.json` 会触发 options 流 ⇒ 每播报一次就 `reloadOptions()` 一次，纯浪费。
 */
data class WeatherState(
    val lastFireAt: Long = 0L,
    val lastKind: String? = null,
)

object WeatherStateStore {

    private const val DIR = "weather"
    private const val FILE = "state.json"

    fun fileOf(filesDir: File): File = File(File(filesDir, DIR), FILE)

    fun load(filesDir: File): WeatherState {
        val f = fileOf(filesDir)
        if (!f.isFile) return WeatherState()
        return runCatching {
            val text = f.readText()
            val last = Regex(""""lastFireAt"\s*:\s*(\d+)""").find(text)?.groupValues?.get(1)?.toLongOrNull()
            val kind = Regex(""""lastKind"\s*:\s*"([^"]*)"""").find(text)?.groupValues?.get(1)
            WeatherState(last ?: 0L, kind?.takeIf { it.isNotBlank() })
        }.getOrDefault(WeatherState())
    }

    /** **只在真正发起播报后调用**：失败不许写，否则失败会被当成"已经播过"，冷却白给。 */
    fun save(filesDir: File, state: WeatherState) {
        val f = fileOf(filesDir)
        f.parentFile?.mkdirs()
        val text = """{"lastFireAt":${state.lastFireAt},"lastKind":"${state.lastKind.orEmpty()}"}"""
        runCatching {
            val part = File(f.parentFile, "$FILE.part")
            part.writeText(text)
            if (!part.renameTo(f)) {
                part.delete()
                f.writeText(text)
            }
        }
    }
}
