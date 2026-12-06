package com.bigfish.dshpet.plugin.api

/**
 * 余额快照。**每一个字段都有用途，缺一个宿主就没法判断"这数还能不能信"**。
 *
 * @property amount 金额（正负都可能：欠费是负数）。
 * @property currency ISO 4217 货币码（`CNY` / `USD`…）。宿主只做**展示**，不做汇率换算。
 * @property updatedAt 这个数**是什么时候的**（毫秒时间戳，插件自己填）。
 *   宿主用它判新鲜度：超过 `PluginGate.STALE_AFTER_MS` 就在界面上标「数据可能已过期」。
 *   没有它，插件返回三小时前的缓存值，界面看起来和刚读到的一模一样 —— 这正是要堵的那类"看起来对"。
 * @property source 插件**自述**的数据来源（如 `local-demo`、`某网盘 API`）。
 *   展示时由宿主加前缀「插件自述：」，**绝不原样显示**：插件可以写"官方认证"冒充我们背书。
 */
data class Balance(
    val amount: Double,
    val currency: String,
    val updatedAt: Long,
    val source: String,
)

/**
 * `BALANCE` 能力的接口：插件实现它，宿主按需拉取。
 *
 * ## 拉模式（不是推模式）
 *
 * **宿主决定多久问一次**（v1：切到「余额相关」动作前问一次，且 5 分钟内最多一次）。
 * 插件**不持有回调、不自起线程、不做后台轮询** —— 否则一个写得烂的插件就能让宿主不停唤醒，
 * 而我们连"它多久被问一次"都控制不了。
 *
 * ## 返回值约定
 *
 * - 正常：返回快照；
 * - **拿不到**（未登录、接口失败、用户没配置）：返回 `null`，**不要抛异常、不要返回 `amount = 0.0`**。
 *   `0.0` 会被当成"真的没钱"去切动作，`null` 才会让宿主保留上一次的值并显示"暂时读不到"。
 * - 抛异常：宿主按"插件出错"上报并计一次失败；连续失败会被自动停用。
 */
interface BalanceProvider : ExtensionPoint {
    fun currentBalance(): Balance?
}

/**
 * `FEED` 能力的接口：插件决定"喂什么"，宿主执行喂食动作。
 *
 * 注意分工：**插件不执行喂食**（它没有也不该有那个权力），它只回答"该喂哪个"；
 * 真正调用喂食入口的是宿主，且必须带 `TRIGGER_FEED` 权限。
 *
 * @return 食物名（对应 `ActionMenu` 喂食组里的动作名，如「白饭」）；返回 `null` 表示"现在不喂"。
 *   宿主会自己校验这个名字在不在已装素材里 —— **插件给的名字不认识就不喂**，不许猜。
 */
interface FeedController : ExtensionPoint {
    fun nextFood(): String?
}
