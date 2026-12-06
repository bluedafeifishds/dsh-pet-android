package com.bigfish.dshpet

/**
 * 天气的 5 种基础形态（P2.8 天气功能的**数据侧预备**）。
 *
 * 本轮（2026-10-25 挂机任务）只做设置页的「手动选一个」+「联网开关」两项壳子：
 * 天气接口、权限、`weather` 台词池的触发源都还没接。所以这里刻意**不是**一个
 * 复杂的天气模型——只保留一个稳定的 `key`，让设置能落盘、将来能被服务读到。
 *
 * `key` 是持久化契约：写进 `pet.xml` 的 `weather` 字段，改名字要写迁移。
 */
enum class WeatherKind(val key: String) {
    CLEAR("clear"),
    CLOUDY("cloudy"),
    RAIN("rain"),
    SNOW("snow"),
    THUNDER("thunder"),
    ;

    companion object {
        /** 手改坏了文件不该让 App 起不来：认不出的 key 一律退回晴天。 */
        fun fromKey(key: String?): WeatherKind = entries.firstOrNull { it.key == key } ?: CLEAR
    }
}