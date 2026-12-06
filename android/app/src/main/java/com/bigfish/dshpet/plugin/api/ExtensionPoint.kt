package com.bigfish.dshpet.plugin.api

/**
 * 扩展点标记接口（照 pf4j 抄的**唯一**一样东西）。
 *
 * pf4j 的 `ExtensionPoint.java` 全文就是一个空 `interface` —— 这不是偷懒，而是刻意的：
 * **一个空标记接口就能让"扩展点"变成类型系统里的一等公民**：
 * - 宿主按 `ExtensionPoint` 的子接口去找实现，不需要中心注册表；
 * - 插件实现 `BalanceProvider : ExtensionPoint` 就自动是扩展点，不用写任何声明；
 * - 将来加能力只需**新增一个子接口**，不改已有代码。
 *
 * ⚠️ 这个接口**永远不要加方法**。加了方法，所有已发布插件都得改实现（而它们已经发出去了）。
 */
interface ExtensionPoint
