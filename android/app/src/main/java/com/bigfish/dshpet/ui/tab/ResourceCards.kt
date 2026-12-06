package com.bigfish.dshpet.ui.tab

// 卡片 / 入口行这些公共件都在 ui 包里（本文件在 ui.tab 子包，所以按包导入）。
import com.bigfish.dshpet.ui.*

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bigfish.dshpet.R

/**
 * 资源 Tab **根屏**：张卡、4 行入口（dsh245 按用户 2026-11-22 要求重排）。
 *
 * ```
 * 内置形象 / 内置皮肤  → Page.BUILTIN_SKINS
 * 第三方形象           → Page.IMPORTED_SKINS
 * 导入形象包           → Page.SKIN_IMPORT（进页即弹选择器）
 * 动作包补充           → Page.ACTION_PACKS
 * ```
 *
 * ## 这一版修的是什么（用户逐字抱怨）
 * 「到底能不能做成独立的页面？」—— 能。之前做不到不是能力问题，是**六个入口全指向同一个
 * `Page.AVATAR`**：点「内置形象」「第三方形象」「导入」「已导入」都落到同一页，于是那一页里
 * 同时能看到当前形象、内置形象、导入卡、第三方列表 —— 用户看到的就是"全混在一起"。
 * dsh245 把那一页**拆成三个真路由**，本文件只负责四个入口各自指对地方。
 *
 * ## 动作包去哪了（dsh246）
 * 用户 11-22：「动作包要单独在一个槽位，不应该占第三方形象导入的位置」「直接放在
 * 『形象与皮肤』中，『装扮』的下面」⇒ 本屏**只留一行入口**（第 5 行）指向
 * `Page.ACTION_PACKS`；下载卡 / 导入 / 已装列表 / 卸载全在那一页。
 * ⚠️ **不许**在这里加回下载或卸载按钮：同一个动作两个入口必然漂移。
 *
 * ## 图标
 * 入口行的图标**一律从 `Page.icon` 取**（全应用单一来源）：四个入口指向四个页面，
 * 所以图标天然一一对应；`TabRoutingTest.everyDisplayedPageIconIsDistinct` 会拦住撞车。
 *
 * ## 文案
 * 全部走 `res/values/strings_resource.xml`，不硬编码中文、也不往冻结的 `strings.xml` 追加。
 */
@Composable
internal fun ResourceRootScreen(open: (Page) -> Unit) {
    SubScreen(title = stringResource(R.string.tab_resource), onBack = null) {
        SettingsCard(title = stringResource(R.string.resource_card_avatar)) {
            EntryRow(
                icon = Page.BUILTIN_SKINS.icon,
                title = stringResource(R.string.resource_builtin_title),
                hint = stringResource(R.string.resource_builtin_hint),
            ) { open(Page.BUILTIN_SKINS) }
            EntryRow(
                icon = Page.IMPORTED_SKINS.icon,
                title = stringResource(R.string.resource_thirdparty_title),
                hint = stringResource(R.string.resource_thirdparty_hint),
            ) { open(Page.IMPORTED_SKINS) }
            EntryRow(
                icon = Page.SKIN_IMPORT.icon,
                title = stringResource(R.string.resource_import_row_title),
                hint = stringResource(R.string.resource_import_row_hint),
            ) {
                // 一次性交接：导入页一进来就把系统文件选择器拉起来（用户 ②「点击即导入」）。
                // 顺序是"先 request() 再压栈"，反了页面就收不到信号（dsh243 起没变）。
                SkinPickRequest.request()
                open(Page.SKIN_IMPORT)
            }

            // dsh246：动作包补充（用户 2026-11-22：「动作包要单独在一个槽位，不应该占第三方形象
            // 导入的位置」+「直接放在『形象与皮肤』中，『装扮』的下面」）。
            // 它**不是**形象，所以不放形象那几行里，但仍在同一张卡、紧跟装扮。
            // 动作包自己的三块（官方素材包 / 导入 / 已装列表）全在那一页，
            // 这里**只留这一行入口**，不许再在这张卡里加下载/卸载按钮。
            EntryRow(
                icon = Page.ACTION_PACKS.icon,
                title = stringResource(R.string.action_packs_title),
                hint = stringResource(R.string.action_packs_hint),
            ) { open(Page.ACTION_PACKS) }
        }
    }
}
