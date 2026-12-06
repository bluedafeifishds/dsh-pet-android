package com.bigfish.dshpet.lifecycle

/**
 * 「要不要由我们自己把桌宠藏起来」的**唯一**算式（200 抽出）。
 *
 * 四个输入，两种原因，**并列 OR**：
 *
 * | 原因 | 设置 | 信号 | 信号源 |
 * |---|---|---|---|
 * | 应用内隐藏（196） | `hideInApp` | `appForeground` | `MainActivity.onResume/onPause` |
 * | 前台应用感知（200） | `watchApps` | `watchedForeground` | 无障碍事件 |
 *
 * ## 为什么必须是一个纯函数
 *
 * 抽出来之前这条算式写在 `PetOverlayService.applyInAppHidden()` 里，而那一处是 Android 类
 * （`Service`）—— 本项目的 JVM 单测跑不了它，于是"16 种组合里有没有哪一组合算错"只能靠读码。
 * 抽成纯函数后，组合表可以逐行钉死（`AppHideFusionTest`），服务的职责退化成"喂四个值"。
 *
 * ## ⚠️ 为什么要 OR 而不是合成一个判断
 *
 * 两者回答的**不是同一个问题**（一个问"我们的应用在前台吗"，一个问"用户筛的第三方应用在前台吗"）。
 * 合并会让两条一起失效：GT8 真机实测过系统把无障碍关掉
 * （`docs\05_方案与对账\DIAG_GT8无障碍被系统关闭.md`），那一刻若同源，用户会连 196
 * 已验收的「应用内隐藏」一起丢。
 *
 * 也**不要**干成 `hideInApp && appForeground && watchApps && watchedForeground`（与）：那等于
 * "两个功能都开着才藏"，用户只开其中一个就会觉得"开关是假的"。
 */
object AppHideFusion {

    /**
     * @param hideInApp 196 的开关（默认 false：新用户先看见宠物；需要时手动打开）
     * @param appForeground 我们自己的应用此刻在前台
     * @param watchApps 200 的开关（默认 false）
     * @param watchedForeground 用户筛的第三方应用此刻在前台
     */
    fun shouldHide(
        hideInApp: Boolean,
        appForeground: Boolean,
        watchApps: Boolean,
        watchedForeground: Boolean,
    ): Boolean = (hideInApp && appForeground) || (watchApps && watchedForeground)
}
