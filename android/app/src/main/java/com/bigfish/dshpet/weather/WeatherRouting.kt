package com.bigfish.dshpet.weather

/** 天气数据源（dsh246）：联网搜索 / 手机自带。 */
enum class WeatherSource { ONLINE, SYSTEM }

/**
 * 数据源路由（纯函数，JVM 单测可钉）。
 *
 * 用户口径（2026-12-06）：
 * - `weatherOnlineFirst = true`（默认）⇒ **联网优先**；联网失败就按失败台词播报，**不静默回退**；
 * - `weatherOnlineFirst = false` ⇒ **本地路线**（只读手机天气缓存/手动天气，**不发任何请求**）。
 *
 * ⚠️ 老键 `weatherOnline`（允许降级）语义不变；`weatherOnlineFirst` 覆盖它。
 */
object WeatherRouting {

    fun route(onlineFirst: Boolean): WeatherSource =
        if (onlineFirst) WeatherSource.ONLINE else WeatherSource.SYSTEM

    /**
     * 联网路径失败后要不要回退系统路径。
     *
     * **恒 false**：用户要的是"无网络时播失败台词"，静默回退会让用户以为"有网只是没更新"。
     * 保留这个函数是为了把判据写死、以后要改时只改一处。
     */
    fun fallbackToSystemOnFailure(): Boolean = false
}
