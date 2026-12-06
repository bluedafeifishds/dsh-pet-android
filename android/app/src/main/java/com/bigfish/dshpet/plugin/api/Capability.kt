package com.bigfish.dshpet.plugin.api

/**
 * 插件**向外提供的能力**（capability）的名字。
 *
 * ## 与 [Permission] 的区别（混起来会做出一个要么锁死、要么裸奔的系统）
 *
 * - **capability = 我能给你什么**（"我能报余额"）—— 宿主用它来**发现**插件；
 * - **permission = 我需要你允许我做什么**（"我需要读你的余额"）—— 导入时列给用户逐项授权。
 *
 * 一个插件声明 `capabilities = [BALANCE]` 而 `permissions = []` 是合法的：
 * 它提供余额，但不要求宿主给它任何额外权力。
 *
 * ## 新增能力时必须同时做三件事（否则装得上但没人用）
 *
 * 1. 这里加枚举值；
 * 2. 在 `Providers.kt` 里加对应的接口（`BalanceProvider` / `FeedController` 就是这样来的，
 *    它们都带 [ExtensionPoint] 标记）+ 让插件实现它；
 * 3. `plugin/api/README` 里写清调用频率与超时 —— 能力协议是**对第三方发布的契约**，
 *    接口签名一旦发布就**不许改**（改了所有已发布插件全废），要异步就另加 `AsyncXxx`。
 *
 * > ⚠️ 旧版这段写的是「`PluginCapabilities` 里加对应的 API 接口」，而**该符号全库不存在**
 * > （2026-12-03 查证：能力接口直接住在 `Providers.kt`）。注释指向一个不存在的对象，
 * > 比写错更坑 —— 下一个人会去满仓库找那个类。199 顺手修掉。
 */
enum class Capability(val id: String) {
    /** 账户余额：宿主在"切到「余额相关」动作前"按需拉取。 */
    BALANCE("BALANCE"),

    /** 主动喂食：宿主把"喂一次"转给插件决定喂什么（v1 只做协议，不接真数据源）。 */
    FEED("FEED"),
    ;

    companion object {
        /** `manifest.json` 里的字符串 → 枚举；不认识返回 null（**必须报错，不许静默忽略**）。 */
        fun of(id: String): Capability? = entries.firstOrNull { it.id == id.trim().uppercase() }
    }
}
